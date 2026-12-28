package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.BooleanField;
import org.metadatacenter.artifacts.model.core.ControlledTermField;
import org.metadatacenter.artifacts.model.core.DurationField;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifactBuilder;
import org.metadatacenter.artifacts.model.core.NumericField;
import org.metadatacenter.artifacts.model.core.TemporalField;
import org.metadatacenter.artifacts.model.core.TextField;
import org.metadatacenter.artifacts.model.core.Version;
import org.metadatacenter.artifacts.model.reader.ArtifactParseException;
import org.metadatacenter.artifacts.model.valueconstraint.ValueConstraintArtifact;
import org.metadatacenter.artifacts.model.valueconstraint.ValueConstraintBindings;
import org.metadatacenter.artifacts.model.valueconstraint.ValueConstraintProjection;
import org.metadatacenter.artifacts.model.valueconstraint.ValueConstraintReference;
import org.metadatacenter.artifacts.model.valueconstraint.ValueConstraintRules;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * MCP tool {@code bind_field_value_constraint} — binds a CEDAR field to an exact published
 * value-constraint revision ({@code constraint: { id, version }}, model 1.7.0).
 *
 * <p>Supports all six bindable field families: {@code text-field}, {@code numeric-field},
 * {@code boolean-field}, {@code duration-field}, {@code temporal-field}, and
 * {@code controlled-term-field}. Any conflicting inline rules on the field are cleared so the
 * bound field takes its rules exclusively from the referenced revision while preserving field-local
 * metadata (name, description, labels, language, annotations, requiredness, hidden flag, and
 * compatible defaults). When the caller also supplies the published {@code constraint} artifact,
 * compatibility and projected JSON validation are checked immediately.
 */
public final class BindFieldValueConstraintTool
{
  private BindFieldValueConstraintTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("field", Map.of(
        "type", "string",
        "description",
        "Bindable CEDAR field as YAML or JSON Schema (text-field, numeric-field, boolean-field, "
            + "duration-field, temporal-field, or controlled-term-field)."));
    properties.put("constraint_id", Map.of(
        "type", "string",
        "description",
        "Absolute IRI of the published value-constraint revision to bind to (e.g. "
            + "\"https://repo.metadatacenter.org/value-constraints/<uuid>\")."));
    properties.put("constraint_version", Map.of(
        "type", "string",
        "description",
        "Exact semantic version of the published value-constraint revision (e.g. \"1.0.0\")."));
    properties.put("constraint", Map.of(
        "type", "string",
        "description",
        "Optional published value-constraint artifact (YAML or JSON) matching constraint_id and "
            + "constraint_version. When supplied, datatype compatibility, published status, and "
            + "projected JSON validation via CedarValidator are verified before returning."));

    Map<String, Object> schema = ToolSchemas.object(properties,
        List.of("field", "constraint_id", "constraint_version"));

    return McpSchema.Tool.builder("bind_field_value_constraint", schema)
        .title("Bind a CEDAR field to a published value constraint")
        .description(
            "Binds a bindable CEDAR field (text, numeric, boolean, duration, temporal, or "
                + "controlled-term) to an exact published value-constraint revision (id + version). "
                + "Clears conflicting inline rules while keeping the field's own name, description, "
                + "labels, annotations, and required/hidden settings. Returns the bound field as "
                + "expanded model-1.7.0 YAML with constraint: {id, version}; persist through "
                + "cedar-artifact-rest-mcp so the server materializes the effective snapshot."
                + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String fieldText = stringArg(args, "field");
    if (fieldText == null || fieldText.isBlank())
      return error("field is required and must not be blank");

    URI constraintId;
    try {
      constraintId = PropertyIris.optionalAbsoluteIri(args, "constraint_id");
      if (constraintId == null) return error("constraint_id is required and must not be blank");
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }
    if (!ValueConstraintReference.isValueConstraintIri(constraintId))
      return error("constraint_id must be a CEDAR value-constraint revision IRI "
          + "(.../value-constraints/<id>); got '" + constraintId + "'");

    String versionText = stringArg(args, "constraint_version");
    if (versionText == null || versionText.isBlank())
      return error("constraint_version is required and must not be blank");
    Version constraintVersion;
    try {
      constraintVersion = Version.fromString(versionText.trim());
    } catch (IllegalArgumentException e) {
      return error("invalid constraint_version '" + versionText + "': " + e.getMessage());
    }
    ValueConstraintReference reference = new ValueConstraintReference(constraintId, constraintVersion);

    ValueConstraintArtifact suppliedConstraint = null;
    if (args.containsKey("constraint") && args.get("constraint") != null) {
      Object rawConstraint = args.get("constraint");
      if (!(rawConstraint instanceof String cs))
        return error("constraint must be a string (got " + ArtifactExchange.jsonType(rawConstraint) + ")");
      if (!cs.isBlank()) {
        try {
          suppliedConstraint = ArtifactExchange.readValueConstraint(cs);
        } catch (RuntimeException e) {
          return error("constraint could not be read as a value-constraint artifact: "
              + ArtifactExchange.reason(e));
        }
      }
    }

    FieldSchemaArtifact field;
    try {
      field = ArtifactExchange.readField(fieldText);
    } catch (ArtifactParseException e) {
      return error("field rejected by reader: " + e.getMessage());
    } catch (RuntimeException e) {
      return error("field parse failed: " + ArtifactExchange.reason(e));
    }

    boolean promoteTextToCoded = field instanceof TextField
        && suppliedConstraint != null
        && suppliedConstraint.rules() instanceof ValueConstraintRules.CodedRules;

    Optional<ValueConstraintBindings.BindableKind> kindOpt = promoteTextToCoded
        ? Optional.of(ValueConstraintBindings.BindableKind.CONTROLLED_TERM)
        : ValueConstraintBindings.kindOf(field);
    if (kindOpt.isEmpty())
      return error("field type '" + field.fieldUi().inputType()
          + "' cannot bind to a standalone value constraint (bindable types: text-field, "
          + "numeric-field, boolean-field, duration-field, temporal-field, controlled-term-field)");
    ValueConstraintBindings.BindableKind kind = kindOpt.get();

    if (suppliedConstraint != null) {
      try {
        ValueConstraintProjection.checkRevision(reference, suppliedConstraint, kind, "/");
      } catch (RuntimeException e) {
        return error("value constraint is not compatible with this binding: "
            + ArtifactExchange.reason(e));
      }
    }

    FieldSchemaArtifact bound;
    try {
      bound = rebuildBound(field, kind, reference);
    } catch (RuntimeException e) {
      return error("bind_field_value_constraint failed: " + ArtifactExchange.reason(e));
    }

    if (suppliedConstraint != null) {
      try {
        FieldSchemaArtifact projected = ValueConstraintProjection.project(bound, suppliedConstraint);
        String validationError = ArtifactExchange.validateField(projected);
        if (validationError != null)
          return error("bound field failed CedarValidator against supplied constraint: " + validationError);
      } catch (RuntimeException e) {
        String msg = ArtifactExchange.reason(e);
        if (!msg.contains("resolver") && !msg.contains("unresolved"))
          return error("bound field projection failed: " + msg);
      }
    }

    String yaml;
    try {
      yaml = ArtifactExchange.exchangeYaml(bound);
      ArtifactExchange.readField(yaml);
    } catch (RuntimeException e) {
      return error("failed to render bound field as YAML: " + ArtifactExchange.reason(e));
    }

    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(yaml).build()))
        .isError(false)
        .build();
  }

  private static FieldSchemaArtifact rebuildBound(
      FieldSchemaArtifact field,
      ValueConstraintBindings.BindableKind kind,
      ValueConstraintReference reference)
  {
    FieldSchemaArtifactBuilder<?> builder = switch (kind) {
      case TEXT -> {
        TextField.TextFieldBuilder b = TextField.builder().withValueConstraintBinding(reference);
        field.valueConstraints().ifPresent(vc -> {
          b.withRequiredValue(vc.requiredValue());
          b.withRecommendedValue(vc.recommendedValue());
          if (vc instanceof org.metadatacenter.artifacts.model.core.fields.constraints.TextValueConstraints tvc)
            tvc.defaultValue().ifPresent(dv -> b.withDefaultValue(dv.value()));
        });
        b.withContinuePreviousLine(field.fieldUi().continuePreviousLine());
        yield b;
      }
      case NUMERIC -> {
        NumericField.NumericFieldBuilder b = NumericField.builder().withValueConstraintBinding(reference);
        field.valueConstraints().ifPresent(vc -> {
          b.withRequiredValue(vc.requiredValue());
          b.withRecommendedValue(vc.recommendedValue());
          if (vc instanceof org.metadatacenter.artifacts.model.core.fields.constraints.NumericValueConstraints nvc)
            nvc.defaultValue().ifPresent(dv -> b.withDefaultValue(dv.value()));
        });
        b.withContinuePreviousLine(field.fieldUi().continuePreviousLine());
        yield b;
      }
      case BOOLEAN -> {
        BooleanField.BooleanFieldBuilder b = BooleanField.builder().withValueConstraintBinding(reference);
        field.valueConstraints().ifPresent(vc -> {
          b.withRequiredValue(vc.requiredValue());
          b.withRecommendedValue(vc.recommendedValue());
        });
        b.withContinuePreviousLine(field.fieldUi().continuePreviousLine());
        yield b;
      }
      case DURATION -> {
        DurationField.DurationFieldBuilder b = DurationField.builder().withValueConstraintBinding(reference);
        field.valueConstraints().ifPresent(vc -> {
          b.withRequiredValue(vc.requiredValue());
          b.withRecommendedValue(vc.recommendedValue());
        });
        b.withContinuePreviousLine(field.fieldUi().continuePreviousLine());
        yield b;
      }
      case TEMPORAL -> {
        TemporalField.TemporalFieldBuilder b = TemporalField.builder().withValueConstraintBinding(reference);
        field.valueConstraints().ifPresent(vc -> {
          b.withRequiredValue(vc.requiredValue());
          b.withRecommendedValue(vc.recommendedValue());
          if (vc instanceof org.metadatacenter.artifacts.model.core.fields.constraints.TemporalValueConstraints tvc)
            tvc.defaultValue().ifPresent(dv -> b.withDefaultValue(dv.value()));
        });
        b.withContinuePreviousLine(field.fieldUi().continuePreviousLine());
        yield b;
      }
      case CONTROLLED_TERM -> {
        ControlledTermField.ControlledTermFieldBuilder b =
            ControlledTermField.builder().withValueConstraintBinding(reference);
        field.valueConstraints().ifPresent(vc -> {
          b.withRequiredValue(vc.requiredValue());
          b.withRecommendedValue(vc.recommendedValue());
          if (vc instanceof org.metadatacenter.artifacts.model.core.fields.constraints.ControlledTermValueConstraints ctvc)
            ctvc.defaultValue().ifPresent(dv -> b.withDefaultValue(dv.termUri(), dv.label()));
        });
        b.withContinuePreviousLine(field.fieldUi().continuePreviousLine());
        yield b;
      }
    };

    builder.withName(field.name()).withDescription(field.description());
    field.identifier().ifPresent(builder::withIdentifier);
    field.version().ifPresent(builder::withVersion);
    field.status().ifPresent(builder::withStatus);
    field.previousVersion().ifPresent(builder::withPreviousVersion);
    field.derivedFrom().ifPresent(builder::withDerivedFrom);
    field.jsonLdId().ifPresent(builder::withJsonLdId);
    if (field.isMultiple()) builder.withIsMultiple(true);
    field.minItems().ifPresent(builder::withMinItems);
    field.maxItems().ifPresent(builder::withMaxItems);
    field.propertyUri().ifPresent(builder::withPropertyUri);
    field.language().ifPresent(builder::withLanguage);
    field.preferredLabel().ifPresent(builder::withPreferredLabel);
    if (!field.alternateLabels().isEmpty()) builder.withAlternateLabels(field.alternateLabels());
    field.createdBy().ifPresent(builder::withCreatedBy);
    field.modifiedBy().ifPresent(builder::withModifiedBy);
    field.createdOn().ifPresent(builder::withCreatedOn);
    field.lastUpdatedOn().ifPresent(builder::withLastUpdatedOn);
    field.annotations().ifPresent(builder::withAnnotations);
    builder.withHidden(field.fieldUi().hidden());
    return builder.build();
  }

  private static @Nullable String stringArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    return raw == null ? null : raw.toString();
  }

  private static McpSchema.CallToolResult error(@Nullable String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build()))
        .isError(true)
        .build();
  }
}
