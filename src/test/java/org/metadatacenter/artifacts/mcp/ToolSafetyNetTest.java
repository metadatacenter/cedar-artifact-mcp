package org.metadatacenter.artifacts.mcp;

import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whatever a handler throws, an {@link Error} included, the net around it turns into a short error
 * result that names the tool and carries no class name or stack trace.
 */
final class ToolSafetyNetTest
{
  private static McpSchema.CallToolResult call(
      BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult> handler)
  {
    return ToolSafetyNet.guard("probe", handler).apply(null, new McpSchema.CallToolRequest("probe", Map.of()));
  }

  private static String text(McpSchema.CallToolResult result)
  {
    return ((McpSchema.TextContent) result.content().get(0)).text();
  }

  private static void assertCleanError(McpSchema.CallToolResult result, String expected)
  {
    assertTrue(result.isError(), text(result));
    assertTrue(text(result).startsWith(ToolSafetyNet.UNEXPECTED + "probe"), text(result));
    assertTrue(text(result).contains(expected), text(result));
    assertFalse(text(result).matches("(?s).*(Exception|Error|java\\.|\\n\\s+at ).*"), text(result));
  }

  @Test void a_runtime_exception_becomes_an_error_result()
  {
    assertCleanError(call((e, r) -> {
      throw new NullPointerException("Cannot invoke \"java.nio.file.Path.toString()\"");
    }), "could not be processed");
  }

  @Test void a_stack_overflow_becomes_an_error_result()
  {
    assertCleanError(call((e, r) -> recurse(0)), "nested too deeply");
  }

  private static McpSchema.CallToolResult recurse(int depth)
  {
    return depth < 0 ? null : recurse(depth + 1);
  }

  @Test void running_out_of_memory_becomes_an_error_result()
  {
    assertCleanError(call((e, r) -> {
      throw new OutOfMemoryError("Java heap space");
    }), "too large");
  }

  @Test void a_missing_result_becomes_an_error_result()
  {
    assertCleanError(call((e, r) -> null), "no result");
  }

  @Test void an_error_without_a_message_gets_one()
  {
    McpSchema.CallToolResult result = call((e, r) -> McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(" ").build())).isError(true).build());
    assertTrue(result.isError());
    assertEquals("probe failed without a message.", text(result));
  }

  @Test void an_overlong_error_is_shortened_but_a_long_result_is_not()
  {
    String longText = "x".repeat(ToolSafetyNet.MAX_ERROR_LENGTH * 10);
    McpSchema.CallToolResult error = call((e, r) -> McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(longText).build())).isError(true).build());
    assertTrue(error.isError());
    assertTrue(text(error).length() <= ToolSafetyNet.MAX_ERROR_LENGTH, String.valueOf(text(error).length()));
    assertTrue(text(error).endsWith(" more characters)"), text(error).substring(text(error).length() - 40));

    McpSchema.CallToolResult success = McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(longText).build())).isError(false).build();
    assertSame(success, call((e, r) -> success));
  }

  /**
   * Every registered handler is wrapped, so no tool can be added without the net. Each argument is
   * an object whose text form throws, which reaches any handler that turns an argument into text.
   */
  @Test void every_registered_tool_is_guarded()
  {
    Object hostile = new Object()
    {
      @Override public String toString()
      {
        throw new IllegalStateException("toString must not escape");
      }
    };
    for (McpServerFeatures.SyncToolSpecification spec : ArtifactMcpServer.toolSpecifications()) {
      @SuppressWarnings("unchecked")
      Map<String, Object> properties = (Map<String, Object>) spec.tool().inputSchema().get("properties");
      Map<String, Object> args = new java.util.LinkedHashMap<>();
      properties.keySet().forEach(name -> args.put(name, hostile));
      McpSchema.CallToolResult result = spec.callHandler().apply(null,
          new McpSchema.CallToolRequest(spec.tool().name(), args));
      assertTrue(result.isError(), spec.tool().name() + ": " + text(result));
      assertFalse(text(result).contains("toString must not escape"), spec.tool().name() + ": " + text(result));
    }
  }
}
