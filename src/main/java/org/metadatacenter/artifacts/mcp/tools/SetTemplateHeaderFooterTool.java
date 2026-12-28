package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.metadatacenter.artifacts.model.core.TemplateSchemaArtifact;
import org.metadatacenter.artifacts.model.reader.ArtifactParseException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool {@code set_template_header_footer} — sets, updates, or clears the display
 * {@code header} and {@code footer} text on a CEDAR template ({@code _ui.header} and
 * {@code _ui.footer}).
 */
public final class SetTemplateHeaderFooterTool
{
  private SetTemplateHeaderFooterTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("template", Map.of(
        "type", "string",
        "description",
        "CEDAR template as YAML (the exchange form) or JSON Schema."));
    properties.put("header", Map.of(
        "type", "string",
        "description",
        "Display header text shown at the top of the template form (_ui.header). Optional: omit "
            + "to keep the current header; pass an empty string \"\" to clear it."));
    properties.put("footer", Map.of(
        "type", "string",
        "description",
        "Display footer text shown at the bottom of the template form (_ui.footer). Optional: omit "
            + "to keep the current footer; pass an empty string \"\" to clear it."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("template"));

    return McpSchema.Tool.builder("set_template_header_footer", schema)
        .title("Set display header and footer on a CEDAR template")
        .description(
            "Sets, updates, or clears the display header and/or footer text on a CEDAR template. "
                + "Omitted parameters keep their existing values; pass an empty string \"\" to "
                + "clear. Returns the updated template as expanded YAML, re-validated with "
                + "CedarValidator." + ArtifactExchange.VERBATIM_NOTICE + ArtifactExchange.DISPLAY_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    String templateText = stringArg(args, "template");
    if (templateText == null || templateText.isBlank())
      return error("template is required and must not be blank");

    boolean hasHeader = args.containsKey("header");
    boolean hasFooter = args.containsKey("footer");
    if (!hasHeader && !hasFooter)
      return error("supply at least one of header or footer");

    String header = null;
    if (hasHeader) {
      Object raw = args.get("header");
      if (raw == null)
        header = "";
      else if (raw instanceof String s)
        header = s;
      else
        return error("header must be a string (got " + ArtifactExchange.jsonType(raw) + ")");
    }

    String footer = null;
    if (hasFooter) {
      Object raw = args.get("footer");
      if (raw == null)
        footer = "";
      else if (raw instanceof String s)
        footer = s;
      else
        return error("footer must be a string (got " + ArtifactExchange.jsonType(raw) + ")");
    }

    TemplateSchemaArtifact template;
    try {
      template = PropertyIris.ensureOnTemplate(ArtifactExchange.readTemplate(templateText));
    } catch (ArtifactParseException e) {
      return error("template rejected by reader: " + e.getMessage());
    } catch (RuntimeException e) {
      return error("template parse failed: " + ArtifactExchange.reason(e));
    }

    TemplateSchemaArtifact updated;
    try {
      boolean clearHeader = hasHeader && (header == null || header.isEmpty()) && template.templateUi().header().isPresent();
      boolean clearFooter = hasFooter && (footer == null || footer.isEmpty()) && template.templateUi().footer().isPresent();
      if (clearHeader || clearFooter) {
        LinkedHashMap<String, Object> map = ArtifactExchange.parseYamlMap(ArtifactExchange.exchangeYaml(template));
        if (hasHeader) {
          if (header == null || header.isEmpty()) map.remove("header");
          else map.put("header", header);
        }
        if (hasFooter) {
          if (footer == null || footer.isEmpty()) map.remove("footer");
          else map.put("footer", footer);
        }
        updated = ArtifactExchange.readTemplateSchemaYaml(map);
      } else {
        TemplateSchemaArtifact.Builder builder = TemplateSchemaArtifact.builder(template);
        if (hasHeader && header != null && !header.isEmpty())
          builder.withHeader(header);
        if (hasFooter && footer != null && !footer.isEmpty())
          builder.withFooter(footer);
        updated = builder.build();
      }
    } catch (RuntimeException e) {
      return error("set_template_header_footer failed: " + ArtifactExchange.reason(e));
    }

    if (!ArtifactExchange.hasUnresolvedBinding(updated)) {
      String validationError = ArtifactExchange.validateTemplate(updated);
      if (validationError != null)
        return error("updated template failed CedarValidator: " + validationError);
    }

    String yaml;
    try {
      yaml = ArtifactExchange.exchangeYaml(updated);
    } catch (RuntimeException e) {
      return error("failed to render updated template as YAML: " + e.getMessage());
    }

    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(yaml).build()))
        .isError(false)
        .build();
  }

  private static @Nullable String stringArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    return raw == null ? null : raw.toString();
  }

  private static McpSchema.CallToolResult error(@Nullable String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build()))
        .isError(true)
        .build();
  }
}
