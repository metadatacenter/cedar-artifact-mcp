package org.metadatacenter.artifacts.mcp;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonFactoryBuilder;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Keeps one unreadable message from ending a stdio session.
 *
 * <p>The SDK's stdio transport closes the session when a line fails to decode: a line that is not
 * JSON, a blank line, a line over its size limit, or valid JSON nested more deeply than its parser
 * allows. The process keeps running but answers nothing more, so the client waits until it gives
 * up. The guard reads each line first, decodes it the way the transport will, and passes on only
 * lines that decode. It answers any other line itself with a JSON-RPC parse error carrying the
 * request's id when the id can be found, so the client's call ends and later calls are served.
 */
final class StdioGuard
{
  private static final Logger LOG = LoggerFactory.getLogger(StdioGuard.class);

  /** The longest line passed on, which the transport is also told, so the two limits agree. */
  static final int MAX_LINE_BYTES = 16 * 1024 * 1024;

  /** How much of an overlong line is kept to look for its id. */
  private static final int ID_SEARCH_BYTES = 64 * 1024;

  private static final int PARSE_ERROR = -32700;

  /** A decoding error can quote the message, which may be as long as a line. */
  private static final int MAX_PROBLEM_LENGTH = 500;

  /** Reads JSON past every limit, only to find a rejected request's id. */
  private static final JsonFactory LENIENT_JSON = new JsonFactoryBuilder()
      .streamReadConstraints(StreamReadConstraints.builder()
          .maxNestingDepth(Integer.MAX_VALUE).maxNumberLength(Integer.MAX_VALUE)
          .maxStringLength(Integer.MAX_VALUE).build())
      .build();

  private StdioGuard() {}

  static StdioServerTransportProvider transport(McpJsonMapper mapper, InputStream in, OutputStream out)
  {
    LineOutput output = new LineOutput(out);
    return new StdioServerTransportProvider(mapper, new CheckedInput(in, output, mapper), output, MAX_LINE_BYTES);
  }

  /** The input the transport reads: the lines that decode, each ending in a newline. */
  static final class CheckedInput extends InputStream
  {
    private final InputStream in;
    private final LineOutput output;
    private final McpJsonMapper mapper;
    private final byte[] buffer = new byte[8192];
    private int start;
    private int end;
    private byte[] pending = new byte[0];
    private int position;

    CheckedInput(InputStream in, LineOutput output, McpJsonMapper mapper)
    {
      this.in = in;
      this.output = output;
      this.mapper = mapper;
    }

    @Override public int read() throws IOException
    {
      return fill() ? pending[position++] & 0xff : -1;
    }

    @Override public int read(byte[] buffer, int offset, int length) throws IOException
    {
      if (length == 0)
        return 0;
      if (!fill())
        return -1;
      int count = Math.min(length, pending.length - position);
      System.arraycopy(pending, position, buffer, offset, count);
      position += count;
      return count;
    }

    @Override public void close() throws IOException
    {
      in.close();
    }

    /** Makes a line that decodes available, or returns false at the end of the input. */
    private boolean fill() throws IOException
    {
      while (position >= pending.length) {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        boolean overlong = false;
        int next;
        while ((next = nextByte()) != -1 && next != '\n') {
          if (line.size() < MAX_LINE_BYTES)
            line.write(next);
          else
            overlong = true;
        }
        if (next == -1 && line.size() == 0)
          return false;
        byte[] bytes = line.toByteArray();
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (text.isBlank())
          continue;
        if (overlong) {
          reject(text.substring(0, Math.min(text.length(), ID_SEARCH_BYTES)),
              "the message is longer than " + MAX_LINE_BYTES + " bytes");
          continue;
        }
        String problem = problem(text);
        if (problem != null) {
          reject(text, problem);
          continue;
        }
        pending = Arrays.copyOf(bytes, bytes.length + 1);
        pending[bytes.length] = '\n';
        position = 0;
      }
      return true;
    }

    private int nextByte() throws IOException
    {
      if (start == end) {
        int count = in.read(buffer, 0, buffer.length);
        if (count <= 0)
          return -1;
        start = 0;
        end = count;
      }
      return buffer[start++] & 0xff;
    }

    /** Why the transport would fail to decode the line, or null when it would not. */
    private @Nullable String problem(String line)
    {
      try {
        McpSchema.deserializeJsonRpcMessage(mapper, line);
        return null;
      } catch (Exception | StackOverflowError e) {
        return describe(e);
      }
    }

    private void reject(String line, String problem) throws IOException
    {
      LOG.warn("Refused an inbound message: {}", problem);
      Id id = idOf(line);
      if (id.json() && !id.request())
        return;
      Map<String, Object> error = new LinkedHashMap<>();
      error.put("code", PARSE_ERROR);
      error.put("message", "Parse error: " + problem);
      Map<String, Object> response = new LinkedHashMap<>();
      response.put("jsonrpc", "2.0");
      response.put("id", id.value());
      response.put("error", error);
      output.writeLine(mapper.writeValueAsString(response));
    }
  }

  /**
   * What a rejected line says about its id. A line that is not JSON gets an answer with a null id,
   * as JSON-RPC asks. A JSON object without an id is a notification and gets none.
   */
  private record Id(boolean json, boolean request, @Nullable Object value) {}

  private static Id idOf(String line)
  {
    try (JsonParser parser = LENIENT_JSON.createParser(line)) {
      if (parser.nextToken() != JsonToken.START_OBJECT)
        return new Id(false, false, null);
      JsonToken token;
      while ((token = parser.nextToken()) == JsonToken.FIELD_NAME) {
        String name = parser.currentName();
        JsonToken value = parser.nextToken();
        if ("id".equals(name) && value == JsonToken.VALUE_NUMBER_INT)
          return new Id(true, true, parser.getNumberValue());
        if ("id".equals(name) && value == JsonToken.VALUE_STRING)
          return new Id(true, true, parser.getText());
        if ("id".equals(name))
          return new Id(true, true, null);
        parser.skipChildren();
      }
      return token == JsonToken.END_OBJECT ? new Id(true, false, null) : new Id(false, false, null);
    } catch (IOException | RuntimeException e) {
      return new Id(false, false, null);
    }
  }

  /**
   * The innermost cause's message, without the parser's settings, its source excerpt, or the
   * mapping path, which describe the parser rather than the message.
   */
  static String describe(Throwable e)
  {
    Throwable cause = e;
    while (cause.getCause() != null && cause.getCause() != cause)
      cause = cause.getCause();
    if (cause instanceof StackOverflowError)
      return "the message is nested too deeply";
    String message = cause.getMessage() == null ? "" : cause.getMessage();
    message = message.replaceAll(", from `[^`]*`", "")
        .replaceAll("\\s*\\(through reference chain:.*", "")
        .replaceAll("(?s)\\s*\\n at \\[Source.*", "");
    if (message.isBlank())
      return "the message is not a JSON-RPC message";
    return message.length() <= MAX_PROBLEM_LENGTH ? message : message.substring(0, MAX_PROBLEM_LENGTH) + "…";
  }

  /**
   * The output the transport writes to. It writes a message and its newline separately, so a line
   * is passed on only once complete, and the guard's own lines go out between whole messages.
   */
  static final class LineOutput extends OutputStream
  {
    private final OutputStream out;
    private final ByteArrayOutputStream partial = new ByteArrayOutputStream();

    LineOutput(OutputStream out)
    {
      this.out = out;
    }

    @Override public synchronized void write(int b) throws IOException
    {
      partial.write(b);
      if (b == '\n') {
        partial.writeTo(out);
        partial.reset();
        out.flush();
      }
    }

    @Override public synchronized void write(byte[] bytes, int offset, int length) throws IOException
    {
      int from = offset;
      for (int i = offset; i < offset + length; i++)
        if (bytes[i] == '\n') {
          partial.write(bytes, from, i + 1 - from);
          partial.writeTo(out);
          partial.reset();
          out.flush();
          from = i + 1;
        }
      partial.write(bytes, from, offset + length - from);
    }

    @Override public synchronized void flush() throws IOException
    {
      out.flush();
    }

    @Override public synchronized void close() throws IOException
    {
      partial.writeTo(out);
      partial.reset();
      out.close();
    }

    synchronized void writeLine(String line) throws IOException
    {
      out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
      out.flush();
    }
  }
}
