package org.metadatacenter.artifacts.mcp;

import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator;
import io.modelcontextprotocol.json.schema.JsonSchemaValidator.ValidationResponse;
import org.junit.jupiter.api.Test;
import org.metadatacenter.artifacts.mcp.tools.ToolSchemas;
import org.metadatacenter.artifacts.model.core.TemplateSchemaArtifact;
import org.metadatacenter.artifacts.model.renderer.JsonArtifactRenderer;
import org.metadatacenter.model.validation.CedarValidator;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The server leaves JSON Schema validation to the SDK's default validator, which the SDK loads through
 * {@code ServiceLoader} and builds on json-schema-validator 3.x. CedarValidator is built on the same
 * release, and one classpath holds only one version of a library, so both must load and work in one JVM.
 * The default checks tool schemas against the JSON Schema 2020-12 meta-schema and call arguments against
 * a tool's schema.
 */
final class SchemaValidatorTest
{
  private static final JsonSchemaValidator VALIDATOR = McpJsonDefaults.getSchemaValidator();
  private static final Map<String, Object> NAME_ONLY = ToolSchemas.object(
      Map.of("name", Map.of("type", "string")), List.of("name"));

  @Test void the_sdk_default_and_cedar_validator_share_one_classpath() throws Exception
  {
    assertTrue(VALIDATOR.validateSchema(NAME_ONLY).valid());
    var template = new JsonArtifactRenderer().renderTemplateSchemaArtifact(
        TemplateSchemaArtifact.builder().withName("Study").build());
    assertEquals("true", new CedarValidator().validateTemplate(template).getValidationStatus());
  }

  @Test void a_malformed_schema_is_refused()
  {
    ValidationResponse response = VALIDATOR.validateSchema(Map.of("type", "objekt", "required", "name"));

    assertFalse(response.valid());
  }

  @Test void a_schema_in_another_dialect_is_not_checked_against_2020_12()
  {
    Map<String, Object> draft7 = Map.of(
        "$schema", "http://json-schema.org/draft-07/schema#", "type", "objekt");

    assertTrue(VALIDATOR.validateSchema(draft7).valid());
  }

  @Test void arguments_that_match_the_schema_are_accepted()
  {
    assertTrue(VALIDATOR.validate(NAME_ONLY, Map.of("name", "Study")).valid());
  }

  @Test void an_undeclared_argument_is_refused()
  {
    ValidationResponse response = VALIDATOR.validate(NAME_ONLY, Map.of("name", "Study", "colour", "red"));

    assertFalse(response.valid());
    assertTrue(response.errorMessage().contains("colour"), response.errorMessage());
  }

  @Test void a_missing_required_argument_is_refused()
  {
    assertFalse(VALIDATOR.validate(NAME_ONLY, Map.of()).valid());
  }

  @Test void content_given_as_a_string_is_read_as_json()
  {
    assertTrue(VALIDATOR.validate(NAME_ONLY, "{\"name\": \"Study\"}").valid());
    assertFalse(VALIDATOR.validate(NAME_ONLY, "{\"name\": 7}").valid());
  }
}
