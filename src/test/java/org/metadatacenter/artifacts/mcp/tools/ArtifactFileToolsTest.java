package org.metadatacenter.artifacts.mcp.tools;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests for the artifact file tools: {@code read_artifact_file}, {@code write_artifact_file}, and
 * {@code convert_artifact_file}. Covers format selection (explicit + extension-inferred), the
 * absolute-path requirement, and that the write tools return a summary rather than echoing content.
 */
final class ArtifactFileToolsTest
{
  // The reference and local rules from cedar-test-artifacts/contracts/value-constraints/bound/text.json.
  private static ObjectNode boundField()
  {
    ObjectNode field = ArtifactExchange.toObjectNode("""
        type: text-field
        name: Specimen ID at collection
        description: Enter the identifier on the collection tube.
        """);
    field.put("schema:schemaVersion", "1.7.0");
    field.putObject("_valueConstraintRef")
        .put("id", "https://repo.metadatacenter.org/value-constraints/10000000-0000-4000-8000-000000000001")
        .put("version", "1.2.2");
    field.putObject("_valueConstraints").put("requiredValue", false)
        .put("minLength", 6).put("maxLength", 16).put("regex", "^SP-[A-Z0-9]+$");
    return field;
  }

  @Test void bound_yaml_preserves_local_wording_and_exact_revision_or_fails_closed()
  {
    ObjectNode field = boundField();
    String yaml = """
        type: text-field
        name: Specimen ID at collection
        description: Enter the identifier on the collection tube.
        constraint:
          id: https://repo.metadatacenter.org/value-constraints/10000000-0000-4000-8000-000000000001
          version: 1.2.2
        """;
    var render = RenderSchemaArtifactTool.handler(null, ToolCalls.request("render_schema_artifact",
        Map.of("schema_artifact", yaml, "compact", false)));
    var edit = SetLiteralDefaultValueTool.handler(null, ToolCalls.request("set_literal_default_value",
        Map.of("field", field.toString(), "value", "SP-123")));
    assertTrue(RenderSchemaArtifactTool.handler(null, ToolCalls.request("render_schema_artifact",
        Map.of("schema_artifact", yaml, "format", "json"))).isError(), "unresolved YAML cannot supply a JSON snapshot");
    if (java.util.Arrays.stream(org.metadatacenter.artifacts.model.core.FieldSchemaArtifact.class.getMethods())
        .noneMatch(method -> method.getName().equals("valueConstraintBinding"))) {
      assertTrue(render.isError(), textOf(render));
      assertTrue(edit.isError(), textOf(edit));
      return;
    }
    assertFalse(render.isError(), textOf(render));
    assertFalse(edit.isError(), textOf(edit));
    var input = ArtifactExchange.parseYamlMap(yaml);
    var ruleChange = SetOntologyConstraintTool.handler(null, ToolCalls.request("set_ontology_constraint",
        Map.of("field", field.toString(), "ontology_iri", "https://example.org/ontologies/TEST",
            "ontology_acronym", "TEST", "ontology_name", "Example")));
    assertTrue(ruleChange.isError(), textOf(ruleChange));
    assertTrue(textOf(ruleChange).contains("bound field"), textOf(ruleChange));
    assertEquals(input.get("constraint"),
        ArtifactExchange.parseYamlMap(ArtifactExchange.renderArtifact(yaml, true, true)).get("constraint"));
    for (var result : java.util.List.of(render, edit)) {
      var output = ArtifactExchange.parseYamlMap(textOf(result));
      for (String key : input.keySet())
        assertEquals(input.get(key), output.get(key), key);
      assertEquals("1.7.0", output.get("modelVersion"));
      assertFalse(output.containsKey("regex"));
    }
    assertEquals("SP-123", ArtifactExchange.parseYamlMap(textOf(edit)).get("default"));
  }

  @Test void refuses_mixed_or_inexact_bound_yaml()
  {
    String yaml = """
        type: text-field
        name: Local name
        constraint:
          id: https://example.org/value-constraints/revision
          version: 1.2.2
        """;
    for (String invalid : java.util.List.of(yaml + "minLength: 3\n", yaml.replace("1.2.2", "latest"),
        yaml.replace("value-constraints", "template-fields"))) {
      var result = RenderSchemaArtifactTool.handler(null, ToolCalls.request("render_schema_artifact",
          Map.of("schema_artifact", invalid)));
      assertTrue(result.isError(), textOf(result));
    }
  }

  @Test void bound_field_survives_json_render_save_read_and_copy(@TempDir Path dir) throws IOException
  {
    ObjectNode field = boundField();
    String json = textOf(toJson(field.toString()));
    Path source = dir.resolve("field.json");
    Path copy = dir.resolve("copy.json");
    McpSchema.CallToolResult write = toFile(Map.of("artifact", json, "path", source.toString()));
    assertFalse(write.isError(), errorText(write));
    McpSchema.CallToolResult read = fromFile(Map.of("path", source.toString(), "format", "json"));
    assertFalse(read.isError(), errorText(read));
    assertEquals(field, ArtifactExchange.asObjectNode(textOf(read)));
    McpSchema.CallToolResult copyResult = convert(Map.of(
        "source_path", source.toString(), "dest_path", copy.toString()));
    assertFalse(copyResult.isError(), errorText(copyResult));
    assertEquals(field, ArtifactExchange.asObjectNode(Files.readString(copy)));
  }

  @Test void bound_field_cannot_lose_its_reference_during_edit_or_yaml_export(@TempDir Path dir) throws IOException
  {
    ObjectNode field = boundField();
    // The reader rejects 1.7 but silently drops the reference with the older marker.
    field.put("schema:schemaVersion", "1.6.0");
    McpSchema.CallToolResult edit = SetLiteralDefaultValueTool.handler(null, ToolCalls.request(
        "set_literal_default_value", Map.of("field", field.toString(), "value", "SP-123")));
    assertTrue(edit.isError(), textOf(edit));
    assertTrue(errorText(edit).contains("_valueConstraintRef"), errorText(edit));

    Path source = dir.resolve("field.json");
    Path dest = dir.resolve("field.yaml");
    Files.writeString(source, field.toString());
    Files.writeString(dest, "original");
    McpSchema.CallToolResult result = convert(Map.of(
        "source_path", source.toString(), "dest_path", dest.toString()));
    assertTrue(result.isError(), textOf(result));
    assertTrue(errorText(result).contains("_valueConstraintRef"), errorText(result));
    assertEquals("original", Files.readString(dest));
  }

  @Test void nested_repeated_bound_field_also_blocks_yaml_export(@TempDir Path dir)
  {
    ObjectNode template = ArtifactExchange.toObjectNode(createTemplate("Study"));
    template.withObject("/properties").putObject("Samples").put("type", "array")
        .putObject("items").putObject("properties").set("Specimen ID at collection", boundField());
    Path dest = dir.resolve("template.yaml");
    McpSchema.CallToolResult write = toFile(Map.of(
        "artifact", template.toString(), "path", dest.toString(), "compact", true));
    assertTrue(write.isError(), textOf(write));
    assertTrue(errorText(write).contains("_valueConstraintRef"), errorText(write));
    assertFalse(Files.exists(dest));
  }

  @Test void writes_json_by_extension_then_loads_back_as_yaml(@TempDir Path dir) throws IOException
  {
    Path jsonFile = dir.resolve("study.json");

    McpSchema.CallToolResult write = toFile(Map.of(
        "artifact", createTemplate("Study"), "path", jsonFile.toString()));
    assertFalse(write.isError(), errorText(write));
    assertTrue(textOf(write).contains("Wrote") && textOf(write).contains("bytes"), textOf(write));
    assertFalse(textOf(write).contains("schema:name"),
        "write must return a summary, not echo the content; got: " + textOf(write));

    assertTrue(Files.readString(jsonFile).contains("\"@type\""),
        "the .json extension should produce JSON on disk");

    McpSchema.CallToolResult load = fromFile(Map.of("path", jsonFile.toString()));
    assertFalse(load.isError(), errorText(load));
    assertTrue(textOf(load).contains("type: template"),
        "from_file defaults to YAML; got:\n" + textOf(load));
  }

  @Test void from_file_can_return_json(@TempDir Path dir) throws IOException
  {
    Path yamlFile = dir.resolve("study.yaml");
    Files.writeString(yamlFile, createTemplate("Study"));

    McpSchema.CallToolResult load = fromFile(Map.of("path", yamlFile.toString(), "format", "json"));
    assertFalse(load.isError(), errorText(load));
    assertTrue(textOf(load).contains("\"@type\""), "format json must return JSON; got:\n" + textOf(load));
  }

  @Test void converts_file_to_file_without_echoing_content(@TempDir Path dir) throws IOException
  {
    Path jsonFile = dir.resolve("study.json");
    Files.writeString(jsonFile, textOf(toJson(createTemplate("Study"))));  // seed a JSON file

    Path yamlFile = dir.resolve("out/study.yaml");  // nested dir is created
    McpSchema.CallToolResult convert = convert(Map.of(
        "source_path", jsonFile.toString(), "dest_path", yamlFile.toString()));

    assertFalse(convert.isError(), errorText(convert));
    assertTrue(textOf(convert).contains("Converted"), textOf(convert));
    assertFalse(textOf(convert).contains("schema:name"),
        "convert must return a summary, not the content; got: " + textOf(convert));
    assertTrue(Files.readString(yamlFile).contains("type: template"),
        "dest should be YAML; got:\n" + Files.readString(yamlFile));
  }

  @Test void rejects_a_relative_path()
  {
    McpSchema.CallToolResult result = fromFile(Map.of("path", "relative/study.json"));
    assertTrue(result.isError());
    assertTrue(errorText(result).contains("absolute"), errorText(result));
  }

  @Test void rejects_compact_with_json_output(@TempDir Path dir)
  {
    // compact is a YAML-only notion; pairing it with JSON output is a mistake, not a silent no-op.
    McpSchema.CallToolResult result = toFile(Map.of(
        "artifact", createTemplate("Study"),
        "path", dir.resolve("study.json").toString(),  // .json → JSON output
        "compact", true));
    assertTrue(result.isError());
    assertTrue(errorText(result).contains("compact applies only to YAML"), errorText(result));
  }

  @Test void render_schema_artifact_renders_standalone_value_constraint_yaml_and_json()
  {
    String yaml = """
        type: value-constraint
        name: Specimen code
        datatype: xsd:string
        minLength: 4
        """;
    McpSchema.CallToolResult yamlResult = RenderSchemaArtifactTool.handler(null, ToolCalls.request(
        "render_schema_artifact", Map.of("schema_artifact", yaml)));
    assertFalse(yamlResult.isError(), errorText(yamlResult));
    assertTrue(textOf(yamlResult).contains("type: value-constraint"), textOf(yamlResult));
    assertTrue(textOf(yamlResult).contains("minLength: 4"), textOf(yamlResult));

    McpSchema.CallToolResult jsonResult = RenderSchemaArtifactTool.handler(null, ToolCalls.request(
        "render_schema_artifact", Map.of("schema_artifact", yaml, "format", "json")));
    assertFalse(jsonResult.isError(), errorText(jsonResult));
    assertTrue(textOf(jsonResult).contains("https://schema.metadatacenter.org/core/ValueConstraint"), textOf(jsonResult));

    McpSchema.CallToolResult roundTrip = RenderSchemaArtifactTool.handler(null, ToolCalls.request(
        "render_schema_artifact", Map.of("schema_artifact", textOf(jsonResult), "format", "yaml", "compact", false)));
    assertFalse(roundTrip.isError(), errorText(roundTrip));
    assertTrue(textOf(roundTrip).contains("modelVersion: 1.7.0"), textOf(roundTrip));
  }

  // helpers

  private static McpSchema.CallToolResult fromFile(Map<String, Object> args)
  {
    return ReadArtifactFileTool.handler(null, ToolCalls.request("read_artifact_file", args));
  }

  private static McpSchema.CallToolResult toFile(Map<String, Object> args)
  {
    return WriteArtifactFileTool.handler(null, ToolCalls.request("write_artifact_file", args));
  }

  private static McpSchema.CallToolResult convert(Map<String, Object> args)
  {
    return ConvertArtifactFileTool.handler(null, ToolCalls.request("convert_artifact_file", args));
  }

  private static McpSchema.CallToolResult toJson(String artifact)
  {
    return invokeTool(RenderSchemaArtifactTool::handler, "render_schema_artifact",
        Map.of("schema_artifact", artifact, "format", "json"));
  }

  private static String createTemplate(String name)
  {
    return textOf(invokeTool(CreateTemplateTool::handler, "create_template", Map.of("name", name)));
  }

  private interface Handler
  {
    McpSchema.CallToolResult handle(McpSyncServerExchange e, McpSchema.CallToolRequest r);
  }

  private static McpSchema.CallToolResult invokeTool(Handler handler, String name, Map<String, Object> args)
  {
    McpSchema.CallToolResult result = handler.handle(null, ToolCalls.request(name, args));
    assertFalse(result.isError(), "fixture '" + name + "' must succeed; got: " + errorText(result));
    return result;
  }

  private static String textOf(McpSchema.CallToolResult result)
  {
    return ((McpSchema.TextContent) result.content().get(0)).text();
  }

  private static String errorText(McpSchema.CallToolResult result)
  {
    if (result.content() == null || result.content().isEmpty()) return "(no content)";
    return ((McpSchema.TextContent) result.content().get(0)).text();
  }
}
