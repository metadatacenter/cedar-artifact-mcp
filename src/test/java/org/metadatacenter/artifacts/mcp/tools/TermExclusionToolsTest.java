package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.metadatacenter.artifacts.model.core.ControlledTermField;
import org.metadatacenter.artifacts.model.core.fields.constraints.ControlledTermValueConstraints;
import org.metadatacenter.artifacts.model.core.fields.constraints.ControlledTermValueConstraintsAction;
import org.metadatacenter.artifacts.model.core.fields.constraints.ValueConstraintsActionType;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests for add_term_exclusion and remove_term_exclusion (#8), including preserving stored move actions. */
final class TermExclusionToolsTest
{
  @Test void add_and_remove_term_exclusion_round_trip_and_preserve_stored_move_actions()
  {
    String field = ok(invoke(CreateFieldTool::handler, "create_field", Map.of(
        "type", "controlled-term-field", "name", "Disease")));
    field = ok(invoke(SetBranchConstraintTool::handler, "set_branch_constraint", Map.of(
        "field", field,
        "ontology_name", "Human Disease Ontology",
        "ontology_acronym", "DOID",
        "branch_iri", "http://purl.obolibrary.org/obo/DOID_4",
        "branch_label", "disease")));

    // Inject a legacy MOVE action into the JSON representation to prove it is carried unchanged
    ObjectNode json = ArtifactExchange.toObjectNode(field);
    ArrayNode actions = json.withObject("/_valueConstraints").putArray("actions");
    ObjectNode move = actions.addObject();
    move.put("termUri", "http://purl.obolibrary.org/obo/DOID_7");
    move.put("source", "DOID");
    move.put("type", "OntologyClass");
    move.put("action", "move");
    move.put("sourceUri", "https://data.bioontology.org/ontologies/DOID");
    move.put("to", 0);

    // Add an exclusion (DELETE action)
    String withExclusion = ok(invoke(AddTermExclusionTool::handler, "add_term_exclusion", Map.of(
        "field", json.toString(),
        "term_iri", "http://purl.obolibrary.org/obo/DOID_162",
        "source_acronym", "DOID",
        "source_iri", "https://data.bioontology.org/ontologies/DOID")));

    assertTrue(withExclusion.contains("serviceUri:"));
    assertFalse(withExclusion.contains("sourceUri:"));
    assertFalse(withExclusion.contains("termType:"));
    ControlledTermField parsed = (ControlledTermField) ArtifactExchange.readField(withExclusion);
    List<ControlledTermValueConstraintsAction> parsedActions =
        ((ControlledTermValueConstraints) parsed.valueConstraints().orElseThrow()).actions();
    assertEquals(2, parsedActions.size(), "must hold both stored move and added delete action");
    assertTrue(parsedActions.stream().anyMatch(a -> a.action() == ValueConstraintsActionType.MOVE));
    assertTrue(parsedActions.stream().anyMatch(a -> a.action() == ValueConstraintsActionType.DELETE
        && a.termUri().toString().equals("http://purl.obolibrary.org/obo/DOID_162")));

    // Adding the exact same exclusion again is idempotent (no duplicate)
    String deduped = ok(invoke(AddTermExclusionTool::handler, "add_term_exclusion", Map.of(
        "field", withExclusion,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_162",
        "source_acronym", "DOID",
        "source_iri", "https://data.bioontology.org/ontologies/DOID")));
    assertEquals(2, ((ControlledTermValueConstraints) ((ControlledTermField) ArtifactExchange.readField(deduped))
        .valueConstraints().orElseThrow()).actions().size());

    // Removing the exclusion removes only the DELETE action; stored MOVE remains intact
    String afterRemove = ok(invoke(RemoveTermExclusionTool::handler, "remove_term_exclusion", Map.of(
        "field", deduped,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_162")));
    List<ControlledTermValueConstraintsAction> remaining =
        ((ControlledTermValueConstraints) ((ControlledTermField) ArtifactExchange.readField(afterRemove))
            .valueConstraints().orElseThrow()).actions();
    assertEquals(1, remaining.size());
    assertEquals(ValueConstraintsActionType.MOVE, remaining.get(0).action());

    // Removing a non-existent exclusion fails cleanly (and refuses to remove the MOVE action)
    McpSchema.CallToolResult miss = invoke(RemoveTermExclusionTool::handler, "remove_term_exclusion", Map.of(
        "field", afterRemove,
        "term_iri", "http://purl.obolibrary.org/obo/DOID_7"));
    assertTrue(miss.isError(), "must not remove a move action as an exclusion");
  }

  @Test void local_exclusion_round_trips_as_json_value()
  {
    String yaml = ok(invoke(AddTermExclusionTool::handler, "add_term_exclusion", Map.of(
        "field", "type: controlled-term-field\nname: Choice\ndatatype: iri\n"
            + "values:\n  - type: ontology\n    vocabulary: {acronym: DOID, system: bioportal, name: Disease}\n",
        "term_iri", "https://example.org/choice/other", "source", "caDSR",
        "source_iri", "https://example.org/choice")));
    var action = ArtifactExchange.toObjectNode(yaml).at("/_valueConstraints/actions/0");
    assertEquals("Value", action.path("type").asText());
    assertEquals("https://example.org/choice", action.path("sourceUri").asText());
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
