package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.ControlledTermField;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.reader.ArtifactParseException;
import org.metadatacenter.artifacts.model.reader.JsonArtifactReader;
import org.metadatacenter.model.ModelNodeNames;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool {@code remove_term_exclusion} — removes a per-term {@code delete} exclusion action from
 * an inline CEDAR controlled-term field, the inverse of {@code add_term_exclusion}. Any stored
 * {@code move} actions and all other {@code delete} actions are preserved unchanged.
 */
public final class RemoveTermExclusionTool
{
  private static final JsonArtifactReader READER = new JsonArtifactReader();

  private RemoveTermExclusionTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("field", Map.of(
        "type", "string",
        "description",
        "Inline CEDAR controlled-term field as YAML or JSON Schema carrying at least one "
            + "per-term exclusion (delete action). Bound fields are refused."));
    properties.put("term_iri", Map.of(
        "type", "string",
        "description", "Absolute IRI of the excluded term whose delete action should be removed."));
    properties.put("source_acronym", Map.of(
        "type", "string",
        "description",
        "Optional source ontology acronym (e.g. 'DOID') to narrow removal when the same term IRI "
            + "is excluded from multiple sources."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("field", "term_iri"));

    return McpSchema.Tool.builder("remove_term_exclusion", schema)
        .title("Remove a per-term exclusion from a controlled-term field")
        .description(
            "Removes matching per-term exclusion (delete) action(s) for term_iri from an inline "
                + "CEDAR controlled-term field — the inverse of add_term_exclusion. All other "
                + "actions (including any stored move actions) and whole-constraint entries are "
                + "preserved unchanged. Returns the updated field as expanded YAML, re-validated "
                + "with CedarValidator." + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String fieldText = stringArg(args, "field");
    if (fieldText == null || fieldText.isBlank())
      return error("field is required and must not be blank");

    URI termIri;
    try {
      termIri = PropertyIris.optionalAbsoluteIri(args, "term_iri");
      if (termIri == null) return error("term_iri is required and must not be blank");
    } catch (IllegalArgumentException e) {
      return error(ArtifactExchange.reason(e));
    }

    String sourceFilter = null;
    if (args.containsKey("source_acronym") && args.get("source_acronym") != null) {
      Object rawSource = args.get("source_acronym");
      if (!(rawSource instanceof String s))
        return error("source_acronym must be a string (got " + ArtifactExchange.jsonType(rawSource) + ")");
      if (!s.isBlank()) sourceFilter = s.trim();
    }

    ObjectNode fieldNode;
    try {
      fieldNode = ArtifactExchange.toObjectNode(fieldText);
    } catch (RuntimeException e) {
      return error("field parse failed: " + e.getMessage());
    }

    if (fieldNode.has("_valueConstraintRef"))
      return error("A bound field takes its rules from its published constraint. Inline edits are refused.");

    FieldSchemaArtifact incoming;
    try {
      incoming = READER.readFieldSchemaArtifact(fieldNode);
    } catch (ArtifactParseException e) {
      return error("field rejected by reader: " + e.getMessage());
    } catch (RuntimeException e) {
      return error("field reader failed: " + ArtifactExchange.reason(e));
    }
    if (!(incoming instanceof ControlledTermField))
      return error("field is not a controlled-term field, so it carries no term exclusions");

    ObjectNode valueConstraints = fieldNode.withObject("_valueConstraints");
    JsonNode actionsNode = valueConstraints.get(ModelNodeNames.VALUE_CONSTRAINTS_ACTIONS);
    if (!(actionsNode instanceof ArrayNode actions) || actions.isEmpty())
      return error("no term exclusion for '" + termIri + "' on this field (field has no actions)");

    String targetIri = termIri.toString();
    int removed = 0;
    for (int i = actions.size() - 1; i >= 0; i--) {
      JsonNode action = actions.get(i);
      if (!ModelNodeNames.VALUE_CONSTRAINTS_ACTION_DELETE.equals(
          action.path(ModelNodeNames.VALUE_CONSTRAINTS_ACTION).asText()))
        continue;
      if (!targetIri.equals(action.path(ModelNodeNames.VALUE_CONSTRAINTS_TERM_URI).asText()))
        continue;
      if (sourceFilter != null
          && !sourceFilter.equals(action.path(ModelNodeNames.VALUE_CONSTRAINTS_SOURCE).asText()))
        continue;
      actions.remove(i);
      removed++;
    }

    if (removed == 0)
      return error("no exclusion action for '" + targetIri + "'"
          + (sourceFilter == null ? "" : " in source '" + sourceFilter + "'")
          + "; current exclusions:" + describeExclusions(actions));

    if (actions.isEmpty())
      valueConstraints.remove(ModelNodeNames.VALUE_CONSTRAINTS_ACTIONS);

    FieldSchemaArtifact updated;
    try {
      updated = READER.readFieldSchemaArtifact(fieldNode);
    } catch (ArtifactParseException e) {
      return error("updated field rejected by reader: " + e.getMessage());
    } catch (RuntimeException e) {
      return error("field reader failed: " + ArtifactExchange.reason(e));
    }

    String validationError = ArtifactExchange.validateField(updated);
    if (validationError != null)
      return error("updated field failed CedarValidator: " + validationError);

    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(ArtifactExchange.exchangeYaml(updated)).build()))
        .isError(false)
        .build();
  }

  private static String describeExclusions(ArrayNode actions)
  {
    StringBuilder sb = new StringBuilder();
    for (JsonNode action : actions) {
      if (!ModelNodeNames.VALUE_CONSTRAINTS_ACTION_DELETE.equals(
          action.path(ModelNodeNames.VALUE_CONSTRAINTS_ACTION).asText()))
        continue;
      sb.append("\n  ")
          .append(action.path(ModelNodeNames.VALUE_CONSTRAINTS_TERM_URI).asText())
          .append(" (source: ")
          .append(action.path(ModelNodeNames.VALUE_CONSTRAINTS_SOURCE).asText())
          .append(")");
    }
    return sb.length() == 0 ? " (none)" : sb.toString();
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
