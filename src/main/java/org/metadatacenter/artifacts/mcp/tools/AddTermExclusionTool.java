package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.ControlledTermField;
import org.metadatacenter.artifacts.model.core.fields.constraints.ControlledTermValueConstraints;
import org.metadatacenter.artifacts.model.core.fields.constraints.ControlledTermValueConstraintsAction;
import org.metadatacenter.artifacts.model.core.fields.constraints.ValueConstraintsActionType;
import org.metadatacenter.artifacts.model.core.fields.constraints.ValueType;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool {@code add_term_exclusion} — adds a per-term {@code delete} action to an inline
 * controlled-term field's value constraints (e.g. excluding a specific class from an included
 * branch or ontology). Exposes exclusion only: stored {@code move} actions are preserved
 * untouched, and bound fields ({@code _valueConstraintRef}) are refused.
 */
public final class AddTermExclusionTool
{
  private static final String VALUE_TYPE_CLASS = "class";
  private static final String VALUE_TYPE_VALUE = "value";

  private AddTermExclusionTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("field", Map.of(
        "type", "string",
        "description",
        "Inline CEDAR controlled-term field as YAML or JSON Schema (bound fields with "
            + "constraint references are refused)."));
    properties.put("term_iri", Map.of(
        "type", "string",
        "description", "Absolute IRI of the ontology term/class to exclude."));
    properties.put("source_acronym", Map.of(
        "type", "string",
        "description", "Acronym of the ontology or source carrying the term (e.g. 'DOID')."));
    properties.put("source_iri", Map.of(
        "type", "string",
        "description",
        "Absolute IRI of the source ontology/branch constraint from which the term is excluded "
            + "(required by CEDAR validation, e.g. the ontology IRI or branch root IRI)."));
    properties.put("value_type", Map.of(
        "type", "string",
        "enum", List.of(VALUE_TYPE_CLASS, VALUE_TYPE_VALUE),
        "default", VALUE_TYPE_CLASS,
        "description",
        "Kind of excluded term: 'class' (default, OntologyClass) or 'value' (Value)."));

    Map<String, Object> schema = ToolSchemas.object(properties,
        List.of("field", "term_iri", "source_acronym", "source_iri"));

    return McpSchema.Tool.builder("add_term_exclusion", schema)
        .title("Exclude a term from a controlled-term field constraint")
        .description(
            "Adds a per-term exclusion (delete action) to an inline CEDAR controlled-term field's "
                + "constraints — for example, excluding one class from an otherwise-included "
                + "branch or ontology. Exposes exclusion only; any existing actions (including "
                + "stored move actions) are preserved unchanged. Use remove_term_exclusion to "
                + "undo. Returns the updated field as expanded YAML, re-validated with "
                + "CedarValidator." + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String fieldText = stringArg(args, "field");
    String sourceAcronym = stringArg(args, "source_acronym");
    if (sourceAcronym == null || sourceAcronym.isBlank())
      return error("source_acronym is required and must not be blank");

    URI termIri;
    try {
      termIri = PropertyIris.optionalAbsoluteIri(args, "term_iri");
      if (termIri == null) return error("term_iri is required and must not be blank");
    } catch (IllegalArgumentException e) {
      return error(ArtifactExchange.reason(e));
    }

    URI sourceIri;
    try {
      sourceIri = PropertyIris.optionalAbsoluteIri(args, "source_iri");
      if (sourceIri == null) return error("source_iri is required and must not be blank");
    } catch (IllegalArgumentException e) {
      return error(ArtifactExchange.reason(e));
    }

    String valueTypeArg = args.get("value_type") == null ? VALUE_TYPE_CLASS : args.get("value_type").toString();
    ValueType valueType;
    if (VALUE_TYPE_CLASS.equals(valueTypeArg)) {
      valueType = ValueType.ONTOLOGY_CLASS;
    } else if (VALUE_TYPE_VALUE.equals(valueTypeArg)) {
      valueType = ValueType.VALUE;
    } else {
      return error("value_type must be '" + VALUE_TYPE_CLASS + "' or '" + VALUE_TYPE_VALUE
          + "' (got '" + valueTypeArg + "')");
    }

    String trimmedSource = sourceAcronym.trim();
    return ControlledTermConstraints.apply(fieldText, builder -> {
      ControlledTermField current = builder.build();
      boolean alreadyExcluded = current.valueConstraints()
          .filter(ControlledTermValueConstraints.class::isInstance)
          .map(ControlledTermValueConstraints.class::cast)
          .map(vc -> vc.actions().stream().anyMatch(a ->
              a.action() == ValueConstraintsActionType.DELETE
                  && a.termUri().equals(termIri)
                  && a.source().equals(trimmedSource)
                  && a.sourceUri().map(sourceIri::equals).orElse(false)))
          .orElse(false);
      if (!alreadyExcluded)
        builder.withValueConstraintsAction(
            termIri, trimmedSource, valueType, ValueConstraintsActionType.DELETE, sourceIri);
    });
  }

  private static @Nullable String stringArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    return raw == null ? null : raw.toString();
  }

  private static McpSchema.CallToolResult error(String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build()))
        .isError(true)
        .build();
  }
}
