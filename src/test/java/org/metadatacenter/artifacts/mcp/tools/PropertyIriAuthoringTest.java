package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.metadatacenter.artifacts.model.core.ElementSchemaArtifact;
import org.metadatacenter.artifacts.model.core.TemplateSchemaArtifact;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import java.util.function.BiFunction;

/**
 * Verifies MCP child property-IRI assignment, retention across edits, read/render non-minting,
 * instance {@code @context} propagation, dynamic attribute preservation, and conflict rejection.
 */
final class PropertyIriAuthoringTest
{
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern GENERATED_PROPERTY_IRI = Pattern.compile(
      "^https://schema\\.metadatacenter\\.org/properties/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");

  @Test void add_field_mints_property_iri_for_ordinary_fields_and_preserves_supplied_iri()
  {
    String template = createTemplate("Study", "https://repo.metadatacenter.org/templates/10000000-0000-4000-8000-000000000001");
    String titleField = createField("text-field", "Title");
    String notesField = createField("text-area-field", "Notes");

    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", titleField, "key", "title",
        "property_iri", "https://schema.org/name")));
    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", notesField, "key", "notes")));

    TemplateSchemaArtifact parsed = ArtifactExchange.readTemplate(template);
    assertEquals("https://schema.org/name",
        parsed.getFieldSchemaArtifact("title").propertyUri().orElseThrow().toString());
    String generated = parsed.getFieldSchemaArtifact("notes").propertyUri().orElseThrow().toString();
    assertTrue(GENERATED_PROPERTY_IRI.matcher(generated).matches(), "expected generated UUID IRI, got: " + generated);
  }

  @Test void static_and_attribute_value_fields_do_not_mint_property_iris()
  {
    String template = createTemplate("Special", null);
    String section = createField("static-section-break", "Section");
    String attrs = createField("attribute-value-field", "Custom");
    String explicitAttrs = createField("attribute-value-field", "ExplicitCustom");

    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", section, "key", "sec")));
    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", attrs, "key", "custom")));
    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", explicitAttrs, "key", "explicit_custom",
        "property_iri", "https://example.org/customGroup")));

    TemplateSchemaArtifact parsed = ArtifactExchange.readTemplate(template);
    assertTrue(parsed.getFieldSchemaArtifact("sec").propertyUri().isEmpty(),
        "static field must not carry a minted propertyUri");
    assertTrue(parsed.getFieldSchemaArtifact("custom").propertyUri().isEmpty(),
        "attribute-value group must not auto-mint a propertyUri");
    assertEquals("https://example.org/customGroup",
        parsed.getFieldSchemaArtifact("explicit_custom").propertyUri().orElseThrow().toString(),
        "explicit attribute-value group mapping must be preserved");

    McpSchema.CallToolResult staticWithIri = invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", section, "key", "sec2",
        "property_iri", "https://example.org/bad"));
    assertTrue(staticWithIri.isError(), "static field must reject explicit property_iri");
  }

  @Test void rejects_relative_and_malformed_property_iri()
  {
    String template = createTemplate("Study", null);
    String field = createField("text-field", "Title");

    for (String bad : List.of("relative/path", "not a uri", "http://example.org/\u0007bad")) {
      McpSchema.CallToolResult res = invokeTool(AddFieldTool::handler, "add_field", Map.of(
          "parent", template, "child", field, "key", "title", "property_iri", bad));
      assertTrue(res.isError(), "expected rejection for malformed property_iri: " + bad);
      assertTrue(errorText(res).contains("property_iri"), errorText(res));
    }
  }

  @Test void property_iris_are_retained_across_edits_reorders_replacements_and_annotations()
  {
    String template = createTemplate("Study", null);
    String f1 = createField("text-field", "First");
    String f2 = createField("text-field", "Second");
    String f3 = createField("numeric-field", "Count");

    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", f1, "key", "first")));
    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", f2, "key", "second",
        "property_iri", "https://schema.org/alternateName")));

    TemplateSchemaArtifact afterAdd = ArtifactExchange.readTemplate(template);
    String firstIri = afterAdd.getFieldSchemaArtifact("first").propertyUri().orElseThrow().toString();
    String secondIri = afterAdd.getFieldSchemaArtifact("second").propertyUri().orElseThrow().toString();
    assertTrue(GENERATED_PROPERTY_IRI.matcher(firstIri).matches());
    assertEquals("https://schema.org/alternateName", secondIri);

    // Reorder children — both IRIs stay identical
    template = ok(invokeTool(ReorderChildrenTool::handler, "reorder_children", Map.of(
        "parent", template, "keys", List.of("second", "first"))));
    TemplateSchemaArtifact afterReorder = ArtifactExchange.readTemplate(template);
    assertEquals(firstIri, afterReorder.getFieldSchemaArtifact("first").propertyUri().orElseThrow().toString());
    assertEquals(secondIri, afterReorder.getFieldSchemaArtifact("second").propertyUri().orElseThrow().toString());

    // Replace field without specifying property_iri — slot's existing IRI is retained
    template = ok(invokeTool(ReplaceFieldTool::handler, "replace_field", Map.of(
        "parent", template, "child", f3, "key", "first", "name", "Renamed Count")));
    TemplateSchemaArtifact afterReplace = ArtifactExchange.readTemplate(template);
    assertEquals(firstIri, afterReplace.getFieldSchemaArtifact("first").propertyUri().orElseThrow().toString(),
        "replacing a child without property_iri must retain the slot's existing property IRI");

    // Annotate template — IRIs stay identical
    template = ok(invokeTool(SetLiteralAnnotationTool::handler, "set_literal_annotation", Map.of(
        "artifact", template, "annotation", "https://example.org/note", "value", "reviewed")));
    TemplateSchemaArtifact afterAnnotate = ArtifactExchange.readTemplate(template);
    assertEquals(firstIri, afterAnnotate.getFieldSchemaArtifact("first").propertyUri().orElseThrow().toString());
    assertEquals(secondIri, afterAnnotate.getFieldSchemaArtifact("second").propertyUri().orElseThrow().toString());
  }

  @Test void read_and_render_tools_never_mint_missing_property_iris(@TempDir Path tempDir) throws Exception
  {
    String unmappedYaml = """
        type: template
        name: Legacy
        children:
          - key: title
            type: text-field
            name: Title
        """;

    // YAML states every child's property IRI or is refused, so a missing one is reported and not minted.
    McpSchema.CallToolResult yaml = invokeTool(RenderSchemaArtifactTool::handler, "render_schema_artifact",
        Map.of("schema_artifact", unmappedYaml, "format", "yaml", "compact", false));
    assertTrue(yaml.isError());
    assertTrue(errorText(yaml).contains("Missing property IRI") && errorText(yaml).contains("title"), errorText(yaml));

    String renderedJson = ok(invokeTool(RenderSchemaArtifactTool::handler, "render_schema_artifact", Map.of(
        "schema_artifact", unmappedYaml, "format", "json")));
    JsonNode jsonNode = JSON.readTree(renderedJson);
    assertTrue(jsonNode.path("properties").path("@context").path("properties").path("title").isMissingNode(),
        "render_schema_artifact (json) must not mint propertyIri");

    Path file = tempDir.resolve("legacy.yaml");
    Files.writeString(file, unmappedYaml);
    String readBack = ok(invokeTool(ReadArtifactFileTool::handler, "read_artifact_file", Map.of(
        "path", file.toString(), "format", "json")));
    assertTrue(JSON.readTree(readBack).at("/properties/@context/properties/title").isMissingNode(),
        "read_artifact_file must not mint propertyIri");
  }

  @Test void multi_call_workflow_with_nested_repeated_elements_dynamic_attributes_and_conflict_rejection() throws Exception
  {
    String templateId = "https://repo.metadatacenter.org/templates/20000000-0000-4000-8000-000000000002";

    // Build nested Address element with one supplied vocabulary IRI and one generated IRI
    String address = ok(invokeTool(CreateElementTool::handler, "create_element", Map.of("name", "Address")));
    String street = createField("text-field", "Street");
    String postal = createField("text-field", "Postal Code");
    address = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", address, "child", street, "key", "street",
        "property_iri", "https://schema.org/streetAddress")));
    address = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", address, "child", postal, "key", "postal")));

    address = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", address, "child", createField("attribute-value-field", "Features"), "key", "features")));
    ElementSchemaArtifact parsedAddress = ArtifactExchange.readElement(address);
    String postalIri = parsedAddress.getFieldSchemaArtifact("postal").propertyUri().orElseThrow().toString();
    assertTrue(GENERATED_PROPERTY_IRI.matcher(postalIri).matches());

    // Build template with ordinary field, repeated nested element, static field, and attribute-value group
    String template = createTemplate("Participant", templateId);
    String fullName = createField("text-field", "Full Name");
    String divider = createField("static-section-break", "Details");
    String extra = createField("attribute-value-field", "Extra");

    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", fullName, "key", "full_name",
        "property_iri", "https://schema.org/name")));
    template = ok(invokeTool(AddElementTool::handler, "add_element", Map.of(
        "parent", template, "child", address, "key", "addresses",
        "isMultiInstance", true, "minItems", 1)));
    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", divider, "key", "divider")));
    template = ok(invokeTool(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", extra, "key", "Extra")));

    TemplateSchemaArtifact parsedTemplate = ArtifactExchange.readTemplate(template);
    String addressesIri = parsedTemplate.getElementSchemaArtifact("addresses").propertyUri().orElseThrow().toString();
    assertTrue(GENERATED_PROPERTY_IRI.matcher(addressesIri).matches());
    // Nested postal IRI must be preserved verbatim when element is added to template
    assertEquals(postalIri, parsedTemplate.getElementSchemaArtifact("addresses")
        .getFieldSchemaArtifact("postal").propertyUri().orElseThrow().toString());

    // Create instance, populate fields, nested repeated element, and dynamic attribute with property_iri
    String instance = ok(invokeTool(CreateTemplateInstanceTool::handler, "create_template_instance", Map.of(
        "template", template, "name", "Participant 1")));
    instance = ok(invokeTool(SetLiteralFieldValueTool::handler, "set_literal_field_value", Map.of(
        "template", template, "instance", instance, "field_path", "full_name", "value", "Ada Lovelace")));

    String elemInst = ok(invokeTool(CreateElementInstanceTool::handler, "create_element_instance", Map.of(
        "element", address)));
    instance = ok(invokeTool(SetElementInstanceTool::handler, "set_element_instance", Map.of(
        "template", template, "instance", instance, "field_path", "addresses[0]", "element_instance", elemInst)));
    instance = ok(invokeTool(SetLiteralFieldValueTool::handler, "set_literal_field_value", Map.of(
        "template", template, "instance", instance, "field_path", "addresses[0]/street", "value", "12 St James Sq")));
    instance = ok(invokeTool(SetLiteralFieldValueTool::handler, "set_literal_field_value", Map.of(
        "template", template, "instance", instance, "field_path", "addresses[0]/postal", "value", "SW1Y 4LB")));
    instance = ok(invokeTool(SetAttributeValueTool::handler, "set_attribute_value", Map.of(
        "template", template, "instance", instance, "field_path", "Extra",
        "attribute_name", "cohort", "value", "alpha",
        "property_iri", "https://example.org/cohort")));

    instance = ok(invokeTool(SetAttributeValueTool::handler, "set_attribute_value", Map.of(
        "template", template, "instance", instance, "field_path", "addresses[0]/features",
        "attribute_name", "building", "value", "office")));

    // Update dynamic attribute value without repeating property_iri — mapping must be retained!
    instance = ok(invokeTool(SetAttributeValueTool::handler, "set_attribute_value", Map.of(
        "template", template, "instance", instance, "field_path", "Extra",
        "attribute_name", "cohort", "value", "beta")));

    // Render complete JSON-LD via 2-arg renderer overload and validate
    String instanceJsonText = ok(invokeTool(RenderInstanceArtifactTool::handler, "render_instance_artifact", Map.of(
        "instance_artifact", instance, "template_artifact", template, "format", "json")));
    JsonNode instanceJson = JSON.readTree(instanceJsonText);
    assertTrue(GENERATED_PROPERTY_IRI.matcher(instanceJson.path("addresses").get(0)
        .path("@context").path("building").asText()).matches());
    assertTrue(instanceJson.path("@context").path("building").isMissingNode());
    assertEquals("https://schema.org/name", instanceJson.path("@context").path("full_name").asText());
    assertEquals(addressesIri, instanceJson.path("@context").path("addresses").asText());
    assertEquals("https://example.org/cohort", instanceJson.path("@context").path("cohort").asText());
    assertEquals("beta", instanceJson.path("cohort").path("@value").asText());
    assertTrue(instanceJson.path("@context").path("divider").isMissingNode());
    assertTrue(instanceJson.path("@context").path("Extra").isMissingNode());

    JsonNode addr0 = instanceJson.path("addresses").get(0);
    assertEquals("https://schema.org/streetAddress", addr0.path("@context").path("street").asText());
    assertEquals(postalIri, addr0.path("@context").path("postal").asText());
    assertEquals("12 St James Sq", addr0.path("street").path("@value").asText());

    String report = ok(invokeTool(ValidateInstanceArtifactTool::handler, "validate_instance_artifact", Map.of(
        "schema_artifact", template, "instance_artifact", instance)));
    assertTrue(JSON.readTree(report).path("valid").asBoolean(), report);

    // Conflicting @context IRI must stop edits and renders, and fail validation
    ObjectNode conflicting = (ObjectNode) JSON.readTree(instanceJsonText);
    ((ObjectNode) conflicting.get("@context")).put("full_name", "https://example.org/conflicting");

    McpSchema.CallToolResult editConflict = invokeTool(SetLiteralFieldValueTool::handler, "set_literal_field_value", Map.of(
        "template", template, "instance", conflicting.toString(), "field_path", "full_name", "value", "Grace"));
    assertTrue(editConflict.isError(), "conflicting root @context IRI must be refused on edit");
    assertTrue(errorText(editConflict).contains("conflicting property IRI"), errorText(editConflict));

    McpSchema.CallToolResult renderConflict = invokeTool(RenderInstanceArtifactTool::handler, "render_instance_artifact", Map.of(
        "instance_artifact", conflicting.toString(), "template_artifact", template, "format", "json"));
    assertTrue(renderConflict.isError(), "conflicting root @context IRI must be refused on render");

    String conflictReport = ok(invokeTool(ValidateInstanceArtifactTool::handler, "validate_instance_artifact", Map.of(
        "schema_artifact", template, "instance_artifact", conflicting.toString())));
    assertFalse(JSON.readTree(conflictReport).path("valid").asBoolean(),
        "conflicting @context IRI must report valid=false: " + conflictReport);

    // Nested element conflict must also stop edits
    ObjectNode nestedConflict = (ObjectNode) JSON.readTree(instanceJsonText);
    ((ObjectNode) nestedConflict.path("addresses").get(0).get("@context"))
        .put("street", "https://example.org/wrongStreet");
    McpSchema.CallToolResult nestedEditConflict = invokeTool(SetLiteralFieldValueTool::handler, "set_literal_field_value", Map.of(
        "template", template, "instance", nestedConflict.toString(), "field_path", "addresses[0]/street", "value", "99 Oak"));
    assertTrue(nestedEditConflict.isError(), "conflicting nested element @context IRI must be refused");
    assertTrue(errorText(nestedEditConflict).contains("addresses[0]/street"), errorText(nestedEditConflict));

    // Unsetting dynamic attribute removes its @context entry cleanly
    String afterUnset = ok(invokeTool(UnsetAttributeValueTool::handler, "unset_attribute_value", Map.of(
        "template", template, "instance", instance, "field_path", "Extra", "attribute_name", "cohort")));
    String afterUnsetJson = ok(invokeTool(RenderInstanceArtifactTool::handler, "render_instance_artifact", Map.of(
        "instance_artifact", afterUnset, "template_artifact", template, "format", "json")));
    assertTrue(JSON.readTree(afterUnsetJson).path("@context").path("cohort").isMissingNode());
    assertNotEquals("", addressesIri);
  }

  private static String createTemplate(String name, String id)
  {
    Map<String, Object> args = id == null ? Map.of("name", name) : Map.of("name", name, "id", id);
    return ok(invokeTool(CreateTemplateTool::handler, "create_template", args));
  }

  private static String createField(String type, String name)
  {
    return ok(invokeTool(CreateFieldTool::handler, "create_field", Map.of("type", type, "name", name)));
  }

  private static McpSchema.CallToolResult invokeTool(
      BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult> handler,
      String name, Map<String, Object> args)
  {
    return handler.apply(null, ToolCalls.request(name, args));
  }

  private static String textOf(McpSchema.CallToolResult result)
  {
    return ((McpSchema.TextContent) result.content().get(0)).text();
  }

  private static String errorText(McpSchema.CallToolResult result)
  {
    return Boolean.TRUE.equals(result.isError()) ? textOf(result) : "";
  }

  private static String ok(McpSchema.CallToolResult result)
  {
    assertFalse(result.isError(), errorText(result));
    return textOf(result);
  }
}
