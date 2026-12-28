package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.metadatacenter.artifacts.model.core.FieldSchemaArtifact;
import org.metadatacenter.artifacts.model.core.TemplateSchemaArtifact;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Tests for per-field question metadata (#6) and template header/footer (#7). */
final class FieldMetadataAndTemplateDisplayTest
{
  @Test void create_field_and_set_field_metadata_round_trip_labels_and_language()
  {
    String fieldYaml = ok(invoke(CreateFieldTool::handler, "create_field", Map.of(
        "type", "text-field",
        "name", "Age",
        "preferred_label", "What is the participant's age?",
        "alternate_labels", List.of("Participant age", "Age in years"),
        "language", "en")));

    FieldSchemaArtifact created = ArtifactExchange.readField(fieldYaml);
    assertEquals("What is the participant's age?", created.preferredLabel().orElseThrow());
    assertEquals(List.of("Participant age", "Age in years"), created.alternateLabels());
    assertEquals("en", created.language().orElseThrow());

    // Update language only — prefLabel and altLabels remain
    String updatedLang = ok(invoke(SetFieldMetadataTool::handler, "set_field_metadata", Map.of(
        "field", fieldYaml,
        "language", "hu")));
    FieldSchemaArtifact afterLang = ArtifactExchange.readField(updatedLang);
    assertEquals("What is the participant's age?", afterLang.preferredLabel().orElseThrow());
    assertEquals(List.of("Participant age", "Age in years"), afterLang.alternateLabels());
    assertEquals("hu", afterLang.language().orElseThrow());

    // Clear all three
    String cleared = ok(invoke(SetFieldMetadataTool::handler, "set_field_metadata", Map.of(
        "field", updatedLang,
        "preferred_label", "",
        "alternate_labels", List.of(),
        "language", "")));
    FieldSchemaArtifact afterClear = ArtifactExchange.readField(cleared);
    assertTrue(afterClear.preferredLabel().isEmpty());
    assertTrue(afterClear.alternateLabels().isEmpty());
    assertTrue(afterClear.language().isEmpty());
  }

  @Test void create_template_and_set_template_header_footer_round_trip_and_preserve_children()
  {
    String template = ok(invoke(CreateTemplateTool::handler, "create_template", Map.of(
        "name", "Intake",
        "header", "Welcome to Intake",
        "footer", "Confidential")));

    TemplateSchemaArtifact parsed = ArtifactExchange.readTemplate(template);
    assertEquals("Welcome to Intake", parsed.templateUi().header().orElseThrow());
    assertEquals("Confidential", parsed.templateUi().footer().orElseThrow());

    // Add a child, then update footer and clear header — child property IRI stays intact
    String field = ok(invoke(CreateFieldTool::handler, "create_field", Map.of("type", "text-field", "name", "Title")));
    template = ok(invoke(AddFieldTool::handler, "add_field", Map.of(
        "parent", template, "child", field, "key", "title", "property_iri", "https://schema.org/name")));

    template = ok(invoke(SetTemplateHeaderFooterTool::handler, "set_template_header_footer", Map.of(
        "template", template,
        "header", "",
        "footer", "Updated footer")));

    TemplateSchemaArtifact after = ArtifactExchange.readTemplate(template);
    assertTrue(after.templateUi().header().isEmpty());
    assertEquals("Updated footer", after.templateUi().footer().orElseThrow());
    assertEquals("https://schema.org/name",
        after.getFieldSchemaArtifact("title").propertyUri().orElseThrow().toString());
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
