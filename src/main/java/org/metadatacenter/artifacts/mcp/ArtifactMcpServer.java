package org.metadatacenter.artifacts.mcp;

import org.metadatacenter.artifacts.mcp.tools.ToolSchemas;
import io.modelcontextprotocol.json.McpJsonDefaults;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.metadatacenter.artifacts.mcp.tools.SetBranchConstraintTool;
import org.metadatacenter.artifacts.mcp.tools.SetClassConstraintTool;
import org.metadatacenter.artifacts.mcp.tools.SetLiteralDefaultValueTool;
import org.metadatacenter.artifacts.mcp.tools.AddElementTool;
import org.metadatacenter.artifacts.mcp.tools.AddFieldTool;
import org.metadatacenter.artifacts.mcp.tools.ReadArtifactFileTool;
import org.metadatacenter.artifacts.mcp.tools.WriteArtifactFileTool;
import org.metadatacenter.artifacts.mcp.tools.ConvertArtifactFileTool;
import org.metadatacenter.artifacts.mcp.tools.SetIriDefaultValueTool;
import org.metadatacenter.artifacts.mcp.tools.SetOntologyConstraintTool;
import org.metadatacenter.artifacts.mcp.tools.SetOptionsTool;
import org.metadatacenter.artifacts.mcp.tools.CreateElementTool;
import org.metadatacenter.artifacts.mcp.tools.CreateFieldTool;
import org.metadatacenter.artifacts.mcp.tools.CreateElementInstanceTool;
import org.metadatacenter.artifacts.mcp.tools.CreateTemplateInstanceTool;
import org.metadatacenter.artifacts.mcp.tools.CreateTemplateTool;
import org.metadatacenter.artifacts.mcp.tools.RemoveAnnotationTool;
import org.metadatacenter.artifacts.mcp.tools.SetAttributeValueTool;
import org.metadatacenter.artifacts.mcp.tools.UnsetAttributeValueTool;
import org.metadatacenter.artifacts.mcp.tools.RemoveChildTool;
import org.metadatacenter.artifacts.mcp.tools.RemoveConstraintTool;
import org.metadatacenter.artifacts.mcp.tools.ReorderChildrenTool;
import org.metadatacenter.artifacts.mcp.tools.ReplaceElementTool;
import org.metadatacenter.artifacts.mcp.tools.ReplaceFieldTool;
import org.metadatacenter.artifacts.mcp.tools.SetLiteralAnnotationTool;
import org.metadatacenter.artifacts.mcp.tools.SetLiteralFieldValueTool;
import org.metadatacenter.artifacts.mcp.tools.SetElementInstanceTool;
import org.metadatacenter.artifacts.mcp.tools.SetIriAnnotationTool;
import org.metadatacenter.artifacts.mcp.tools.SetIriFieldValueTool;
import org.metadatacenter.artifacts.mcp.tools.UnsetFieldValueTool;
import org.metadatacenter.artifacts.mcp.tools.RenderSchemaArtifactTool;
import org.metadatacenter.artifacts.mcp.tools.RenderInstanceArtifactTool;
import org.metadatacenter.artifacts.mcp.tools.ValidateInstanceArtifactTool;
import org.metadatacenter.artifacts.mcp.tools.AddTermExclusionTool;
import org.metadatacenter.artifacts.mcp.tools.BindFieldValueConstraintTool;
import org.metadatacenter.artifacts.mcp.tools.CreateValueConstraintTool;
import org.metadatacenter.artifacts.mcp.tools.RemoveTermExclusionTool;
import org.metadatacenter.artifacts.mcp.tools.SetFieldMetadataTool;
import org.metadatacenter.artifacts.mcp.tools.SetTemplateHeaderFooterTool;
import org.metadatacenter.artifacts.mcp.tools.ValidateSchemaArtifactTool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * MCP server that exposes the CEDAR artifact library's builders, readers, and renderers as
 * composable tools.
 *
 * <p>Tools live one-per-class under the {@code tools} package and are registered here via
 * {@link #main(String[])}. See {@code DESIGN.md} for the architectural principles and
 * {@code README.md} for the tool inventory.
 */
public final class ArtifactMcpServer
{
  private static final String SERVER_NAME = "cedar-artifact-mcp";
  private static final String SERVER_VERSION = loadVersion();

  private ArtifactMcpServer() {}

  /**
   * Reads the build-stamped version from the filtered {@code <name>.version} resource. Falls back
   * to "unknown" when the resource is missing or was copied without filtering (e.g. an IDE run
   * that skips Maven resource filtering), so the server still starts.
   */
  private static String loadVersion()
  {
    try (java.io.InputStream in =
             ArtifactMcpServer.class.getResourceAsStream("/" + SERVER_NAME + ".version")) {
      if (in != null) {
        java.util.Properties props = new java.util.Properties();
        props.load(in);
        String version = props.getProperty("version");
        if (version != null && !version.isBlank() && !version.startsWith("${"))
          return version;
      }
    } catch (java.io.IOException ignored) {
      // fall through to the sentinel below
    }
    return "unknown";
  }

  public static void main(String[] args) throws InterruptedException
  {
    McpSyncServer server = McpServer.sync(StdioGuard.transport(McpJsonDefaults.getMapper(), System.in, System.out))
        .serverInfo(SERVER_NAME, SERVER_VERSION)
        .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
        .tools(toolSpecifications())
        .build();

    // Stdio transport reads from System.in in a background thread. Keep the main thread
    // alive until the JVM is interrupted (typically when the parent process closes stdin).
    Runtime.getRuntime().addShutdownHook(new Thread(server::close));
    Thread.currentThread().join();
  }

  /**
   * Every tool the server registers, each handler wrapped in {@link ToolSafetyNet}. A new tool is
   * added here, and the adversarial suites, which drive every entry, then cover it too.
   */
  static List<McpServerFeatures.SyncToolSpecification> toolSpecifications()
  {
    return List.of(
        register(pingTool(), ArtifactMcpServer::pingHandler),
        register(CreateTemplateTool.tool(), CreateTemplateTool::handler),
        register(CreateElementTool.tool(), CreateElementTool::handler),
        register(CreateFieldTool.tool(), CreateFieldTool::handler),
        register(CreateValueConstraintTool.tool(), CreateValueConstraintTool::handler),
        register(BindFieldValueConstraintTool.tool(), BindFieldValueConstraintTool::handler),
        register(SetFieldMetadataTool.tool(), SetFieldMetadataTool::handler),
        register(SetTemplateHeaderFooterTool.tool(), SetTemplateHeaderFooterTool::handler),
        register(RenderSchemaArtifactTool.tool(), RenderSchemaArtifactTool::handler),
        register(RenderInstanceArtifactTool.tool(), RenderInstanceArtifactTool::handler),
        register(AddFieldTool.tool(), AddFieldTool::handler),
        register(AddElementTool.tool(), AddElementTool::handler),
        register(RemoveChildTool.tool(), RemoveChildTool::handler),
        register(ReplaceFieldTool.tool(), ReplaceFieldTool::handler),
        register(ReplaceElementTool.tool(), ReplaceElementTool::handler),
        register(ReorderChildrenTool.tool(), ReorderChildrenTool::handler),
        register(SetClassConstraintTool.tool(), SetClassConstraintTool::handler),
        register(SetOntologyConstraintTool.tool(), SetOntologyConstraintTool::handler),
        register(SetOptionsTool.tool(), SetOptionsTool::handler),
        register(SetBranchConstraintTool.tool(), SetBranchConstraintTool::handler),
        register(RemoveConstraintTool.tool(), RemoveConstraintTool::handler),
        register(AddTermExclusionTool.tool(), AddTermExclusionTool::handler),
        register(RemoveTermExclusionTool.tool(), RemoveTermExclusionTool::handler),
        register(SetLiteralDefaultValueTool.tool(), SetLiteralDefaultValueTool::handler),
        register(SetIriDefaultValueTool.tool(), SetIriDefaultValueTool::handler),
        register(CreateTemplateInstanceTool.tool(), CreateTemplateInstanceTool::handler),
        register(CreateElementInstanceTool.tool(), CreateElementInstanceTool::handler),
        register(ValidateInstanceArtifactTool.tool(), ValidateInstanceArtifactTool::handler),
        register(ValidateSchemaArtifactTool.tool(), ValidateSchemaArtifactTool::handler),
        register(SetLiteralFieldValueTool.tool(), SetLiteralFieldValueTool::handler),
        register(SetIriFieldValueTool.tool(), SetIriFieldValueTool::handler),
        register(SetElementInstanceTool.tool(), SetElementInstanceTool::handler),
        register(UnsetFieldValueTool.tool(), UnsetFieldValueTool::handler),
        register(SetLiteralAnnotationTool.tool(), SetLiteralAnnotationTool::handler),
        register(SetIriAnnotationTool.tool(), SetIriAnnotationTool::handler),
        register(RemoveAnnotationTool.tool(), RemoveAnnotationTool::handler),
        register(SetAttributeValueTool.tool(), SetAttributeValueTool::handler),
        register(UnsetAttributeValueTool.tool(), UnsetAttributeValueTool::handler),
        register(ReadArtifactFileTool.tool(), ReadArtifactFileTool::handler),
        register(WriteArtifactFileTool.tool(), WriteArtifactFileTool::handler),
        register(ConvertArtifactFileTool.tool(), ConvertArtifactFileTool::handler));
  }

  private static McpServerFeatures.SyncToolSpecification register(
      McpSchema.Tool tool,
      BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult> handler)
  {
    return new McpServerFeatures.SyncToolSpecification(tool, ToolSafetyNet.guard(tool.name(), handler));
  }

  // -----------------------------------------------------------------------
  // ping — diagnostic, no library interaction
  // -----------------------------------------------------------------------

  private static McpSchema.Tool pingTool()
  {
    Map<String, Object> properties = new LinkedHashMap<>();
    properties.put("message", Map.of("type", "string", "description", "Arbitrary string to echo back."));

    Map<String, Object> schema = ToolSchemas.object(properties, List.of("message"));

    return McpSchema.Tool.builder("ping", schema)
        .title("ping")
        .description("Echoes the supplied message, with the server name and version appended. "
            + "Used to verify the MCP server is reachable and to report which build is running.")
        .build();
  }

  private static McpSchema.CallToolResult pingHandler(
      McpSyncServerExchange exchange,
      McpSchema.CallToolRequest request)
  {
    Object raw = request.arguments() == null ? null : request.arguments().get("message");
    String message = raw == null ? "" : raw.toString();

    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(
            "pong: " + message + " (" + SERVER_NAME + " " + SERVER_VERSION + ")").build()))
        .isError(false)
        .build();
  }
}
