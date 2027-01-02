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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool {@code add_term_exclusion} — adds a per-term exclusion IRI to an ontology entry in an
 * inline controlled-term field's value constraints ({@code exclusions}). Bound fields
 * ({@code _valueConstraintRef}) are refused.
 */
public final class AddTermExclusionTool
{
  private static final JsonArtifactReader READER = new JsonArtifactReader();

  private AddTermExclusionTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("field", Map.of(
        "type", "string",
        "description",
        "Inline CEDAR controlled-term field as YAML or JSON Schema carrying at least one "
            + "ontology constraint (bound fields with constraint references are refused)."));
    properties.put("term_iri", Map.of(
        "type", "string",
        "description", "Absolute IRI of the ontology term/class to exclude."));
    properties.put("source_acronym", Map.of(
        "type", "string",
        "description",
        "Optional ontology acronym (e.g. 'DOID') identifying which ontology constraint to update. "
            + "Required when the field carries more than one ontology constraint."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("field", "term_iri"));

    return McpSchema.Tool.builder("add_term_exclusion", schema)
        .title("Exclude a term from a controlled-term field ontology constraint")
        .description(
            "Adds a term IRI to an ontology constraint's exclusions list on an inline CEDAR "
                + "controlled-term field. Idempotent when the term is already excluded. Use "
                + "remove_term_exclusion to undo. Returns the updated field as expanded YAML, "
                + "re-validated with CedarValidator."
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

    URI termIri;
    try {
      termIri = PropertyIris.optionalAbsoluteIri(args, "term_iri");
      if (termIri == null) return error("term_iri is required and must not be blank");
    } catch (IllegalArgumentException e) {
      return error(ArtifactExchange.reason(e));
    }

    String sourceAcronym = null;
    if (args.containsKey("source_acronym") && args.get("source_acronym") != null) {
      Object rawSource = args.get("source_acronym");
      if (!(rawSource instanceof String s) || s.isBlank())
        return error("source_acronym must be nonblank text");
      sourceAcronym = s.trim();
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
      return error("field is not a controlled-term field, so it cannot carry ontology exclusions");

    ObjectNode valueConstraints = fieldNode.withObject("_valueConstraints");
    JsonNode ontologiesNode = valueConstraints.get(ModelNodeNames.VALUE_CONSTRAINTS_ONTOLOGIES);
    if (!(ontologiesNode instanceof ArrayNode ontologies) || ontologies.isEmpty())
      return error("field has no ontology constraint to exclude terms from; add an ontology constraint first");

    List<ObjectNode> matches = new ArrayList<>();
    List<String> acronyms = new ArrayList<>();
    for (JsonNode item : ontologies) {
      if (!(item instanceof ObjectNode ontology)) continue;
      String acronym = ontology.path(ModelNodeNames.VALUE_CONSTRAINTS_ACRONYM).asText("");
      acronyms.add(acronym);
      if (sourceAcronym == null || sourceAcronym.equals(acronym))
        matches.add(ontology);
    }

    if (matches.isEmpty())
      return error("no ontology constraint with acronym '" + sourceAcronym
          + "'; present ontologies: " + String.join(", ", acronyms));
    if (sourceAcronym == null && matches.size() > 1)
      return error("field has multiple ontology constraints (" + String.join(", ", acronyms)
          + "); specify source_acronym");

    String targetIri = termIri.toString();
    for (ObjectNode ontology : matches) {
      JsonNode existing = ontology.get(ModelNodeNames.VALUE_CONSTRAINTS_EXCLUSIONS);
      ArrayNode exclusions = existing instanceof ArrayNode arr
          ? arr
          : ontology.putArray(ModelNodeNames.VALUE_CONSTRAINTS_EXCLUSIONS);
      boolean alreadyPresent = false;
      for (JsonNode entry : exclusions) {
        if (targetIri.equals(entry.asText())) {
          alreadyPresent = true;
          break;
        }
      }
      if (!alreadyPresent)
        exclusions.add(targetIri);
    }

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
