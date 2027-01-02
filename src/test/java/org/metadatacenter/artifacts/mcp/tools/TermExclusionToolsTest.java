package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.metadatacenter.artifacts.model.core.ControlledTermField;
import org.metadatacenter.artifacts.model.core.fields.constraints.ControlledTermValueConstraints;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests for add_term_exclusion and remove_term_exclusion on ontology constraints. */
final class TermExclusionToolsTest
{
  @Test void add_and_remove_term_exclusion_round_trip_on_ontology_constraint()
  {
    String field = ok(invoke(CreateFieldTool::handler, "create_field", Map.of(
        "type", "controlled-term-field", "name", "Disease")));
    field = ok(invoke(SetOntologyConstraintTool::handler, "set_ontology_constraint", Map.of(
        "field", field,
        "ontology_iri", "https://data.bioontology.org/ontologies/DOID",
        "ontology_acronym", "DOID",
        "ontology_name", "Human Disease Ontology")));

    // Add a term exclusion to the ontology constraint
    String withExclusion = ok(invoke(AddTermExclusionTool::handler, "add_term_exclusion", Map.of(
        "field", field,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_162")));

    assertTrue(withExclusion.contains("exclusions:"));
    assertFalse(withExclusion.contains("actions:"));
    ControlledTermField parsed = (ControlledTermField) ArtifactExchange.readField(withExclusion);
    List<URI> exclusions = ((ControlledTermValueConstraints) parsed.valueConstraints().orElseThrow())
        .ontologies().get(0).exclusions();
    assertEquals(List.of(URI.create("http://purl.obolibrary.org/obo/DOID_162")), exclusions);

    // Adding the exact same exclusion again is idempotent (no duplicate)
    String deduped = ok(invoke(AddTermExclusionTool::handler, "add_term_exclusion", Map.of(
        "field", withExclusion,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_162",
        "source_acronym", "DOID")));
    assertEquals(1, ((ControlledTermValueConstraints) ((ControlledTermField) ArtifactExchange.readField(deduped))
        .valueConstraints().orElseThrow()).ontologies().get(0).exclusions().size());

    // Removing the exclusion clears it cleanly
    String afterRemove = ok(invoke(RemoveTermExclusionTool::handler, "remove_term_exclusion", Map.of(
        "field", deduped,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_162")));
    assertTrue(((ControlledTermValueConstraints) ((ControlledTermField) ArtifactExchange.readField(afterRemove))
        .valueConstraints().orElseThrow()).ontologies().get(0).exclusions().isEmpty());
    assertFalse(afterRemove.contains("exclusions:"));

    // Removing a non-existent exclusion fails cleanly
    McpSchema.CallToolResult miss = invoke(RemoveTermExclusionTool::handler, "remove_term_exclusion", Map.of(
        "field", afterRemove,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_7"));
    assertTrue(miss.isError());
  }

  @Test void requires_source_acronym_when_multiple_ontologies_exist()
  {
    String field = ok(invoke(CreateFieldTool::handler, "create_field", Map.of(
        "type", "controlled-term-field", "name", "Disease")));
    field = ok(invoke(SetOntologyConstraintTool::handler, "set_ontology_constraint", Map.of(
        "field", field,
        "ontology_iri", "https://data.bioontology.org/ontologies/DOID",
        "ontology_acronym", "DOID",
        "ontology_name", "Human Disease Ontology")));
    field = ok(invoke(SetOntologyConstraintTool::handler, "set_ontology_constraint", Map.of(
        "field", field,
        "ontology_iri", "https://data.bioontology.org/ontologies/MONDO",
        "ontology_acronym", "MONDO",
        "ontology_name", "Mondo Disease Ontology")));

    McpSchema.CallToolResult ambiguous = invoke(AddTermExclusionTool::handler, "add_term_exclusion", Map.of(
        "field", field,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_162"));
    assertTrue(ambiguous.isError());

    String targeted = ok(invoke(AddTermExclusionTool::handler, "add_term_exclusion", Map.of(
        "field", field,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_162",
        "source_acronym", "DOID")));
    ControlledTermValueConstraints vc = (ControlledTermValueConstraints)
        ((ControlledTermField) ArtifactExchange.readField(targeted)).valueConstraints().orElseThrow();
    assertEquals(List.of(URI.create("http://purl.obolibrary.org/obo/DOID_162")), vc.ontologies().get(0).exclusions());
    assertTrue(vc.ontologies().get(1).exclusions().isEmpty());
  }

  @Test void rejects_field_without_ontology_constraint()
  {
    String field = ok(invoke(CreateFieldTool::handler, "create_field", Map.of(
        "type", "controlled-term-field", "name", "Disease")));
    field = ok(invoke(SetBranchConstraintTool::handler, "set_branch_constraint", Map.of(
        "field", field,
        "ontology_name", "Human Disease Ontology",
        "ontology_acronym", "DOID",
        "branch_iri", "http://purl.obolibrary.org/obo/DOID_4",
        "branch_label", "disease")));

    McpSchema.CallToolResult res = invoke(AddTermExclusionTool::handler, "add_term_exclusion", Map.of(
        "field", field,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_162"));
    assertTrue(res.isError());
  }

  private static McpSchema.CallToolResult invoke(
      BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult> handler,
      String name, Map<String, Object> args)
  {
    return handler.apply(null, ToolCalls.request(name, args));
  }

  private static String ok(McpSchema.CallToolResult r)
  {
    assertFalse(r.isError(), ((McpSchema.TextContent) r.content().get(0)).text());
    return ((McpSchema.TextContent) r.content().get(0)).text();
  }
}
