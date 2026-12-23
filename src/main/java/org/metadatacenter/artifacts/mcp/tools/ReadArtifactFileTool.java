package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * MCP tool {@code read_artifact_file} — reads a CEDAR artifact from an absolute file path (JSON or
 * YAML, auto-detected) and returns it as expanded YAML by default or as JSON.
 *
 * <p>The point is to pull a large artifact file into the conversation without pasting it: a big
 * JSON file comes back as YAML roughly a tenth the size. To convert a file without bringing the
 * content into the conversation at all, use {@code convert_artifact_file}.
 */
public final class ReadArtifactFileTool
{
  private ReadArtifactFileTool() {}

  public static McpSchema.Tool tool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("path", Map.of(
        "type", "string",
        "description",
        "Absolute path to a CEDAR artifact file (JSON or YAML; the format is auto-detected). "
            + "e.g. /Users/me/templates/study.json"));
    properties.put("format", Map.of(
        "type", "string",
        "enum", List.of("yaml", "json"),
        "description",
        "Output format: 'yaml' (the default, expanded and lossless) or 'json'."));
    properties.put("compact", Map.of(
        "type", "boolean",
        "description",
        "When rendering YAML, emit the lean read-only compact form (keeps the root ID but drops "
            + "nested artifact IDs, provenance, version, and status). "
            + "Default false (expanded, lossless). YAML output only — an error with format: json."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("path"));

    return McpSchema.Tool.builder("read_artifact_file", schema)
        .title("Load a CEDAR artifact from a file")
        .description(
            "Reads a CEDAR artifact (template, element, field, or instance) from an absolute file "
                + "path — JSON or YAML, auto-detected — and returns it as expanded YAML by default "
                + "or as JSON. Set compact: true only for a lean read-only display. Use this to pull a large artifact file "
                + "into the conversation without pasting it: a big JSON file comes back as YAML "
                + "roughly a tenth the size. Path must be absolute. Does not validate (run "
                + "validate_schema_artifact / validate_instance_artifact, or rely on the server "
                + "on upload). To convert a file without bringing its content into the conversation "
                + "at all, use convert_artifact_file." + ArtifactExchange.VERBATIM_NOTICE)
        .build();
  }

  public static McpSchema.CallToolResult handler(
      McpSyncServerExchange exchange, McpSchema.CallToolRequest request)
  {
    Map<String, Object> args = request.arguments() == null ? Map.of() : request.arguments();

    Path path;
    boolean asYaml;
    boolean compact;
    try {
      path = ArtifactFiles.requireAbsolute(stringArg(args, "path"), "path");
      asYaml = outputIsYaml(stringArg(args, "format"));
      compact = ArtifactFiles.compactFlag(args.get("compact"));
      ArtifactFiles.requireCompactCompatibleWith(asYaml, compact);
    } catch (IllegalArgumentException e) {
      return error(e.getMessage());
    }

    String text;
    try {
      text = ArtifactFiles.read(path);
    } catch (IOException e) {
      return error("could not read " + path + ": " + ArtifactFiles.describe(e));
    }

    String rendered;
    try {
      rendered = ArtifactExchange.renderArtifact(text, asYaml, compact);
    } catch (RuntimeException e) {
      return error("file is not a parseable CEDAR artifact (YAML or JSON): " + e.getMessage());
    }
    return success(rendered);
  }

  /** Output format for read_artifact_file: explicit yaml/json, defaulting to YAML (the source extension is irrelevant). */
  private static boolean outputIsYaml(@Nullable String formatArg)
  {
    if (formatArg == null || formatArg.isBlank())
      return true;
    String format = formatArg.trim().toLowerCase();
    if (format.equals("yaml") || format.equals("yml"))
      return true;
    if (format.equals("json"))
      return false;
    throw new IllegalArgumentException("format must be 'yaml' or 'json' (got '" + formatArg + "')");
  }

  private static @Nullable String stringArg(Map<String, Object> args, String key)
  {
    Object raw = args.get(key);
    return raw == null ? null : raw.toString();
  }

  private static McpSchema.CallToolResult success(String text)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(text).build())).isError(false).build();
  }

  private static McpSchema.CallToolResult error(@Nullable String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build())).isError(true).build();
  }
}
