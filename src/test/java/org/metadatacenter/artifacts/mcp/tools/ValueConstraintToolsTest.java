package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.TemplateSchemaArtifact;
import org.metadatacenter.artifacts.model.valueconstraint.ValueConstraintArtifact;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests for create_value_constraint, validate/render value constraints, and bind_field_value_constraint (#11). */
final class ValueConstraintToolsTest
{
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String VC_ID =
      "https://repo.metadatacenter.org/value-constraints/10000000-0000-4000-8000-000000000099";

  @Test void create_validate_and_render_value_constraints_across_all_rule_families() throws Exception
  {
    String strVc = ok(invoke(CreateValueConstraintTool::handler, "create_value_constraint", Map.of(
        "name", "Specimen ID",
        "datatype", "xsd:string",
        "min_length", 6,
        "max_length", 16,
        "regex", "^SP-[A-Z0-9]+$",
        "id", VC_ID,
        "version", "1.0.0",
        "status", "published")));
    assertValid(strVc);

    String numVc = ok(invoke(CreateValueConstraintTool::handler, "create_value_constraint", Map.of(
        "name", "Temperature",
        "datatype", "xsd:decimal",
        "min_value", 30.0,
        "max_value", 45.0,
        "decimal_places", 1,
        "unit", "Cel")));
    assertValid(numVc);

    String tempVc = ok(invoke(CreateValueConstraintTool::handler, "create_value_constraint", Map.of(
        "name", "Collection Date",
        "datatype", "xsd:date",
        "granularity", "day")));
    assertValid(tempVc);

    String boolVc = ok(invoke(CreateValueConstraintTool::handler, "create_value_constraint", Map.of(
        "name", "Consent Given",
        "datatype", "xsd:boolean")));
    assertValid(boolVc);

    String durVc = ok(invoke(CreateValueConstraintTool::handler, "create_value_constraint", Map.of(
        "name", "Follow-up Window",
        "datatype", "xsd:duration",
        "min_value", "P1D",
        "max_value", "P365D",
        "coarsest_granularity", "day",
        "finest_granularity", "day")));
    assertValid(durVc);

    String codedVc = ok(invoke(CreateValueConstraintTool::handler, "create_value_constraint", Map.of(
        "name", "Disease Branch",
        "datatype", "iri",
        "id", "https://repo.metadatacenter.org/value-constraints/10000000-0000-4000-8000-000000000088",
        "version", "1.0.0",
        "status", "published",
        "values", List.of(Map.of(
            "type", "branch",
            "vocabulary", Map.of("system", "bioportal", "acronym", "DOID", "name", "Human Disease Ontology"),
            "termBaseIri", "http://purl.obolibrary.org/obo/DOID_4",
            "termBaseLabel", "disease",
            "termMaxDepth", 0)),
        "exclude", List.of(Map.of(
            "type", "term",
            "vocabulary", Map.of("system", "bioportal", "acronym", "DOID"),
            "termIri", "http://purl.obolibrary.org/obo/DOID_162",
            "termLabel", "cancer")))));
    assertValid(codedVc);

    // Render coded value constraint to JSON and validate JSON too
    String codedJson = ok(invoke(RenderSchemaArtifactTool::handler, "render_schema_artifact", Map.of(
        "schema_artifact", codedVc, "format", "json")));
    assertValid(codedJson);

    ValueConstraintArtifact parsed = ArtifactExchange.readValueConstraint(codedJson);
    assertEquals("Disease Branch", parsed.name());
    assertEquals("iri", parsed.datatype());
  }

  @Test void bind_field_value_constraint_works_across_bindable_types_and_attaches_to_template()
  {
    String publishedStringVc = ok(invoke(CreateValueConstraintTool::handler, "create_value_constraint", Map.of(
        "name", "Specimen ID",
        "datatype", "xsd:string",
        "min_length", 6,
        "max_length", 16,
        "regex", "^SP-[A-Z0-9]+$",
        "id", VC_ID,
        "version", "1.0.0",
        "status", "published")));

    String textField = ok(invoke(CreateFieldTool::handler, "create_field", Map.of(
        "type", "text-field", "name", "Tube ID", "min_length", 2, "preferred_label", "Tube identifier")));

    // Bind with the published constraint supplied — validates compatibility and projected JSON snapshot
    String boundField = ok(invoke(BindFieldValueConstraintTool::handler, "bind_field_value_constraint", Map.of(
        "field", textField,
        "constraint_id", VC_ID,
        "constraint_version", "1.0.0",
        "constraint", publishedStringVc)));

    assertTrue(boundField.contains("modelVersion: 1.7.0"), boundField);
    assertTrue(boundField.contains("constraint:"), boundField);
    assertFalse(boundField.contains("minLength:"), "inline rules must be cleared on binding: " + boundField);

    FieldSchemaArtifact parsedBound = ArtifactExchange.readField(boundField);
    assertTrue(parsedBound.valueConstraintBinding().isPresent());
    assertEquals(VC_ID, parsedBound.valueConstraintBinding().get().reference().id().toString());
    assertEquals("1.0.0", parsedBound.valueConstraintBinding().get().reference().version().toString());
    assertEquals("Tube identifier", parsedBound.preferredLabel().orElseThrow());

    // Attach the bound field to a template — preserves constraint binding AND assigns propertyIri
    String template = ok(invoke(CreateTemplateTool::handler, "create_template", Map.of("name", "Lab Form")));
    template = ok(invoke(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", boundField, "key", "tube_id")));

    TemplateSchemaArtifact parsedTemplate = ArtifactExchange.readTemplate(template);
    FieldSchemaArtifact embedded = parsedTemplate.getFieldSchemaArtifact("tube_id");
    assertTrue(embedded.valueConstraintBinding().isPresent(), "binding must survive add_field");
    assertTrue(embedded.propertyUri().isPresent(), "ordinary bound field must get a propertyIri");

    // Reject datatype mismatch when constraint is supplied
    String numericField = ok(invoke(CreateFieldTool::handler, "create_field", Map.of(
        "type", "numeric-field", "name", "Count")));
    McpSchema.CallToolResult mismatch = invoke(BindFieldValueConstraintTool::handler, "bind_field_value_constraint", Map.of(
        "field", numericField,
        "constraint_id", VC_ID,
        "constraint_version", "1.0.0",
        "constraint", publishedStringVc));
    assertTrue(mismatch.isError(), "numeric field bound to string constraint must be rejected");

    // Reject non-bindable field type
    String emailField = ok(invoke(CreateFieldTool::handler, "create_field", Map.of(
        "type", "email-field", "name", "Contact")));
    McpSchema.CallToolResult nonBindable = invoke(BindFieldValueConstraintTool::handler, "bind_field_value_constraint", Map.of(
        "field", emailField,
        "constraint_id", VC_ID,
        "constraint_version", "1.0.0"));
    assertTrue(nonBindable.isError(), "email-field is not bindable");
  }

  @Test void fractional_precision_is_yaml_only_for_temporal_and_duration_rules() throws Exception
  {
    for (String datatype : List.of("xsd:dateTime", "xsd:duration")) {
      boolean duration = datatype.equals("xsd:duration");
      String key = duration ? "finestGranularity" : "granularity";
      Map<String, Object> args = duration
          ? Map.of("name", "Interval", "datatype", datatype, "finest_granularity", "fractional-second")
          : Map.of("name", "Visit", "datatype", datatype, "granularity", "fractional-second", "timezone_enabled", true);
      String yaml = ok(invoke(CreateValueConstraintTool::handler, "create_value_constraint", args));
      assertTrue(yaml.contains(key + ": fractional-second"), yaml);
      assertValid(yaml);
      String json = ok(invoke(RenderSchemaArtifactTool::handler, "render_schema_artifact", Map.of(
          "schema_artifact", yaml, "format", "json")));
      assertEquals("decimalSecond", JSON.readTree(json).at("/_valueConstraints/" + key).asText());
    }
  }

  @Test void coded_rules_preserve_source_metadata_and_infer_term_kinds() throws Exception
  {
    String service = "https://example.org/ontologies/DOID";
    String yaml = ok(invoke(CreateValueConstraintTool::handler, "create_value_constraint", Map.of(
        "name", "Choices", "datatype", "iri",
        "values", List.of(
            Map.of("type", "ontology", "vocabulary", Map.of("system", "bioportal", "acronym", "DOID", "name", "Disease",
                "serviceUri", service, "version", Map.of("id", "abc123"))),
            Map.of("type", "term", "source", "caDSR", "termLabel", "Other",
                "termIri", "https://example.org/other")),
        "exclude", List.of(Map.of("type", "term", "vocabulary", Map.of("system", "bioportal", "acronym", "DOID"), "termLabel", "cancer",
            "termIri", "http://purl.obolibrary.org/obo/DOID_162")))));
    assertValid(yaml);
    assertTrue(yaml.contains("version:"), yaml);
    assertTrue(yaml.contains("serviceUri:"), yaml);
    assertFalse(yaml.contains("termType:"), yaml);
    String json = ok(invoke(RenderSchemaArtifactTool::handler, "render_schema_artifact", Map.of(
        "schema_artifact", yaml, "format", "json")));
    var rules = JSON.readTree(json).path("_valueConstraints");
    assertEquals("value", rules.at("/values/1/termType").asText(), json);
    assertEquals("class", rules.at("/exclude/0/termType").asText(), json);
    String rendered = ok(invoke(RenderSchemaArtifactTool::handler, "render_schema_artifact", Map.of(
        "schema_artifact", json, "format", "yaml", "compact", false)));
    assertEquals(yaml, rendered);
  }

  private void assertValid(String artifact) throws Exception
  {
    String report = ok(invoke(ValidateSchemaArtifactTool::handler, "validate_schema_artifact", Map.of(
        "artifact", artifact)));
    assertTrue(JSON.readTree(report).path("valid").asBoolean(), "expected valid, got: " + report);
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

  @Test void create_value_constraint_preserves_labels_and_language()
  {
    var res = CreateValueConstraintTool.handler(null, ToolCalls.request("create_value_constraint", Map.of(
        "name", "Labeled text constraint",
        "description", "With SKOS labels",
        "datatype", "xsd:string",
        "min_length", 1,
        "max_length", 50,
        "preferred_label", "Sample identifier",
        "alternate_labels", List.of("Specimen ID", "Biosample ID"),
        "language", "en")));
    ValueConstraintArtifact vc = ArtifactExchange.readValueConstraint(ok(res));
    assertEquals(java.util.Optional.of("Sample identifier"), vc.preferredLabel());
    assertEquals(List.of("Specimen ID", "Biosample ID"), vc.alternateLabels());
    assertEquals(java.util.Optional.of("en"), vc.language());
  }

  @Test void replace_field_supports_unresolved_bound_yaml_field_and_preserves_order()
  {
    String t0 = ok(CreateTemplateTool.handler(null, ToolCalls.request("create_template", Map.of(
        "name", "Bound replace template",
        "description", "Replace child with bound field"))));
    String f1 = ok(CreateFieldTool.handler(null, ToolCalls.request("create_field", Map.of(
        "type", "text-field", "name", "First", "description", "First field"))));
    String f2 = ok(CreateFieldTool.handler(null, ToolCalls.request("create_field", Map.of(
        "type", "text-field", "name", "Second", "description", "Second field"))));
    String t1 = ok(AddFieldTool.handler(null, ToolCalls.request("add_field", Map.of(
        "parent", t0, "child", f1, "key", "first"))));
    String t2 = ok(AddFieldTool.handler(null, ToolCalls.request("add_field", Map.of(
        "parent", t1, "child", f2, "key", "second"))));

    String bound = ok(BindFieldValueConstraintTool.handler(null, ToolCalls.request("bind_field_value_constraint", Map.of(
        "field", f1,
        "constraint_id", "https://repo.metadatacenter.org/value-constraints/11111111-1111-1111-1111-111111111111",
        "constraint_version", "1.0.0"))));
    var replaced = ReplaceFieldTool.handler(null, ToolCalls.request("replace_field", Map.of(
        "parent", t2, "child", bound, "key", "first")));
    TemplateSchemaArtifact parsed = ArtifactExchange.readTemplate(ok(replaced));
    assertEquals(List.of("first", "second"), parsed.templateUi().order());
    assertTrue(parsed.fieldSchemas().get("first").valueConstraintBinding().isPresent());
  }
}
