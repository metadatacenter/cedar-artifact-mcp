package org.metadatacenter.artifacts.mcp;

import io.modelcontextprotocol.server.McpSyncServerExchange;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

/**
 * The last line of defence around every tool handler. Each handler reports a bad argument as an
 * error result itself (DESIGN.md Principle 5). A failure it did not anticipate would otherwise leave
 * the handler as an exception, which the SDK answers with a JSON-RPC protocol error quoting the
 * exception's message. The net turns any such failure, an {@link Error} such as {@link
 * StackOverflowError} included, into an error result that names the tool and the kind of failure,
 * without a stack trace or an internal class name. The full trace goes to the log on standard
 * error, which the client does not read as protocol output.
 */
final class ToolSafetyNet
{
  private static final Logger LOG = LoggerFactory.getLogger(ToolSafetyNet.class);

  /** Opens every message the net writes, so a test can tell that a handler did not report a failure itself. */
  static final String UNEXPECTED = "Unexpected failure in ";

  /**
   * The longest error message passed on. A message that quotes a whole oversize argument back
   * would otherwise fill the caller's context with text it already has.
   */
  static final int MAX_ERROR_LENGTH = 4000;

  private ToolSafetyNet() {}

  static BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult> guard(
      String toolName,
      BiFunction<McpSyncServerExchange, McpSchema.CallToolRequest, McpSchema.CallToolResult> handler)
  {
    return (exchange, request) -> {
      McpSchema.CallToolResult result;
      try {
        result = handler.apply(exchange, request);
      } catch (StackOverflowError e) {
        LOG.warn("{} overflowed the stack", toolName);
        return error(UNEXPECTED + toolName + ": the input is nested too deeply to process.");
      } catch (OutOfMemoryError e) {
        LOG.warn("{} ran out of memory", toolName);
        return error(UNEXPECTED + toolName + ": the input is too large to process.");
      } catch (Throwable e) {
        LOG.error("{} failed unexpectedly", toolName, e);
        return error(UNEXPECTED + toolName + ": the arguments could not be processed. Check that each "
            + "argument has the type and form the tool describes.");
      }
      if (result == null)
        return error(UNEXPECTED + toolName + ": the tool returned no result.");
      if (Boolean.TRUE.equals(result.isError()) && !hasText(result))
        return error(toolName + " failed without a message.");
      if (Boolean.TRUE.equals(result.isError()))
        return shortened(result);
      return result;
    };
  }

  /** The error result with each overlong text cut to {@link #MAX_ERROR_LENGTH} characters. */
  private static McpSchema.CallToolResult shortened(McpSchema.CallToolResult result)
  {
    boolean changed = false;
    List<McpSchema.Content> content = new ArrayList<>();
    for (McpSchema.Content item : result.content()) {
      if (item instanceof McpSchema.TextContent text && text.text() != null
          && text.text().length() > MAX_ERROR_LENGTH) {
        int kept = MAX_ERROR_LENGTH - 100;
        if (Character.isHighSurrogate(text.text().charAt(kept - 1)))
          kept--;
        content.add(McpSchema.TextContent.builder(text.text().substring(0, kept)
            + "… (" + (text.text().length() - kept) + " more characters)").build());
        changed = true;
      } else {
        content.add(item);
      }
    }
    return changed ? McpSchema.CallToolResult.builder().content(content).isError(true).build() : result;
  }

  private static boolean hasText(McpSchema.CallToolResult result)
  {
    List<McpSchema.Content> content = result.content();
    if (content == null)
      return false;
    for (McpSchema.Content item : content)
      if (item instanceof McpSchema.TextContent text && text.text() != null && !text.text().isBlank())
        return true;
    return false;
  }

  private static McpSchema.CallToolResult error(String message)
  {
    return McpSchema.CallToolResult.builder()
        .content(List.of(McpSchema.TextContent.builder(message).build())).isError(true).build();
  }
}
