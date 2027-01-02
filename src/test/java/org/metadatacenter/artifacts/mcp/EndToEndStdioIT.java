package org.metadatacenter.artifacts.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.metadatacenter.model.validation.CedarValidator;
import org.metadatacenter.model.validation.ModelValidator;
import org.metadatacenter.model.validation.report.ErrorItem;
import org.metadatacenter.model.validation.report.ValidationReport;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * End-to-end integration test: spawns the shaded server jar as a real subprocess, speaks
 * real JSON-RPC over its real stdin/stdout, and validates the rendered template with
 * {@link CedarValidator} (the same validator the artifact library's own renderer tests
 * use).
 *
 * <p>Unlike the in-process unit tests in {@code CreateTemplateToolTest}, this exercise
 * exposes failures in the shading, classpath layering, stdio transport, and tool
 * registration that an in-process handler call would silently bypass. It is the
 * regression net for the Jackson 2.x / Jackson 3.x classpath skew we hit during
 * scaffold, among other shading-only failure modes.
 *
 * <p>Runs in the {@code verify} phase via maven-failsafe-plugin. Name pattern
 * {@code *IT.java} ensures surefire skips it; failsafe picks it up.
 */
final class EndToEndStdioIT
{
  private static final Duration PROCESS_TIMEOUT = Duration.ofSeconds(30);
  private static final Duration READ_TIMEOUT = Duration.ofSeconds(10);

  private final ObjectMapper jackson = new ObjectMapper();
  private final ModelValidator cedarValidator = new CedarValidator();

  @Test void server_responds_to_initialize_lists_tools_and_validates_created_template() throws Exception
  {
    Path jar = locateShadedJar();

    ProcessBuilder pb = new ProcessBuilder("java", "-jar", jar.toString())
        .redirectErrorStream(false);
    Process server = pb.start();

    // Drain stderr to a buffer so the JVM doesn't block on a full pipe and so we can
    // attach the SLF4J / startup output to a failure report if anything goes wrong.
    StringBuilder stderr = new StringBuilder();
    Thread stderrPump = new Thread(() -> {
      try (BufferedReader r = new BufferedReader(
          new InputStreamReader(server.getErrorStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = r.readLine()) != null) synchronized (stderr) { stderr.append(line).append('\n'); }
      } catch (IOException ignored) {}
    }, "stderr-pump");
    stderrPump.setDaemon(true);
    stderrPump.start();

    BufferedReader stdout = new BufferedReader(
        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));

    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      // 1. initialize ----------------------------------------------------------------
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      JsonNode initResponse = readResponse(stdout, stderr);
      assertEquals(1, initResponse.path("id").asInt(), "initialize response should match id=1");
      assertEquals("cedar-artifact-mcp",
          initResponse.path("result").path("serverInfo").path("name").asText(),
          "server should identify itself as cedar-artifact-mcp");

      // 2. initialized notification (no response expected) ---------------------------
      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      // 3. tools/list ---------------------------------------------------------------
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
      JsonNode listResponse = readResponse(stdout, stderr);
      assertEquals(2, listResponse.path("id").asInt());
      verifyAdvertisedYaml(listResponse.at("/result/tools"), stdin, stdout, stderr);
      List<String> toolNames = new ArrayList<>();
      listResponse.path("result").path("tools").forEach(t -> toolNames.add(t.path("name").asText()));
      assertTrue(toolNames.contains("ping"), "ping tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("create_template"),
          "create_template tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("create_element"),
          "create_element tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("create_field"),
          "create_field tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("render_schema_artifact"),
          "render_schema_artifact tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("add_field"),
          "add_field tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("add_element"),
          "add_element tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("replace_field"),
          "replace_field tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("replace_element"),
          "replace_element tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("reorder_children"),
          "reorder_children tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("remove_constraint"),
          "remove_constraint tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("remove_child"),
          "remove_child tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_class_constraint"),
          "set_class_constraint tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_ontology_constraint"),
          "set_ontology_constraint tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_branch_constraint"),
          "set_branch_constraint tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_literal_default_value"),
          "set_literal_default_value tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_iri_default_value"),
          "set_iri_default_value tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("create_template_instance"),
          "create_template_instance tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("render_instance_artifact"),
          "render_instance_artifact tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("validate_instance_artifact"),
          "validate_instance_artifact tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("validate_schema_artifact"),
          "validate_schema_artifact tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_literal_field_value"),
          "set_literal_field_value tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_iri_field_value"),
          "set_iri_field_value tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("unset_field_value"),
          "unset_field_value tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("create_element_instance"),
          "create_element_instance tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_element_instance"),
          "set_element_instance tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_literal_annotation"),
          "set_literal_annotation tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_iri_annotation"),
          "set_iri_annotation tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("remove_annotation"),
          "remove_annotation tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_attribute_value"),
          "set_attribute_value tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("unset_attribute_value"),
          "unset_attribute_value tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_field_metadata"),
          "set_field_metadata tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("set_template_header_footer"),
          "set_template_header_footer tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("add_term_exclusion"),
          "add_term_exclusion tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("remove_term_exclusion"),
          "remove_term_exclusion tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("create_value_constraint"),
          "create_value_constraint tool should be listed; got " + toolNames);
      assertTrue(toolNames.contains("bind_field_value_constraint"),
          "bind_field_value_constraint tool should be listed; got " + toolNames);

      // 4. tools/call create_template -----------------------------------------------
      // The exchange form is expanded, so the supplied version survives into the returned YAML.
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"create_template\",\"arguments\":"
          + "{\"name\":\"Patient demographics\","
          + "\"description\":\"End-to-end test template\","
          + "\"version\":\"0.1.0\"}}}");
      JsonNode callResponse = readResponse(stdout, stderr);
      assertEquals(3, callResponse.path("id").asInt());

      JsonNode result = callResponse.path("result");
      assertFalse(result.path("isError").asBoolean(true),
          "tool should not report error; full response: " + callResponse);

      // The first content block is the rendered template as expanded YAML (the exchange form).
      JsonNode content = result.path("content");
      assertTrue(content.isArray() && content.size() >= 1,
          "result.content must be a non-empty array");
      String renderedText = content.get(0).path("text").asText();
      assertNotNull(renderedText, "rendered template text must be present");
      assertFalse(renderedText.isBlank(), "rendered template text must not be blank");

      Object yamlObj = new org.yaml.snakeyaml.Yaml().load(renderedText);
      assertTrue(yamlObj instanceof java.util.Map, "rendered template must be a YAML mapping; got: " + renderedText);
      java.util.LinkedHashMap<String, Object> yamlMap = new java.util.LinkedHashMap<>();
      ((java.util.Map<?, ?>) yamlObj).forEach((k, v) -> yamlMap.put(String.valueOf(k), v));

      assertEquals("Patient demographics", yamlMap.get("name"));
      assertEquals("0.1.0", yamlMap.get("version"));

      // Re-validate end-to-end: read the YAML the wire returned back to the model and validate
      // its JSON rendering with CedarValidator.
      var model = new org.metadatacenter.artifacts.model.reader.YamlArtifactReader(
          !yamlMap.containsKey("modelVersion")).readTemplateSchemaArtifact(yamlMap);
      com.fasterxml.jackson.databind.node.ObjectNode parsed =
          new org.metadatacenter.artifacts.model.renderer.JsonArtifactRenderer()
              .renderTemplateSchemaArtifact(model);

      ValidationReport report = cedarValidator.validateTemplate(parsed);
      if (!"true".equals(report.getValidationStatus())) {
        StringBuilder msg = new StringBuilder(
            "CedarValidator rejected the template returned over stdio:\n");
        for (ErrorItem err : report.getErrors()) msg.append("  - ").append(err).append('\n');
        fail(msg.toString());
      }
    } finally {
      shutdown(server, stderr);
    }
  }

  @Test void server_compiles_yaml_template_to_validated_json_schema_over_stdio() throws Exception
  {
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString())
        .redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(
        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));

    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);

      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      // Realistic LLM-authored YAML: a template with a text-field child. Embedded
      // newlines are JSON-escaped because we're shipping this inside a JSON-RPC frame.
      String yamlBody = String.join("\\n",
          "type: template",
          "name: Patient demographics",
          "description: End-to-end YAML compilation test",
          "version: 0.1.0",
          "status: draft",
          "modelVersion: 1.6.0",
          "children:",
          "  - key: patient_name",
          "    type: text-field",
          "    name: Patient name",
          "    description: Free-text patient name",
          "    configuration:",
          "      propertyIri: https://example.org/patient_name");

      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"render_schema_artifact\",\"arguments\":{\"format\":\"json\",\"schema_artifact\":\""
          + yamlBody + "\"}}}");
      JsonNode response = readResponse(stdout, stderr);
      assertEquals(2, response.path("id").asInt());

      JsonNode result = response.path("result");
      assertFalse(result.path("isError").asBoolean(true),
          "tool should not report error; full response: " + response);

      String renderedText = result.path("content").get(0).path("text").asText();
      JsonNode parsed = jackson.readTree(renderedText);

      assertEquals("Patient demographics", parsed.path("schema:name").asText());
      assertEquals("0.1.0", parsed.path("pav:version").asText());
      assertTrue(parsed.path("properties").path("patient_name").isObject(),
          "patient_name child field must appear under properties; got: "
              + parsed.path("properties"));

      ValidationReport report = cedarValidator.validateTemplate(parsed);
      if (!"true".equals(report.getValidationStatus())) {
        StringBuilder msg = new StringBuilder(
            "CedarValidator rejected the YAML-compiled template returned over stdio:\n");
        for (ErrorItem err : report.getErrors()) msg.append("  - ").append(err).append('\n');
        fail(msg.toString());
      }
    } finally {
      shutdown(server, stderr);
    }
  }

  @Test void server_handles_sequential_tool_calls_on_one_session() throws Exception
  {
    // Three tool calls on the same server process: ping, then create_template, then
    // render_schema_artifact. Catches the kind of bug where the first call works but a
    // subsequent call breaks because some state leaked between requests (the kind of
    // thing a fresh-server-per-call IT misses).
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString())
        .redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(
        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));

    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);
      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      // Call 1: ping
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":10,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"ping\",\"arguments\":{\"message\":\"first\"}}}");
      JsonNode r1 = readResponse(stdout, stderr);
      assertEquals(10, r1.path("id").asInt());
      assertTrue(r1.path("result").path("content").get(0).path("text").asText()
              .startsWith("pong: first ("),
          "ping reply should echo the message and append the server name and version");

      // Call 2: create_template
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":11,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"create_template\",\"arguments\":{\"name\":\"Second call\"}}}");
      JsonNode r2 = readResponse(stdout, stderr);
      assertEquals(11, r2.path("id").asInt());
      assertFalse(r2.path("result").path("isError").asBoolean(true),
          "create_template on second call should succeed; got: " + r2);

      // Call 3: render_schema_artifact (the heavy one — exercises the full transcode
      // pipeline after two prior calls)
      String yamlBody = String.join("\\n",
          "type: template",
          "name: Third call",
          "description: Final call in sequence",
          "version: 0.1.0",
          "status: draft",
          "modelVersion: 1.6.0");
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":12,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"render_schema_artifact\",\"arguments\":{\"format\":\"json\",\"schema_artifact\":\""
          + yamlBody + "\"}}}");
      JsonNode r3 = readResponse(stdout, stderr);
      assertEquals(12, r3.path("id").asInt());
      assertFalse(r3.path("result").path("isError").asBoolean(true),
          "render_schema_artifact on third call should succeed; got: " + r3);

      JsonNode parsed = jackson.readTree(
          r3.path("result").path("content").get(0).path("text").asText());
      assertEquals("Third call", parsed.path("schema:name").asText());

      // One more ping after the heavy call to confirm the server is still healthy.
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":13,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"ping\",\"arguments\":{\"message\":\"still alive\"}}}");
      JsonNode r4 = readResponse(stdout, stderr);
      assertEquals(13, r4.path("id").asInt());
      assertTrue(r4.path("result").path("content").get(0).path("text").asText()
              .startsWith("pong: still alive ("),
          "ping reply should echo the message and append the server name and version");
    } finally {
      shutdown(server, stderr);
    }
  }

  @Test void server_compiles_controlled_term_yaml_end_to_end() throws Exception
  {
    // The central CEDAR integration story over real stdio: a controlled-term field
    // bound to a class in an ontology. The tuple (vocabulary.acronym, termIri,
    // termLabel) matches what bioportal-term-mcp emits — this is the end-to-end shape
    // the downstream LLM pipeline will exercise.
    //
    // This case is also the MCP's "real-world canonical CEDAR YAML through stdio"
    // regression. The exhaustive 44-template HuBMAP battery lives in
    // cedar-artifact-library (HubmapTemplatesRoundTripTest) where it covers the
    // library's reader/renderer/validator directly without the MCP layer; the
    // case here proves the same shape of input routes cleanly through the
    // shaded MCP jar over real JSON-RPC.
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString())
        .redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(
        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));

    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);
      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      String yaml = String.join("\\n",
          "type: template",
          "name: Diagnosis template",
          "description: Template with a controlled-term diagnosis field",
          "version: 0.1.0",
          "status: draft",
          "modelVersion: 1.6.0",
          "children:",
          "  - key: diagnosis",
          "    configuration:",
          "      propertyIri: https://example.org/diagnosis",
          "    type: controlled-term-field",
          "    name: Primary diagnosis",
          "    description: Diagnosis from the Human Disease Ontology",
          "    datatype: iri",
          "    values:",
          "      - type: term",
          "        vocabulary: {acronym: DOID, system: bioportal}",
          "        termIri: http://purl.obolibrary.org/obo/DOID_4",
          "        termLabel: disease");

      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"render_schema_artifact\",\"arguments\":{\"format\":\"json\",\"schema_artifact\":\""
          + yaml + "\"}}}");
      JsonNode response = readResponse(stdout, stderr);
      assertEquals(2, response.path("id").asInt());

      JsonNode result = response.path("result");
      assertFalse(result.path("isError").asBoolean(true),
          "controlled-term YAML must compile cleanly over stdio; got: " + response);

      JsonNode parsed = jackson.readTree(result.path("content").get(0).path("text").asText());
      assertTrue(parsed.path("properties").path("diagnosis").isObject(),
          "diagnosis field must appear under properties; got keys: "
              + parsed.path("properties"));

      // Validate end-to-end: the JSON coming back over the wire must satisfy
      // CedarValidator.
      ValidationReport report = cedarValidator.validateTemplate(parsed);
      if (!"true".equals(report.getValidationStatus())) {
        StringBuilder msg = new StringBuilder(
            "CedarValidator rejected the controlled-term template returned over stdio:\n");
        for (ErrorItem err : report.getErrors()) msg.append("  - ").append(err).append('\n');
        fail(msg.toString());
      }
    } finally {
      shutdown(server, stderr);
    }
  }

  @Test void server_exercises_new_transcoders_over_stdio() throws Exception
  {
    // One IT covering render_schema_artifact (JSON and YAML) in a
    // single session — proves each routes cleanly through the shaded jar and the
    // tool-registration plumbing. Exhaustive per-tool cases live in the surefire
    // unit tests; this IT exists to catch shading/registration regressions.
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString())
        .redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(
        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));

    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);
      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      // 1) render_schema_artifact --------------------------------------------------------
      String elementYaml = String.join("\\n",
          "type: element",
          "name: Address",
          "description: Postal address element",
          "modelVersion: 1.6.0",
          "children:",
          "  - key: street",
          "    type: text-field",
          "    name: Street",
          "    configuration:",
          "      propertyIri: https://example.org/street");
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"render_schema_artifact\",\"arguments\":{\"format\":\"json\",\"schema_artifact\":\""
          + elementYaml + "\"}}}");
      JsonNode elementResponse = readResponse(stdout, stderr);
      assertEquals(2, elementResponse.path("id").asInt());
      assertFalse(elementResponse.path("result").path("isError").asBoolean(true),
          "render_schema_artifact must compile cleanly over stdio; got: " + elementResponse);
      JsonNode element = jackson.readTree(
          elementResponse.path("result").path("content").get(0).path("text").asText());
      ValidationReport elemReport = cedarValidator.validateTemplateElement(element);
      assertEquals("true", elemReport.getValidationStatus(),
          "element JSON returned over stdio must pass validateTemplateElement");

      // 2) render_schema_artifact ----------------------------------------------------------
      String fieldYaml = String.join("\\n",
          "type: text-field",
          "name: Patient name",
          "description: Free-text patient name",
          "modelVersion: 1.6.0");
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"render_schema_artifact\",\"arguments\":{\"format\":\"json\",\"schema_artifact\":\""
          + fieldYaml + "\"}}}");
      JsonNode fieldResponse = readResponse(stdout, stderr);
      assertEquals(3, fieldResponse.path("id").asInt());
      assertFalse(fieldResponse.path("result").path("isError").asBoolean(true),
          "render_schema_artifact must compile cleanly over stdio; got: " + fieldResponse);
      JsonNode field = jackson.readTree(
          fieldResponse.path("result").path("content").get(0).path("text").asText());
      ValidationReport fieldReport = cedarValidator.validateTemplateField(field);
      assertEquals("true", fieldReport.getValidationStatus(),
          "field JSON returned over stdio must pass validateTemplateField");

      // 3) render_schema_artifact (YAML) ---------------------------------------------------
      // First compile a template to JSON, then ask the server to render it back to
      // YAML. Compact form (default) is what an LLM would see; assert it contains
      // the type/name shape and elides status (which would appear in standard form).
      String templateYaml = String.join("\\n",
          "type: template",
          "name: Round-trip template",
          "description: Used for end-to-end to_yaml exercise",
          "version: 0.1.0",
          "status: draft",
          "modelVersion: 1.6.0");
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"render_schema_artifact\",\"arguments\":{\"format\":\"json\",\"schema_artifact\":\""
          + templateYaml + "\"}}}");
      JsonNode fromYamlResponse = readResponse(stdout, stderr);
      assertFalse(fromYamlResponse.path("result").path("isError").asBoolean(true),
          "render_schema_artifact setup call must succeed; got: " + fromYamlResponse);
      String templateJsonText =
          fromYamlResponse.path("result").path("content").get(0).path("text").asText();

      // Re-encode the JSON as a JSON string literal so it survives the JSON-RPC frame.
      String escapedJson = jackson.writeValueAsString(templateJsonText);
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":5,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"render_schema_artifact\",\"arguments\":{\"schema_artifact\":"
          + escapedJson + ",\"compact\":true}}}");
      JsonNode toYamlResponse = readResponse(stdout, stderr);
      assertEquals(5, toYamlResponse.path("id").asInt());
      assertFalse(toYamlResponse.path("result").path("isError").asBoolean(true),
          "render_schema_artifact must render cleanly over stdio; got: " + toYamlResponse);
      String yamlOut =
          toYamlResponse.path("result").path("content").get(0).path("text").asText();
      assertTrue(yamlOut.contains("type: template"),
          "compact YAML must contain 'type: template'; got:\n" + yamlOut);
      assertTrue(yamlOut.contains("Round-trip template"),
          "compact YAML must carry the template name; got:\n" + yamlOut);
      assertFalse(yamlOut.contains("status:"),
          "compact YAML must omit the status field; got:\n" + yamlOut);
    } finally {
      shutdown(server, stderr);
    }
  }

  @Test void server_returns_error_result_for_blank_name() throws Exception
  {
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString())
        .redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(
        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));

    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);

      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"create_template\",\"arguments\":{\"name\":\"   \"}}}");
      JsonNode response = readResponse(stdout, stderr);

      assertEquals(2, response.path("id").asInt());
      // Bad inputs surface as isError=true content (per DESIGN.md Principle 5),
      // not as JSON-RPC protocol errors.
      assertTrue(response.has("result"),
          "bad input should still produce a result envelope; got " + response);
      assertTrue(response.path("result").path("isError").asBoolean(),
          "blank name should produce isError=true; got " + response);
    } finally {
      shutdown(server, stderr);
    }
  }

  /**
   * The SDK checks every call's arguments against the tool's input schema before the handler
   * runs, using the SDK's default validator. An argument the tool does not declare is refused.
   */
  @Test void server_refuses_an_argument_the_tool_does_not_declare() throws Exception
  {
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString())
        .redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(
        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));

    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);

      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/call\",\"params\":"
          + "{\"name\":\"create_template\",\"arguments\":{\"name\":\"Study\",\"colour\":\"red\"}}}");
      JsonNode response = readResponse(stdout, stderr);

      assertEquals(2, response.path("id").asInt());
      assertTrue(response.path("result").path("isError").asBoolean(),
          "an undeclared argument should produce isError=true; got " + response);
      assertTrue(response.path("result").path("content").toString().contains("colour"),
          "the refusal should name the undeclared argument; got " + response);
    } finally {
      shutdown(server, stderr);
    }
  }

  @Test void server_inflates_sparse_instance_to_placeholder_json_over_stdio() throws Exception
  {
    // End-to-end over real stdio: a sparse instance plus its template, run through
    // render_instance_artifact, must come back as the full CEDAR JSON form with empty placeholders
    // ({"@value": null}) for the unset fields. Exercises the inflation path through the shaded jar.
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString())
        .redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(
        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));

    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);
      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      // 1) compile a two-field template to JSON
      String templateYaml = String.join("\n",
          "type: template", "name: PatientStudy", "version: 0.1.0", "status: draft",
          "modelVersion: 1.6.0", "children:",
          "  - key: patient_name", "    type: text-field", "    name: Patient name",
          "    configuration:", "      propertyIri: https://example.org/patient_name",
          "  - key: age", "    type: numeric-field", "    name: Age", "    datatype: xsd:int",
          "    configuration:", "      propertyIri: https://example.org/age");
      ObjectNode templateArgs = jackson.createObjectNode();
      templateArgs.put("schema_artifact", templateYaml);
      templateArgs.put("format", "json");
      send(stdin, frame(2, "render_schema_artifact", templateArgs));
      JsonNode r2 = readResponse(stdout, stderr);
      assertFalse(r2.path("result").path("isError").asBoolean(true), "render_schema_artifact failed: " + r2);
      String templateJson = r2.path("result").path("content").get(0).path("text").asText();

      // 2) inflate a wholly-empty (sparse) instance against that template
      String sparseInstance =
          "type: instance\nname: P1\nisBasedOn: https://repo.metadatacenter.org/templates/x\n";
      ObjectNode instanceArgs = jackson.createObjectNode();
      instanceArgs.put("instance_artifact", sparseInstance);
      instanceArgs.put("template_artifact", templateJson);
      instanceArgs.put("format", "json");
      send(stdin, frame(3, "render_instance_artifact", instanceArgs));
      JsonNode r3 = readResponse(stdout, stderr);
      assertFalse(r3.path("result").path("isError").asBoolean(true), "render_instance_artifact failed: " + r3);

      JsonNode instance = jackson.readTree(r3.path("result").path("content").get(0).path("text").asText());
      assertTrue(instance.path("patient_name").has("@value") && instance.path("patient_name").path("@value").isNull(),
          "unset text field must be an empty placeholder {\"@value\": null}; got: " + instance.path("patient_name"));
      assertTrue(instance.path("age").has("@value") && instance.path("age").path("@value").isNull(),
          "unset numeric field must be an empty placeholder; got: " + instance.path("age"));
      assertEquals("xsd:int", instance.path("age").path("@type").asText(),
          "numeric placeholder carries its declared @type");
    } finally {
      shutdown(server, stderr);
    }
  }

  /**
   * Hostile traffic over real stdio: a line that is not JSON, a blank line, a call nested past the
   * transport's parser limit, a device for a file, the root directory for a path, and an artifact
   * nested a hundred thousand deep. The SDK's transport used to end the session on the first three,
   * leaving a process that answered nothing more, and the root directory came back as a protocol
   * error quoting a NullPointerException. Each must now be answered, and the server must still
   * answer ping afterwards.
   */
  @Test void server_answers_hostile_traffic_and_still_answers_ping() throws Exception
  {
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString()).redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));
    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);
      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      send(stdin, "this is not json");
      JsonNode notJson = readResponse(stdout, stderr);
      assertTrue(notJson.path("id").isNull(), notJson.toString());
      assertEquals(-32700, notJson.path("error").path("code").asInt(), notJson.toString());

      send(stdin, "");
      ObjectNode deep = jackson.createObjectNode();
      ObjectNode level = deep;
      for (int i = 0; i < 600; i++)
        level = level.putObject("a");
      ObjectNode deepArguments = jackson.createObjectNode();
      deepArguments.set("message", deep);
      send(stdin, frame(3, "ping", deepArguments));
      JsonNode tooDeep = readResponse(stdout, stderr);
      assertEquals(3, tooDeep.path("id").asInt(), tooDeep.toString());
      assertEquals(-32700, tooDeep.path("error").path("code").asInt(), tooDeep.toString());

      if (Files.exists(Path.of("/dev/zero"))) {
        ObjectNode device = jackson.createObjectNode();
        device.put("path", "/dev/zero");
        send(stdin, frame(4, "read_artifact_file", device));
        JsonNode refused = readResponse(stdout, stderr);
        assertTrue(refused.path("result").path("isError").asBoolean(), refused.toString());
        assertTrue(refused.path("result").path("content").toString().contains("not a regular file"), refused.toString());
      }

      ObjectNode root = jackson.createObjectNode();
      root.put("artifact", "type: template\nname: Study\n");
      root.put("path", "/");
      send(stdin, frame(5, "write_artifact_file", root));
      JsonNode rootRefused = readResponse(stdout, stderr);
      assertTrue(rootRefused.path("result").path("isError").asBoolean(), rootRefused.toString());
      assertFalse(rootRefused.toString().contains("Exception"), rootRefused.toString());

      ObjectNode nested = jackson.createObjectNode();
      nested.put("artifact", "{\"a\":".repeat(100_000) + "1" + "}".repeat(100_000));
      send(stdin, frame(6, "validate_schema_artifact", nested));
      JsonNode nestedRefused = readResponse(stdout, stderr);
      assertTrue(nestedRefused.path("result").path("isError").asBoolean(), nestedRefused.toString());
      assertFalse(nestedRefused.toString().contains("StreamReadConstraints"), nestedRefused.toString());

      ObjectNode ping = jackson.createObjectNode();
      ping.put("message", "still here");
      send(stdin, frame(7, "ping", ping));
      JsonNode pong = readResponse(stdout, stderr);
      assertEquals(7, pong.path("id").asInt(), pong.toString());
      assertTrue(pong.path("result").path("content").get(0).path("text").asText().startsWith("pong: still here"),
          pong.toString());
    } finally {
      shutdown(server, stderr);
    }
  }

  // ---------------------------------------------------------------------------
  // helpers
  // ---------------------------------------------------------------------------

  /** Build a tools/call JSON-RPC frame, letting Jackson handle escaping of nested artifact text. */
  private String frame(int id, String toolName, ObjectNode arguments) throws Exception
  {
    ObjectNode params = jackson.createObjectNode();
    params.put("name", toolName);
    params.set("arguments", arguments);
    ObjectNode request = jackson.createObjectNode();
    request.put("jsonrpc", "2.0");
    request.put("id", id);
    request.put("method", "tools/call");
    request.set("params", params);
    return jackson.writeValueAsString(request);
  }

  /** The bioportal-term-mcp tools this server's descriptions send a model to. */
  private static final java.util.Set<String> SIBLING_TOOLS = java.util.Set.of("get_class");

  /** A word shaped like a tool name, such as create_field or set_class_constraint. */
  private static final java.util.regex.Pattern TOOL_NAME = java.util.regex.Pattern.compile(
      "\\b(?:get|find|create|set|unset|add|remove|replace|reorder|validate|render|read|write|convert|show|fill"
          + "|collect|list|update|delete)_[a-z_]+\\b");

  /**
   * A tool's description and its parameters' descriptions are the only documentation the calling
   * model reads. Every listed tool must have one, every parameter must be described, every required
   * parameter must be declared, and every tool a description names must exist, here or in the
   * BioPortal server the constraint tools point to.
   */
  @Test void every_listed_tool_is_described_and_names_only_tools_that_exist() throws Exception
  {
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString()).redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));
    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);
      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}");
      JsonNode tools = readResponse(stdout, stderr).path("result").path("tools");

      java.util.Set<String> names = new java.util.TreeSet<>();
      tools.forEach(tool -> names.add(tool.path("name").asText()));
      assertEquals(41, names.size(), names.toString());

      List<String> problems = new ArrayList<>();
      for (JsonNode tool : tools) {
        String name = tool.path("name").asText();
        if (tool.path("description").asText().isBlank())
          problems.add(name + " has no description");
        JsonNode properties = tool.path("inputSchema").path("properties");
        properties.fieldNames().forEachRemaining(parameter -> {
          if (properties.path(parameter).path("description").asText().isBlank())
            problems.add(name + "." + parameter + " has no description");
        });
        tool.path("inputSchema").path("required").forEach(required -> {
          if (!properties.has(required.asText()))
            problems.add(name + " requires " + required.asText() + ", which it does not declare");
        });
        java.util.regex.Matcher named = TOOL_NAME.matcher(tool.toString());
        while (named.find())
          if (!names.contains(named.group()) && !SIBLING_TOOLS.contains(named.group()))
            problems.add(name + " names " + named.group() + ", which is no tool");
      }
      assertEquals(List.of(), problems);
    } finally {
      shutdown(server, stderr);
    }
  }


  @Test void server_authors_property_iris_metadata_and_value_constraints_over_stdio() throws Exception
  {
    Path jar = locateShadedJar();
    Process server = new ProcessBuilder("java", "-jar", jar.toString())
        .redirectErrorStream(false).start();
    StringBuilder stderr = drainStderr(server);
    BufferedReader stdout = new BufferedReader(
        new InputStreamReader(server.getInputStream(), StandardCharsets.UTF_8));

    try (Writer stdin = new OutputStreamWriter(server.getOutputStream(), StandardCharsets.UTF_8)) {
      send(stdin, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
          + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},"
          + "\"clientInfo\":{\"name\":\"e2e\",\"version\":\"0\"}}}");
      readResponse(stdout, stderr);
      send(stdin, "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}");

      // 1. Create template with header & footer
      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 2, "method", "tools/call",
          "params", java.util.Map.of("name", "create_template", "arguments", java.util.Map.of(
              "name", "Clinical Study",
              "description", "Stdio authoring workflow",
              "header", "Welcome header",
              "footer", "Closing footer")))));
      JsonNode rTpl = readResponse(stdout, stderr);
      assertFalse(rTpl.path("result").path("isError").asBoolean(true), rTpl.toString());
      String tpl = rTpl.path("result").path("content").get(0).path("text").asText();
      assertTrue(tpl.contains("header: \"Welcome header\""), tpl);
      assertTrue(tpl.contains("footer: \"Closing footer\""), tpl);

      // 2. Create field with prefLabel, altLabels, language
      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 3, "method", "tools/call",
          "params", java.util.Map.of("name", "create_field", "arguments", java.util.Map.of(
              "type", "text-field",
              "name", "Study Title",
              "description", "Title of study",
              "preferred_label", "What is the study title?",
              "alternate_labels", List.of("Title", "Protocol Title"),
              "language", "en")))));
      JsonNode rField1 = readResponse(stdout, stderr);
      assertFalse(rField1.path("result").path("isError").asBoolean(true), rField1.toString());
      String field1 = rField1.path("result").path("content").get(0).path("text").asText();

      // 3. Add field1 with explicit vocabulary property_iri
      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 4, "method", "tools/call",
          "params", java.util.Map.of("name", "add_field", "arguments", java.util.Map.of(
              "parent", tpl, "child", field1, "key", "study_title",
              "property_iri", "http://purl.org/dc/terms/title")))));
      JsonNode rAdd1 = readResponse(stdout, stderr);
      assertFalse(rAdd1.path("result").path("isError").asBoolean(true), rAdd1.toString());
      tpl = rAdd1.path("result").path("content").get(0).path("text").asText();

      // 4. Add a second ordinary field without property_iri -> auto-minted UUID IRI
      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 5, "method", "tools/call",
          "params", java.util.Map.of("name", "create_field", "arguments", java.util.Map.of(
              "type", "text-field", "name", "Notes", "description", "Study notes")))));
      String field2 = readResponse(stdout, stderr).path("result").path("content").get(0).path("text").asText();

      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 6, "method", "tools/call",
          "params", java.util.Map.of("name", "add_field", "arguments", java.util.Map.of(
              "parent", tpl, "child", field2, "key", "notes")))));
      JsonNode rAdd2 = readResponse(stdout, stderr);
      assertFalse(rAdd2.path("result").path("isError").asBoolean(true), rAdd2.toString());
      tpl = rAdd2.path("result").path("content").get(0).path("text").asText();
      assertTrue(tpl.contains("https://schema.metadatacenter.org/properties/"), tpl);

      // 5. Create template instance, set values, render JSON & validate
      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 7, "method", "tools/call",
          "params", java.util.Map.of("name", "create_template_instance", "arguments", java.util.Map.of(
              "template", tpl,
              "isBasedOn", "https://repo.metadatacenter.org/templates/11111111-1111-1111-1111-111111111111",
              "name", "Study 1")))));
      String inst = readResponse(stdout, stderr).path("result").path("content").get(0).path("text").asText();

      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 8, "method", "tools/call",
          "params", java.util.Map.of("name", "set_literal_field_value", "arguments", java.util.Map.of(
              "instance", inst, "template", tpl, "field_path", "study_title", "value", "Phase III Trial")))));
      inst = readResponse(stdout, stderr).path("result").path("content").get(0).path("text").asText();

      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 9, "method", "tools/call",
          "params", java.util.Map.of("name", "render_instance_artifact", "arguments", java.util.Map.of(
              "instance_artifact", inst, "template_artifact", tpl, "format", "json")))));
      JsonNode rJson = readResponse(stdout, stderr);
      assertFalse(rJson.path("result").path("isError").asBoolean(true), rJson.toString());
      JsonNode instJson = jackson.readTree(rJson.path("result").path("content").get(0).path("text").asText());
      assertEquals("http://purl.org/dc/terms/title", instJson.path("@context").path("study_title").asText());
      assertTrue(instJson.path("@context").path("notes").asText()
          .startsWith("https://schema.metadatacenter.org/properties/"));

      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 10, "method", "tools/call",
          "params", java.util.Map.of("name", "validate_instance_artifact", "arguments", java.util.Map.of(
              "instance_artifact", inst, "schema_artifact", tpl)))));
      JsonNode rVal = readResponse(stdout, stderr);
      assertFalse(rVal.path("result").path("isError").asBoolean(true), rVal.toString());

      // 6. Create standalone value constraint and bind it to a field
      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 11, "method", "tools/call",
          "params", java.util.Map.of("name", "create_value_constraint", "arguments", java.util.Map.of(
              "name", "Short code",
              "description", "Alphanumeric code",
              "datatype", "xsd:string",
              "min_length", 2,
              "max_length", 12,
              "status", "published",
              "version", "1.0.0",
              "id", "https://repo.metadatacenter.org/value-constraints/22222222-2222-2222-2222-222222222222")))));
      JsonNode rVc = readResponse(stdout, stderr);
      assertFalse(rVc.path("result").path("isError").asBoolean(true), rVc.toString());
      String vc = rVc.path("result").path("content").get(0).path("text").asText();

      send(stdin, jackson.writeValueAsString(java.util.Map.of(
          "jsonrpc", "2.0", "id", 12, "method", "tools/call",
          "params", java.util.Map.of("name", "bind_field_value_constraint", "arguments", java.util.Map.of(
              "field", field2,
              "constraint_id", "https://repo.metadatacenter.org/value-constraints/22222222-2222-2222-2222-222222222222",
              "constraint_version", "1.0.0",
              "constraint", vc)))));
      JsonNode rBind = readResponse(stdout, stderr);
      assertFalse(rBind.path("result").path("isError").asBoolean(true), rBind.toString());
    } finally {
      shutdown(server, stderr);
    }
  }

  /** Submit the examples clients actually receive, including the examples' original spelling. */
  private void verifyAdvertisedYaml(JsonNode tools, Writer stdin, BufferedReader stdout,
                                    StringBuilder stderr) throws Exception
  {
    int examples = 0;
    for (JsonNode tool : tools) {
      String name = tool.path("name").asText();
      String schema = tool.path("description").asText() + tool.path("inputSchema");
      for (String retired : List.of("decimalSecond", "inputTimeZone", "input_time_zone", "termType",
          "type: class", "valueSet", "value-set", "value_type", "sourceUri",
          "actions", "attributeGroups", "sourceVersion", "valueRecommendation", "sourceServiceUri"))
        assertFalse(schema.contains(retired), name + " advertises " + retired);

      if (!name.equals("render_schema_artifact") && !name.equals("render_instance_artifact")) continue;
      String argument = name.substring("render_".length());
      String description = tool.at("/inputSchema/properties/" + argument + "/description").asText();
      if (argument.equals("schema_artifact"))
        for (String key : List.of("type: term", "source: caDSR", "vocabulary.version",
            "exclusions", "fractional-second", "timezoneEnabled"))
          assertTrue(description.contains(key), "Missing YAML guidance for " + key);
      for (String block : description.split("\n\n")) {
        if (!block.startsWith("Example — ")) continue;
        String yaml = block.substring(block.indexOf('\n') + 1).stripIndent();
        int requestId = 1000 + examples++;
        send(stdin, jackson.writeValueAsString(Map.of(
            "jsonrpc", "2.0", "id", requestId, "method", "tools/call",
            "params", Map.of("name", name, "arguments", Map.of(argument, yaml, "format", "json")))));
        JsonNode reply = readResponse(stdout, stderr);
        assertEquals(requestId, reply.path("id").asInt());
        assertFalse(reply.at("/result/isError").asBoolean(true), () -> yaml + "\n" + reply);
        assertTrue(jackson.readTree(reply.at("/result/content/0/text").asText()).isObject(), yaml);
      }
    }
    assertTrue(examples >= 4, "Expected schema and instance examples in tools/list");
  }

  private static Path locateShadedJar() throws IOException
  {
    Path targetDir = Paths.get("target").toAbsolutePath();
    if (!Files.isDirectory(targetDir))
      fail("target/ directory missing — run `mvn package` before `mvn verify`");
    try (DirectoryStream<Path> ds = Files.newDirectoryStream(targetDir, "*-all.jar")) {
      for (Path p : ds) return p;
    }
    fail("no shaded -all.jar found in " + targetDir + "; failsafe should run after the shade plugin");
    throw new AssertionError("unreachable");
  }

  private static void send(Writer stdin, String json) throws IOException
  {
    stdin.write(json);
    stdin.write('\n');
    stdin.flush();
  }

  /**
   * Reads one JSON-RPC response from the server's stdout, with a bounded timeout so a
   * silently-hung server fails fast rather than blocking the test forever. On
   * timeout or parse failure the captured stderr is attached to the assertion message
   * — that's where the JVM prints startup exceptions and SLF4J messages.
   */
  private JsonNode readResponse(BufferedReader stdout, StringBuilder stderr) throws Exception
  {
    CompletableFuture<String> lineFuture = CompletableFuture.supplyAsync(() -> {
      try {
        return stdout.readLine();
      } catch (IOException e) {
        throw new RuntimeException(e);
      }
    });
    String line;
    try {
      line = lineFuture.get(READ_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
    } catch (TimeoutException te) {
      fail("timed out waiting for server response. Captured stderr:\n" + stderrSnapshot(stderr));
      throw new AssertionError("unreachable");
    } catch (ExecutionException ee) {
      fail("stdout read failed: " + ee.getCause()
          + ". Captured stderr:\n" + stderrSnapshot(stderr));
      throw new AssertionError("unreachable");
    }
    if (line == null)
      fail("server closed stdout before sending a response. Captured stderr:\n"
          + stderrSnapshot(stderr));
    try {
      return jackson.readTree(line);
    } catch (IOException ioe) {
      fail("server emitted non-JSON line on stdout: '" + line + "'. "
          + "Captured stderr:\n" + stderrSnapshot(stderr));
      throw new AssertionError("unreachable");
    }
  }

  private static String stderrSnapshot(StringBuilder stderr)
  {
    synchronized (stderr) { return stderr.toString(); }
  }

  private static StringBuilder drainStderr(Process server)
  {
    StringBuilder stderr = new StringBuilder();
    Thread t = new Thread(() -> {
      try (BufferedReader r = new BufferedReader(
          new InputStreamReader(server.getErrorStream(), StandardCharsets.UTF_8))) {
        String line;
        while ((line = r.readLine()) != null)
          synchronized (stderr) { stderr.append(line).append('\n'); }
      } catch (IOException ignored) {}
    }, "stderr-pump");
    t.setDaemon(true);
    t.start();
    return stderr;
  }

  private static void shutdown(Process server, StringBuilder stderr) throws InterruptedException
  {
    // The stdio server's main thread sits on Thread.currentThread().join(), so closing
    // stdin alone may not let the JVM exit. Try a graceful destroy first, then force.
    server.destroy();
    if (!server.waitFor(PROCESS_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)) {
      server.destroyForcibly();
      server.waitFor(5, TimeUnit.SECONDS);
    }
  }
}
