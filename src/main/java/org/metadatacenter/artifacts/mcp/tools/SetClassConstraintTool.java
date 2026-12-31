package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.yaml.YamlConstants;
import org.metadatacenter.artifacts.model.core.fields.constraints.ValueType;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool {@code set_class_constraint} adds one ontology term or local choice to
 * a controlled-term field. The canonical input tuple ({@code class_iri}, {@code ontology_acronym},
 * {@code pref_label}) matches what a terminology MCP like {@code bioportal-term-mcp}'s
 * {@code get_class} returns.
 *
 * <p>The constraint entry carries two labels with distinct roles: {@code prefLabel} is
 * the term's canonical name in its source ontology, and {@code label} is the display
 * override the CEDAR editor lets a curator set for this template. They are almost always
 * identical, so {@code label} is optional here and defaults to {@code pref_label}.
 */
public final class SetClassConstraintTool
{
  private SetClassConstraintTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("field", Map.of(
        "type", "string",
        "description",
        "A controlled-term field in YAML or JSON Schema. A text field can also be promoted."));
    properties.put("class_iri", Map.of(
        "type", "string",
        "description", "Absolute IRI of the chosen term."));
    properties.put("source", Map.of("type", "string",
        "description", "Optional list provenance. Omit both source and vocabulary acronym for a CEDAR list value."));
    properties.put("ontology_acronym", Map.of(
        "type", "string",
        "description", "Vocabulary acronym for an ontology lookup. Omit for a listed answer."));
    properties.put("pref_label", Map.of(
        "type", "string",
        "description",
        "The preferred term label at its source."));
    properties.put("label", Map.of(
        "type", "string",
        "description",
        "Optional display override: how the value is shown in templates and forms built "
            + "from this field. Defaults to pref_label — supply it only to deliberately "
            + "rename how the class appears."));

    Map<String, Object> schema = ToolSchemas.object(properties,
        List.of("field", "class_iri", "pref_label"));

    return McpSchema.Tool.builder("set_class_constraint", schema)
        .title("Add one term to a controlled-term field")
        .description(
            "Adds a type: term entry for an ontology class or a listed choice. "
                + "Returns the updated field as "
                + "expanded YAML, re-validated with CedarValidator." + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String fieldJson = stringArg(args, "field");
    String classIri = stringArg(args, "class_iri");
    String ontologyAcronym = stringArg(args, "ontology_acronym");
    String label = stringArg(args, "label");
    String prefLabel = stringArg(args, "pref_label");

    if (isBlank(classIri)) return error("class_iri is required and must not be blank");
    if (args.containsKey("source") && args.containsKey("ontology_acronym"))
      return error("Use either source or ontology_acronym");
    if (args.containsKey("ontology_acronym") && (!(args.get("ontology_acronym") instanceof String) || ontologyAcronym == null || ontologyAcronym.isBlank()))
      return error("ontology_acronym must be nonblank text");
    if (args.containsKey("source") && (!(args.get("source") instanceof String text) || text.isBlank()))
      return error("source must be nonblank text");
    if (isBlank(prefLabel)) return error("pref_label is required and must not be blank");
    if (isBlank(label)) label = prefLabel;  // display override; canonical name when absent

    URI iri;
    try {
      iri = new URI(classIri);
    } catch (URISyntaxException e) {
      return error("class_iri is not a valid URI: " + e.getMessage());
    }

    ValueType kind = ontologyAcronym == null ? ValueType.VALUE : ValueType.ONTOLOGY_CLASS;
    String source = ontologyAcronym == null ? (String)args.getOrDefault("source", YamlConstants.DEFAULT_LIST_SOURCE) : ontologyAcronym.trim();
    String displayLabel = label;
    return ControlledTermConstraints.apply(fieldJson, builder ->
        builder.withClassValueConstraint(iri, source, displayLabel, prefLabel, kind));
  }

  private static @Nullable String stringArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    return raw == null ? null : raw.toString();
  }

  private static boolean isBlank(@Nullable String s) { return s == null || s.isBlank(); }

  private static McpSchema.CallToolResult error(String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build()))
        .isError(true)
        .build();
  }
}
