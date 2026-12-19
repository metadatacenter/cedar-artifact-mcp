package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.fields.constraints.OntologyValueConstraint;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * MCP tool {@code set_ontology_constraint} — pins a controlled-term field to all
 * classes from a named ontology. The canonical input tuple ({@code ontology_iri},
 * {@code ontology_acronym}, {@code ontology_name}) matches what
 * {@code bioportal-term-mcp}'s {@code get_ontology} returns.
 */
public final class SetOntologyConstraintTool
{
  private SetOntologyConstraintTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("field", Map.of(
        "type", "string",
        "description",
        "CEDAR controlled-term field as YAML (the kind 'create_field' with "
            + "type='controlled-term-field' or 'render_schema_artifact' with format: json returns)."));
    properties.put("ontology_iri", Map.of(
        "type", "string",
        "description", "Canonical IRI for the ontology."));
    properties.put("ontology_acronym", Map.of(
        "type", "string",
        "description", "Ontology acronym (e.g. 'DOID')."));
    properties.put("ontology_name", Map.of(
        "type", "string",
        "description", "Human-readable ontology name (e.g. 'Human Disease Ontology')."));

    Map<String, Object> schema = ToolSchemas.object(properties,
        List.of("field", "ontology_iri", "ontology_acronym", "ontology_name"));

    return McpSchema.Tool.builder("set_ontology_constraint", schema)
        .title("Pin a controlled-term field to an ontology")
        .description(
            "Attaches an ontology-level value constraint to a CEDAR controlled-term field, "
                + "scoping its permissible values to all classes from a named ontology. "
                + "Returns the updated field as expanded YAML, re-validated with CedarValidator."
                + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String fieldJson = stringArg(args, "field");
    String ontologyIri = stringArg(args, "ontology_iri");
    String ontologyAcronym = stringArg(args, "ontology_acronym");
    String ontologyName = stringArg(args, "ontology_name");

    if (isBlank(ontologyIri)) return error("ontology_iri is required and must not be blank");
    if (isBlank(ontologyAcronym)) return error("ontology_acronym is required and must not be blank");
    if (isBlank(ontologyName)) return error("ontology_name is required and must not be blank");

    URI iri;
    try {
      iri = new URI(ontologyIri);
    } catch (URISyntaxException e) {
      return error("ontology_iri is not a valid URI: " + e.getMessage());
    }

    // Record canonical iri explicitly alongside the 3.0.9-required uri slot; once the
    // library bumps to 3.0.10, uri can be omitted completely.
    OntologyValueConstraint constraint = new OntologyValueConstraint(
        iri, ontologyAcronym, ontologyName,
        Optional.empty(), Optional.of(iri), Optional.empty(), Optional.empty(), Optional.empty());
    return ControlledTermConstraints.apply(fieldJson, builder ->
        builder.withOntologyValueConstraint(constraint));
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
