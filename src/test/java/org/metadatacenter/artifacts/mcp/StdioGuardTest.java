package org.metadatacenter.artifacts.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.McpJsonDefaults;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The stdio guard passes on every line the SDK's transport can decode, unchanged and in order, and
 * answers every other line itself, so that no inbound line can end the session.
 */
final class StdioGuardTest
{
  private static final ObjectMapper JSON = new ObjectMapper();

  private static final String INITIALIZE = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":"
      + "{\"protocolVersion\":\"2024-11-05\",\"capabilities\":{},\"clientInfo\":{\"name\":\"t\",\"version\":\"0\"}}}";
  private static final String PING = "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"ping\"}";

  /** What the transport reads and what the guard answers, for the given input. */
  private record Run(String passed, List<JsonNode> answers) {}

  private static Run run(String input) throws IOException
  {
    ByteArrayOutputStream written = new ByteArrayOutputStream();
    StdioGuard.LineOutput output = new StdioGuard.LineOutput(written);
    InputStream checked = new StdioGuard.CheckedInput(
        new ByteArrayInputStream(input.getBytes(StandardCharsets.UTF_8)), output, McpJsonDefaults.getMapper());
    String passed = new String(checked.readAllBytes(), StandardCharsets.UTF_8);
    List<JsonNode> answers = new ArrayList<>();
    for (String line : written.toString(StandardCharsets.UTF_8).split("\n"))
      if (!line.isEmpty())
        answers.add(JSON.readTree(line));
    return new Run(passed, answers);
  }

  private static String nested(int depth)
  {
    return "{\"a\":".repeat(depth) + "1" + "}".repeat(depth);
  }

  @Test void lines_that_decode_pass_unchanged_and_in_order() throws IOException
  {
    String input = INITIALIZE + "\n" + PING + "\r\n" + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}";
    Run run = run(input);
    assertEquals(INITIALIZE + "\n" + PING + "\r\n"
        + "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/initialized\"}\n", run.passed());
    assertEquals(List.of(), run.answers());
  }

  @Test void a_line_that_is_not_json_is_answered_with_a_null_id() throws IOException
  {
    Run run = run("this is not json\n" + PING + "\n");
    assertEquals(PING + "\n", run.passed());
    assertEquals(1, run.answers().size(), run.answers().toString());
    JsonNode answer = run.answers().get(0);
    assertTrue(answer.has("id") && answer.path("id").isNull(), answer.toString());
    assertEquals(-32700, answer.path("error").path("code").asInt(), answer.toString());
  }

  @Test void a_request_nested_past_the_parser_limit_is_answered_with_its_id() throws IOException
  {
    String deep = "{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"ping\","
        + "\"arguments\":{\"message\":" + nested(600) + "}}}";
    Run run = run(deep + "\n" + PING + "\n");
    assertEquals(PING + "\n", run.passed());
    assertEquals(1, run.answers().size(), run.answers().toString());
    JsonNode answer = run.answers().get(0);
    assertEquals(7, answer.path("id").asInt(), answer.toString());
    String message = answer.path("error").path("message").asText();
    assertTrue(message.contains("nesting depth"), message);
    assertFalse(message.contains("StreamReadConstraints") || message.contains("HashMap"), message);
  }

  @Test void a_string_id_found_after_the_params_is_kept() throws IOException
  {
    String deep = "{\"jsonrpc\":\"2.0\",\"method\":\"tools/call\",\"params\":" + nested(100_000) + ",\"id\":\"call-9\"}";
    Run run = run(deep + "\n");
    assertEquals("", run.passed());
    assertEquals("call-9", run.answers().get(0).path("id").asText(), run.answers().toString());
  }

  @Test void a_notification_that_does_not_decode_is_dropped_without_an_answer() throws IOException
  {
    String deep = "{\"jsonrpc\":\"2.0\",\"method\":\"notifications/cancelled\",\"params\":" + nested(600) + "}";
    Run run = run(deep + "\n" + PING + "\n");
    assertEquals(PING + "\n", run.passed());
    assertEquals(List.of(), run.answers());
  }

  @Test void blank_lines_are_dropped() throws IOException
  {
    Run run = run("\n   \n\r\n" + PING + "\n\n");
    assertEquals(PING + "\n", run.passed());
    assertEquals(List.of(), run.answers());
  }

  @Test void an_overlong_line_is_refused_and_the_next_line_still_passes() throws IOException
  {
    String huge = "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"ping\","
        + "\"arguments\":{\"message\":\"" + "x".repeat(StdioGuard.MAX_LINE_BYTES) + "\"}}}";
    Run run = run(huge + "\n" + PING + "\n");
    assertEquals(PING + "\n", run.passed());
    assertEquals(3, run.answers().get(0).path("id").asInt(), run.answers().toString());
    assertTrue(run.answers().get(0).path("error").path("message").asText().contains("longer than"),
        run.answers().toString());
  }

  @Test void a_json_value_other_than_an_object_is_refused() throws IOException
  {
    Run run = run("[1,2,3]\n\"text\"\n" + PING + "\n");
    assertEquals(PING + "\n", run.passed());
    assertEquals(2, run.answers().size(), run.answers().toString());
  }

  /** The transport writes a message and its newline separately; the guard's line must not land between them. */
  @Test void the_guards_own_lines_never_split_a_message() throws IOException
  {
    ByteArrayOutputStream written = new ByteArrayOutputStream();
    StdioGuard.LineOutput output = new StdioGuard.LineOutput(written);
    output.write("{\"jsonrpc\":\"2.0\",\"id\":1,".getBytes(StandardCharsets.UTF_8));
    output.flush();
    output.writeLine("{\"guard\":true}");
    output.write("\"result\":{}}".getBytes(StandardCharsets.UTF_8));
    output.write('\n');
    assertEquals("{\"guard\":true}\n{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}\n",
        written.toString(StandardCharsets.UTF_8));
  }
}
