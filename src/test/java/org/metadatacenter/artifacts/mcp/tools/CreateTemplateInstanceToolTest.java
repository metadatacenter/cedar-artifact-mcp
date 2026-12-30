package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the {@code create_template_instance} tool. A created instance is <em>sparse</em>: unset
 * fields are omitted from the YAML (no `value: null`, no `{}`). The structural completeness the
 * template requires lives at the JSON boundary — {@code validate_instance_artifact} and
 * {@code render_instance_artifact} (format: json) inflate the instance against the template. So the headline check is
 * that the instance validates, and structural assertions are made against the inflated JSON
 * (see {@link #inflatedJson}).
 */
final class CreateTemplateInstanceToolTest
{

  /** Stands in for a template a repository has stored: only such a template can be based on. */
  private static final String STORED_TEMPLATE_IRI =
      "https://repo.metadatacenter.org/templates/f0c1a2b3-4d5e-6f70-8192-a3b4c5d6e7f8";
  private ObjectMapper jackson;

  @BeforeEach void setUp() { jackson = new ObjectMapper(); }

  @Test void empty_template_yields_minimal_valid_instance() throws Exception
  {
    String templateJson = createTemplate("Demographics");

    McpSchema.CallToolResult result = invoke(Map.of(
        "template", templateJson));

    assertFalse(result.isError(), errorText(result));
    ObjectNode rendered = parseJson(result);

    assertEquals("Demographics", rendered.path("schema:name").asText(),
        "default name should be the template's schema:name");
    assertEquals(templateId(templateJson), rendered.path("schema:isBasedOn").asText());

    assertValidatesAgainst(rendered, templateJson);
  }

  @Test void template_with_text_field_child_seeds_empty_field_instance() throws Exception
  {
    String templateJson = compileTemplate(
        "type: template\n"
            + "id: " + STORED_TEMPLATE_IRI + "\n"
            + "name: Patient\n"
            + "description: Patient template\n"
            + "version: 0.0.1\n"
            + "status: draft\n"
            + "modelVersion: 1.6.0\n"
            + "children:\n"
            + "  - key: patient_name\n"
            + "    configuration:\n"
            + "      propertyIri: https://example.org/patient_name\n"
            + "    type: text-field\n"
            + "    name: Patient name\n"
            + "    description: Free-text patient name\n");

    McpSchema.CallToolResult result = invoke(Map.of(
        "template", templateJson,
        "name", "Patient 42"));

    assertFalse(result.isError(), errorText(result));
    ObjectNode rendered = parseJson(result);

    assertEquals("Patient 42", rendered.path("schema:name").asText());
    JsonNode child = inflatedJson(result, templateJson).path("patient_name");
    assertTrue(child.isObject(),
        "patient_name must appear as a child object on the inflated instance; got:\n" + rendered);

    assertValidatesAgainst(rendered, templateJson);
  }

  @Test void numeric_field_child_seeds_instance_with_xsd_type() throws Exception
  {
    // Numeric typed-literal instances must carry both @value and @type — the
    // per-field sub-schema lists both as required. A skeleton instance that
    // omits @type fails CedarValidator with
    // "object has missing required properties (['@type']), /Age".
    String templateJson = compileTemplate(
        "type: template\n"
            + "id: " + STORED_TEMPLATE_IRI + "\n"
            + "name: PatientStudy\n"
            + "modelVersion: 1.6.0\n"
            + "version: 0.0.1\n"
            + "status: draft\n"
            + "children:\n"
            + "  - key: Age\n"
            + "    configuration:\n"
            + "      propertyIri: https://example.org/age\n"
            + "    type: numeric-field\n"
            + "    name: Age\n"
            + "    datatype: xsd:int\n");

    McpSchema.CallToolResult result = invoke(Map.of(
        "template", templateJson));

    assertFalse(result.isError(), errorText(result));
    ObjectNode rendered = inflatedJson(result, templateJson);

    JsonNode age = rendered.path("Age");
    assertTrue(age.isObject(), "Age must appear as a child object; got:\n" + rendered);
    assertTrue(age.has("@type"),
        "Age sub-instance must carry @type (xsd:int) so the template's sub-schema "
            + "validates; got: " + age);
    assertEquals("xsd:int", age.path("@type").asText(),
        "Age @type must match the field's declared xsd:int datatype");

    assertValidatesAgainst(rendered, templateJson);
  }

  @Test void temporal_field_child_seeds_instance_with_xsd_type() throws Exception
  {
    String templateJson = compileTemplate(
        "type: template\n"
            + "id: " + STORED_TEMPLATE_IRI + "\n"
            + "name: WithTemporal\n"
            + "modelVersion: 1.6.0\n"
            + "version: 0.0.1\n"
            + "status: draft\n"
            + "children:\n"
            + "  - key: visit_date\n"
            + "    configuration:\n"
            + "      propertyIri: https://example.org/visit_date\n"
            + "    type: temporal-field\n"
            + "    name: Visit date\n"
            + "    datatype: xsd:date\n"
            + "    granularity: day\n");

    McpSchema.CallToolResult result = invoke(Map.of(
        "template", templateJson));

    assertFalse(result.isError(), errorText(result));
    ObjectNode rendered = inflatedJson(result, templateJson);

    JsonNode child = rendered.path("visit_date");
    assertTrue(child.has("@type"),
        "temporal sub-instance must carry @type matching the field's xsd:date; got: " + child);
    assertEquals("xsd:date", child.path("@type").asText());

    assertValidatesAgainst(rendered, templateJson);
  }

  @Test void multi_instance_field_seeds_empty_array() throws Exception
  {
    String templateJson = compileTemplate(
        "type: template\n"
            + "id: " + STORED_TEMPLATE_IRI + "\n"
            + "name: Patient with tags\n"
            + "description: Multi-instance test\n"
            + "version: 0.0.1\n"
            + "status: draft\n"
            + "modelVersion: 1.6.0\n"
            + "children:\n"
            + "  - key: tags\n"
            + "    type: text-field\n"
            + "    name: Tag\n"
            + "    configuration:\n"
            + "      propertyIri: https://example.org/tags\n"
            + "      multiple: true\n");

    McpSchema.CallToolResult result = invoke(Map.of(
        "template", templateJson));

    assertFalse(result.isError(), errorText(result));
    ObjectNode rendered = inflatedJson(result, templateJson);

    JsonNode tags = rendered.path("tags");
    assertTrue(tags.isArray(),
        "multi-instance child must render as a JSON array; got: " + tags);
    assertEquals(0, tags.size(), "empty multi-instance child must be an empty array");
  }

  @Test void reports_an_unmapped_element_before_returning_an_invalid_instance()
  {
    String template = compileTemplate("type: template\nid: " + STORED_TEMPLATE_IRI + "\n"
        + "name: With address\nchildren:\n"
        + "  - key: address\n    type: element\n    name: Address\n"
        + "    children:\n"
        + "      - key: street\n        type: text-field\n        name: Street\n");
    McpSchema.CallToolResult result = invoke(Map.of("template", template));
    assertTrue(result.isError());
    assertTrue(errorText(result).contains("address") && errorText(result).contains("property IRI"),
        errorText(result));
  }

  @Test void nested_element_is_recursively_populated() throws Exception
  {
    String templateJson = compileTemplate(
        "type: template\n"
            + "id: " + STORED_TEMPLATE_IRI + "\n"
            + "name: With address\n"
            + "description: Template with nested element\n"
            + "version: 0.0.1\n"
            + "status: draft\n"
            + "modelVersion: 1.6.0\n"
            + "children:\n"
            + "  - key: address\n"
            + "    configuration:\n"
            + "      propertyIri: https://schema.org/address\n"
            + "    type: element\n"
            + "    name: Address\n"
            + "    description: Postal address\n"
            + "    modelVersion: 1.6.0\n"
            + "    children:\n"
            + "      - key: street\n"
            + "        configuration:\n"
            + "          propertyIri: https://schema.org/streetAddress\n"
            + "        type: text-field\n"
            + "        name: Street\n");

    McpSchema.CallToolResult result = invoke(Map.of(
        "template", templateJson));

    assertFalse(result.isError(), errorText(result));
    ObjectNode rendered = inflatedJson(result, templateJson);

    assertEquals("https://schema.org/address", rendered.path("@context").path("address").asText());
    JsonNode addr = rendered.path("address");
    assertEquals("https://schema.org/streetAddress", addr.path("@context").path("street").asText());
    assertTrue(addr.isObject(),
        "single-instance element child must render as an object; got: " + addr);
    assertTrue(addr.path("street").isObject(),
        "nested field instance must appear inside the element; got address:\n" + addr);

    assertValidatesAgainst(rendered, templateJson);
  }

  @Test void attribute_value_field_seeds_empty_group() throws Exception
  {
    // attribute-value fields live in a separate map (attributeValueFieldInstanceGroups)
    // on the parent instance — the walker must seed them with an empty inner map so
    // the LLM can later populate per-attribute fields without the group placeholder
    // being missing.
    String templateJson = compileTemplate(
        "type: template\n"
            + "id: " + STORED_TEMPLATE_IRI + "\n"
            + "name: With av\n"
            + "description: Template with attribute-value field\n"
            + "version: 0.0.1\n"
            + "status: draft\n"
            + "modelVersion: 1.6.0\n"
            + "children:\n"
            + "  - key: extras\n"
            + "    type: attribute-value-field\n"
            + "    name: Extras\n");

    McpSchema.CallToolResult result = invoke(Map.of(
        "template", templateJson));

    assertFalse(result.isError(), errorText(result));
    ObjectNode rendered = inflatedJson(result, templateJson);

    // The attribute-value group renders as an array of attribute-name strings under
    // the group's key. An empty group renders as an empty array.
    JsonNode extras = rendered.path("extras");
    assertTrue(extras.isArray(),
        "empty attribute-value group must render as a JSON array; got: " + extras);
    assertEquals(0, extras.size(),
        "freshly-seeded attribute-value group must be empty");
  }

  @Test void static_fields_are_skipped() throws Exception
  {
    // static-section-break is a UI marker with no instance representation; the
    // walker must skip it without erroring.
    String templateJson = compileTemplate(
        "type: template\n"
            + "id: " + STORED_TEMPLATE_IRI + "\n"
            + "name: With static\n"
            + "description: Template with a static field\n"
            + "version: 0.0.1\n"
            + "status: draft\n"
            + "modelVersion: 1.6.0\n"
            + "children:\n"
            + "  - key: section\n"
            + "    type: static-section-break\n"
            + "    name: Section\n"
            + "  - key: note\n"
            + "    configuration:\n"
            + "      propertyIri: https://example.org/note\n"
            + "    type: text-field\n"
            + "    name: Note\n");

    McpSchema.CallToolResult result = invoke(Map.of(
        "template", templateJson));

    assertFalse(result.isError(), errorText(result));
    ObjectNode rendered = inflatedJson(result, templateJson);

    assertTrue(rendered.path("note").isObject(),
        "non-static field should be populated; got: " + rendered);
    assertTrue(rendered.path("section").isMissingNode(),
        "static field should be absent from the instance; got 'section': "
            + rendered.path("section"));
  }

  @Test void created_instance_is_sparse_with_no_empty_slots() throws Exception
  {
    // The user-facing guarantee: a freshly created instance carries no unset-field noise — no
    // `value: null`, no empty-mapping `{}`, and the unset fields are omitted from the YAML
    // entirely. It is still structurally complete once inflated against its template (validates).
    String templateJson = compileTemplate(
        "type: template\n"
            + "id: " + STORED_TEMPLATE_IRI + "\n"
            + "name: PatientStudy\n"
            + "modelVersion: 1.6.0\n"
            + "version: 0.0.1\n"
            + "status: draft\n"
            + "children:\n"
            + "  - key: Patient Name\n    type: text-field\n    name: Patient Name\n    configuration:\n      propertyIri: https://example.org/patient_name\n"
            + "  - key: Age\n    type: numeric-field\n    name: Age\n    datatype: xsd:int\n    configuration:\n      propertyIri: https://example.org/age\n"
            + "  - key: tags\n    type: text-field\n    name: Tag\n    configuration:\n      propertyIri: https://example.org/tags\n      multiple: true\n");

    McpSchema.CallToolResult result = invoke(Map.of("template", templateJson));
    assertFalse(result.isError(), errorText(result));
    String yaml = textOf(result);

    assertFalse(yaml.contains("value: null"),
        "a sparse instance must not carry a value: null placeholder; got:\n" + yaml);
    assertFalse(yaml.contains("{}"),
        "a sparse instance must not carry an empty-mapping {} slot; got:\n" + yaml);
    assertFalse(yaml.contains("[]"),
        "a sparse instance must not carry an empty-list [] slot; got:\n" + yaml);
    assertFalse(yaml.contains("Patient Name:"),
        "an unset field must be omitted from the sparse instance; got:\n" + yaml);
    assertFalse(yaml.contains("Age:"),
        "an unset field must be omitted from the sparse instance; got:\n" + yaml);

    // Sparse, but still complete once inflated at the JSON boundary.
    assertValidatesAgainst(parseJson(result), templateJson);
  }

  @Test void carries_no_instance_id_when_omitted() throws Exception
  {
    // The instance names nothing until CEDAR creates it (DESIGN.md Principle 10). isBasedOn is
    // unaffected: it names the stored template, which does have an identity.
    String templateJson = createTemplate("Demographics");
    McpSchema.CallToolResult result = invoke(Map.of("template", templateJson));

    assertFalse(result.isError(), errorText(result));
    ObjectNode rendered = parseJson(result);
    assertTrue(rendered.path("@id").isMissingNode() || rendered.path("@id").isNull(),
        "an unsaved instance must name no artifact; got: " + rendered.path("@id"));
    assertEquals(templateId(templateJson), rendered.path("schema:isBasedOn").asText(),
        "the instance still names the template it is based on");
  }

  @Test void preserves_supplied_instance_id() throws Exception
  {
    String id = "https://repo.metadatacenter.org/template-instances/abc-123";
    McpSchema.CallToolResult result = invoke(Map.of(
        "template", createTemplate("Demographics"),
        "id", id));

    assertFalse(result.isError(), errorText(result));
    assertEquals(id, parseJson(result).get("@id").asText(),
        "a supplied instance id must be preserved, not overwritten by minting");
  }

  @Test void rejects_relative_instance_id()
  {
    McpSchema.CallToolResult result = invoke(Map.of(
        "template", createTemplate("Demographics"),
        "id", "template-instances/abc-123"));

    assertTrue(result.isError(), "a non-absolute instance id should produce an error result");
    assertTrue(errorText(result).toLowerCase().contains("absolute"),
        "error should explain the id must be absolute; got: " + errorText(result));
  }

  @Test void rejects_missing_template()
  {
    McpSchema.CallToolResult result = invoke(Map.of());
    assertTrue(result.isError());
    assertTrue(errorText(result).contains("template"));
  }

  // -----------------------------------------------------------------
  // helpers
  // -----------------------------------------------------------------

  private static McpSchema.CallToolResult invoke(Map<String, Object> arguments)
  {
    return CreateTemplateInstanceTool.handler(null,
        ToolCalls.request("create_template_instance", arguments));
  }

  private static String createTemplate(String name)
  {
    McpSchema.CallToolResult result = CreateTemplateTool.handler(null,
        ToolCalls.request("create_template", Map.of("name", name, "id", STORED_TEMPLATE_IRI)));
    assertFalse(result.isError(),
        "fixture template must build cleanly; got: " + errorText(result));
    return textOf(result);
  }

  private static String compileTemplate(String yaml)
  {
    McpSchema.CallToolResult result = RenderSchemaArtifactTool.handler(null,
        ToolCalls.request("render_schema_artifact",
            Map.of("schema_artifact", yaml, "format", "json")));
    assertFalse(result.isError(),
        "fixture template YAML must compile cleanly; got: " + errorText(result));
    return textOf(result);
  }

  private void assertValidatesAgainst(JsonNode instanceJson, String templateJson) throws Exception
  {
    McpSchema.CallToolResult result = ValidateInstanceArtifactTool.handler(null,
        ToolCalls.request("validate_instance_artifact", Map.of(
            "schema_artifact", templateJson,
            "instance_artifact", jackson.writeValueAsString(instanceJson))));
    assertFalse(result.isError(), errorText(result));
    JsonNode report = jackson.readTree(textOf(result));
    assertTrue(report.path("valid").asBoolean(),
        "skeleton instance must validate against its template; got report:\n"
            + report.toPrettyString());
  }

  /**
   * Inflate the created (sparse) instance against its template and render the complete CEDAR
   * JSON, so structural assertions (child objects, @type seeds, nested elements) apply to the
   * full instance — which is exactly what validation and export operate on.
   */
  private ObjectNode inflatedJson(McpSchema.CallToolResult result, String templateJson) throws Exception
  {
    McpSchema.CallToolResult json = RenderInstanceArtifactTool.handler(null,
        ToolCalls.request("render_instance_artifact", Map.of(
            "instance_artifact", textOf(result), "template_artifact", templateJson, "format", "json")));
    assertFalse(json.isError(), errorText(json));
    return (ObjectNode) jackson.readTree(textOf(json));
  }

  /**
   * Read the tool's expanded YAML instance back to the model and render its JSON so JSON-key
   * assertions (schema:name, child objects, @type, arrays) apply — exercising the instance YAML
   * round trip end to end.
   */
  @SuppressWarnings("unchecked")
  private ObjectNode parseJson(McpSchema.CallToolResult result)
  {
    String text = textOf(result);
    Object parsed = new org.yaml.snakeyaml.Yaml().load(text);
    assertTrue(parsed instanceof java.util.Map, "result must be a YAML mapping; got: " + text);
    java.util.LinkedHashMap<String, Object> map = new java.util.LinkedHashMap<>();
    ((java.util.Map<Object, Object>) parsed).forEach((k, v) -> map.put(String.valueOf(k), v));
    var instance = ArtifactExchange.readTemplateInstanceYaml(map);
    return new org.metadatacenter.artifacts.model.renderer.JsonArtifactRenderer()
        .renderTemplateInstanceArtifact(instance);
  }

  private static String textOf(McpSchema.CallToolResult result)
  {
    assertNotNull(result.content());
    assertFalse(result.content().isEmpty());
    return ((McpSchema.TextContent) result.content().get(0)).text();
  }

  private static String errorText(McpSchema.CallToolResult result)
  {
    if (result.content() == null || result.content().isEmpty()) return "(no content)";
    return ((McpSchema.TextContent) result.content().get(0)).text();
  }
  /** The @id the fixture template carries; isBasedOn must always equal it. */
  private String templateId(String templateYaml)
  {
    // Canonical YAML quotes an identifier, as it quotes every string that is not a structural token.
    java.util.regex.Matcher m =
        java.util.regex.Pattern.compile("(?m)^id: \"?([^\"\\s]+)\"?$").matcher(templateYaml);
    assertTrue(m.find(), "fixture template must carry an id:; got:\n" + templateYaml);
    return m.group(1);
  }

  @Test void template_without_id_is_rejected_with_guidance()
  {
    McpSchema.CallToolResult result = invoke(Map.of(
        "template", "type: template\nname: No Identity\n"));
    assertTrue(result.isError(), "an id-less template cannot yield an isBasedOn");
    assertTrue(errorText(result).contains("@id"), errorText(result));
    assertTrue(errorText(result).contains("isBasedOn"), errorText(result));
  }

  @Test void a_compact_template_is_filled_when_the_stored_template_is_named()
  {
    // A minimal template with no id names no stored artifact, so the caller supplies isBasedOn.
    // This is the flow after authoring: save the template, then fill it.
    String storedTemplate = "https://repo.metadatacenter.org/templates/5c48700a-4163-436d-8daa-95af7311cded";
    McpSchema.CallToolResult result = invoke(Map.of(
        "template", "type: template\nname: No Identity\n",
        "isBasedOn", storedTemplate));

    assertFalse(result.isError(), errorText(result));
    assertTrue(textOf(result).contains(storedTemplate), textOf(result));
  }

}
