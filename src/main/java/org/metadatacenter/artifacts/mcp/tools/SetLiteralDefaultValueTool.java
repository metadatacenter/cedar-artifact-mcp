package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.CheckboxField;
import org.metadatacenter.artifacts.model.core.ControlledTermField;
import org.metadatacenter.artifacts.model.core.EmailField;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.ListField;
import org.metadatacenter.artifacts.model.core.NumericField;
import org.metadatacenter.artifacts.model.core.PhoneNumberField;
import org.metadatacenter.artifacts.model.core.RadioField;
import org.metadatacenter.artifacts.model.core.TemporalField;
import org.metadatacenter.artifacts.model.core.TextAreaField;
import org.metadatacenter.artifacts.model.core.TextField;
import org.metadatacenter.artifacts.model.reader.ArtifactParseException;
import org.metadatacenter.artifacts.model.reader.JsonArtifactReader;
import org.metadatacenter.artifacts.model.renderer.JsonArtifactRenderer;
import org.metadatacenter.model.validation.CedarValidator;
import org.metadatacenter.model.validation.ModelValidator;
import org.metadatacenter.model.validation.report.ErrorItem;
import org.metadatacenter.model.validation.report.ValidationReport;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool {@code set_literal_default_value} — sets the schema-level default value on a
 * literal-valued field (text, text-area, numeric, temporal, phone, email, radio,
 * checkbox, list). For IRI-valued and controlled-term fields use
 * {@link SetIriDefaultValueTool}.
 *
 */
public final class SetLiteralDefaultValueTool
{
  private static final JsonArtifactReader READER = new JsonArtifactReader();
  private static final JsonArtifactRenderer RENDERER = new JsonArtifactRenderer();
  private static final ModelValidator VALIDATOR = new CedarValidator();

  private SetLiteralDefaultValueTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("field", Map.of(
        "type", "string",
        "description",
        "CEDAR field as YAML (the kind 'create_field' with a literal-valued "
            + "type returns). JSON Schema is also accepted."));
    properties.put("value", Map.of(
        "description",
        "Default value to set. String for text/temporal/phone/email/radio/checkbox/"
            + "list fields; number for numeric fields; native true or false for Boolean fields. Type must match the field's "
            + "input type. For choice fields (radio/checkbox/list), pre-selecting one of "
            + "the options is canonically done with set_options' default_option instead."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("field", "value"));

    return McpSchema.Tool.builder("set_literal_default_value", schema)
        .title("Set a literal default value on a field")
        .description(
            "Attaches a default value to a literal-valued CEDAR field schema. "
                + "Returns the updated field as expanded YAML, re-validated with "
                + "CedarValidator. Use set_iri_default_value for link/ROR/ORCID/etc. "
                + "and controlled-term fields."
                + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String fieldJsonText = stringArg(args, "field");
    if (fieldJsonText == null || fieldJsonText.isBlank())
      return error("field is required and must not be blank");

    if (!args.containsKey("value"))
      return error("value is required");
    Object value = args.get("value");

    ObjectNode fieldObject;
    try {
      fieldObject = ArtifactExchange.toObjectNode(fieldJsonText);
    } catch (RuntimeException e) {
      return error("field parse failed: " + e.getMessage());
    }

    FieldSchemaArtifact field;
    try {
      field = READER.readFieldSchemaArtifact(fieldObject);
    } catch (ArtifactParseException e) {
      return error("field rejected by reader: " + e.getMessage());
    } catch (RuntimeException e) {
      return error("field reader threw " + e.getClass().getSimpleName() + ": " + e.getMessage());
    }

    if (field instanceof ControlledTermField)
      return error("field is a controlled-term field — use set_iri_default_value (iri + label)");

    FieldSchemaArtifact updated;
    try {
      updated = rebuildWithDefault(field, value);
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    } catch (RuntimeException e) {
      return error("set_literal_default_value failed: " + e.getClass().getSimpleName()
          + ": " + e.getMessage());
    }

    ObjectNode rendered = RENDERER.renderFieldSchemaArtifact(updated);
    try {
      ValidationReport report = VALIDATOR.validateTemplateField(rendered);
      if (!"true".equals(report.getValidationStatus()))
        return error("updated field failed CedarValidator: " + formatErrors(report));
    } catch (Exception e) {
      return error("CedarValidator threw while validating updated field: " + e.getMessage());
    }

    String yaml;
    try {
      yaml = ArtifactExchange.exchangeYaml(rendered);
    } catch (RuntimeException e) {
      return error("failed to render updated field as YAML: " + e.getMessage());
    }

    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(yaml).build()))
        .isError(false)
        .build();
  }

  private static FieldSchemaArtifact rebuildWithDefault(FieldSchemaArtifact field, Object value)
  {
    if ("boolean".equals(field.fieldUi().inputType().getText())) {
      if (!(value instanceof Boolean answer))
        throw new IllegalArgumentException("Boolean default must be true or false");
      ObjectNode json = RENDERER.renderFieldSchemaArtifact(field);
      json.withObject("/_valueConstraints").put("defaultValue", answer.booleanValue());
      return READER.readFieldSchemaArtifact(json);
    }
    if (field instanceof TextField tf)
      return TextField.builder(tf).withDefaultValue(stringValue(value)).build();
    if (field instanceof TextAreaField taf)
      return TextAreaField.builder(taf).withDefaultValue(stringValue(value)).build();
    if (field instanceof NumericField nf)
      return NumericField.builder(nf).withDefaultValue(numericValue(value)).build();
    if (field instanceof TemporalField tf)
      return TemporalField.builder(tf).withDefaultValue(stringValue(value)).build();
    if (field instanceof PhoneNumberField pf)
      return PhoneNumberField.builder(pf).withDefaultValue(stringValue(value)).build();
    if (field instanceof EmailField ef)
      return EmailField.builder(ef).withDefaultValue(stringValue(value)).build();
    if (field instanceof RadioField rf)
      return RadioField.builder(rf).withDefaultValue(stringValue(value)).build();
    if (field instanceof CheckboxField cf)
      return CheckboxField.builder(cf).withDefaultValue(stringValue(value)).build();
    if (field instanceof ListField lf)
      return ListField.builder(lf).withDefaultValue(stringValue(value)).build();
    throw new IllegalArgumentException("set_literal_default_value does not support field class "
        + field.getClass().getSimpleName() + " — use set_iri_default_value (it covers IRI "
        + "and controlled-term fields), or check whether the field type supports "
        + "a default at all (static fields do not).");
  }

  private static String stringValue(Object value)
  {
    if (value == null)
      throw new IllegalArgumentException("value must not be null");
    return value.toString();
  }

  private static Number numericValue(Object value)
  {
    if (value == null)
      throw new IllegalArgumentException("value must not be null");
    if (value instanceof Number n) return n;
    if (value instanceof String s) {
      try {
        return new BigDecimal(s);
      } catch (NumberFormatException e) {
        throw new IllegalArgumentException("numeric default value must be a number "
            + "(or a numeric string); got '" + s + "'");
      }
    }
    throw new IllegalArgumentException("numeric default value must be a number (got "
        + value.getClass().getSimpleName() + ")");
  }

  private static String formatErrors(ValidationReport report)
  {
    StringBuilder sb = new StringBuilder();
    int i = 0;
    for (ErrorItem err : report.getErrors()) {
      if (i++ > 0) sb.append("; ");
      sb.append(err.toString());
      if (i >= 5) {
        sb.append("; ... (").append(report.getErrors().size() - i).append(" more)");
        break;
      }
    }
    return sb.length() == 0 ? "(no error details)" : sb.toString();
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
