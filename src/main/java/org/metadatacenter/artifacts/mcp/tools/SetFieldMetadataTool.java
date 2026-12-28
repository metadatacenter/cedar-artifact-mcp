package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifactBuilder;
import org.metadatacenter.artifacts.model.reader.ArtifactParseException;
import org.metadatacenter.artifacts.model.yaml.YamlConstants;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool {@code set_field_metadata} — sets, updates, or clears per-field question metadata
 * ({@code skos:prefLabel}, {@code skos:altLabel}, and {@code language}) on a standalone CEDAR
 * field schema artifact.
 */
public final class SetFieldMetadataTool
{
  private SetFieldMetadataTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("field", Map.of(
        "type", "string",
        "description",
        "CEDAR field as YAML (the exchange form) or JSON Schema."));
    properties.put("preferred_label", Map.of(
        "type", "string",
        "description",
        "Preferred question text (skos:prefLabel) shown by forms instead of the field name. "
            + "Optional: omit to keep the current value; pass an empty string \"\" to clear it."));
    properties.put("alternate_labels", Map.of(
        "type", "array",
        "items", Map.of("type", "string"),
        "description",
        "Further alternative question phrasings (skos:altLabel). Optional: omit to keep the "
            + "current list; pass an empty array [] to clear them."));
    properties.put("language", Map.of(
        "type", "string",
        "description",
        "Language tag for the field labels (e.g. \"en\", \"hu\"). Optional: omit to keep the "
            + "current value; pass an empty string \"\" to clear it."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("field"));

    return McpSchema.Tool.builder("set_field_metadata", schema)
        .title("Set per-field question metadata (prefLabel, altLabel, language)")
        .description(
            "Sets, updates, or clears skos:prefLabel (preferred_label), skos:altLabel "
                + "(alternate_labels), and language on a standalone CEDAR field. Omitted parameters "
                + "keep their existing values; pass empty string \"\" or [] to clear. Returns the "
                + "updated field as expanded YAML, re-validated with CedarValidator."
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

    boolean hasPref = args.containsKey("preferred_label");
    boolean hasAlt = args.containsKey("alternate_labels");
    boolean hasLang = args.containsKey("language");
    if (!hasPref && !hasAlt && !hasLang)
      return error("supply at least one of preferred_label, alternate_labels, or language");

    String prefLabel = null;
    if (hasPref) {
      Object raw = args.get("preferred_label");
      if (raw == null)
        prefLabel = "";
      else if (raw instanceof String s)
        prefLabel = s.trim();
      else
        return error("preferred_label must be a string (got " + ArtifactExchange.jsonType(raw) + ")");
    }

    List<String> altLabels = null;
    if (hasAlt) {
      try {
        altLabels = parseStringList(args.get("alternate_labels"), "alternate_labels");
      } catch (IllegalArgumentException e) {
        return error(e.getMessage());
      }
    }

    String language = null;
    if (hasLang) {
      Object raw = args.get("language");
      if (raw == null)
        language = "";
      else if (raw instanceof String s)
        language = s.trim();
      else
        return error("language must be a string (got " + ArtifactExchange.jsonType(raw) + ")");
    }

    FieldSchemaArtifact field;
    try {
      field = ArtifactExchange.readField(fieldText);
    } catch (ArtifactParseException e) {
      return error("field rejected by reader: " + e.getMessage());
    } catch (RuntimeException e) {
      return error("field parse failed: " + ArtifactExchange.reason(e));
    }

    // Because FieldSchemaArtifactBuilder.withPreferredLabel rejects null, clearing an existing
    // preferredLabel goes through the canonical YAML map when needed; otherwise use the typed builder.
    FieldSchemaArtifact updated;
    try {
      boolean clearPref = hasPref && prefLabel != null && prefLabel.isEmpty() && field.preferredLabel().isPresent();
      if (clearPref) {
        LinkedHashMap<String, Object> map = ArtifactExchange.parseYamlMap(ArtifactExchange.exchangeYaml(field));
        map.remove(YamlConstants.PREF_LABEL);
        if (hasAlt && altLabels != null) {
          if (altLabels.isEmpty()) map.remove(YamlConstants.ALT_LABEL);
          else map.put(YamlConstants.ALT_LABEL, new ArrayList<>(altLabels));
        }
        if (hasLang && language != null) {
          if (language.isEmpty()) map.remove(YamlConstants.LANGUAGE);
          else map.put(YamlConstants.LANGUAGE, language);
        }
        updated = ArtifactExchange.readFieldSchemaYaml(map);
      } else {
        FieldSchemaArtifactBuilder<?> builder = FieldSchemaArtifactBuilder.builder(field);
        if (hasPref && prefLabel != null && !prefLabel.isEmpty())
          builder.withPreferredLabel(prefLabel);
        if (hasAlt && altLabels != null)
          builder.withAlternateLabels(altLabels);
        if (hasLang && language != null)
          builder.withLanguage(language.isEmpty() ? null : language);
        updated = builder.build();
      }
    } catch (RuntimeException e) {
      return error("set_field_metadata failed: " + ArtifactExchange.reason(e));
    }

    if (!ArtifactExchange.hasUnresolvedBinding(updated)) {
      String validationError = ArtifactExchange.validateField(updated);
      if (validationError != null)
        return error("updated field failed CedarValidator: " + validationError);
    }

    String yaml;
    try {
      yaml = ArtifactExchange.exchangeYaml(updated);
    } catch (RuntimeException e) {
      return error("failed to render updated field as YAML: " + e.getMessage());
    }

    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(yaml).build()))
        .isError(false)
        .build();
  }

  static List<String> parseStringList(@Nullable Object raw, String argName)
  {
    if (raw == null)
      return List.of();
    if (!(raw instanceof List<?> list))
      throw new IllegalArgumentException(argName + " must be an array of strings (got "
          + ArtifactExchange.jsonType(raw) + ")");
    List<String> values = new ArrayList<>(list.size());
    for (Object item : list) {
      if (!(item instanceof String s) || s.isBlank())
        throw new IllegalArgumentException(argName + " entries must be non-blank strings");
      values.add(s.trim());
    }
    return values;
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
