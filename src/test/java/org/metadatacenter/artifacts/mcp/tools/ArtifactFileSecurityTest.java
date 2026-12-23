package org.metadatacenter.artifacts.mcp.tools;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * The file tools take any absolute path the user can reach, by design. The server runs as the user,
 * and README.md documents absolute paths, not a sandbox. What they must not do is read a device or a
 * pipe, read an unbounded amount into memory, hang, leave a truncated artifact behind, replace a
 * directory, or fail with anything but a short error result.
 */
final class ArtifactFileSecurityTest
{
  private static final Duration PROMPTLY = Duration.ofSeconds(10);

  private static String template()
  {
    McpSchema.CallToolResult result = CreateTemplateTool.handler(null,
        ToolCalls.request("create_template", Map.of("name", "Study")));
    assertFalse(result.isError(), textOf(result));
    return textOf(result);
  }

  private static McpSchema.CallToolResult read(String path)
  {
    return assertTimeoutPreemptively(PROMPTLY, () -> ReadArtifactFileTool.handler(null,
        ToolCalls.request("read_artifact_file", Map.of("path", path))));
  }

  private static McpSchema.CallToolResult write(String artifact, String path)
  {
    return assertTimeoutPreemptively(PROMPTLY, () -> WriteArtifactFileTool.handler(null,
        ToolCalls.request("write_artifact_file", Map.of("artifact", artifact, "path", path))));
  }

  private static McpSchema.CallToolResult convert(String source, String dest)
  {
    return assertTimeoutPreemptively(PROMPTLY, () -> ConvertArtifactFileTool.handler(null,
        ToolCalls.request("convert_artifact_file", Map.of("source_path", source, "dest_path", dest))));
  }

  private static void assertRefused(McpSchema.CallToolResult result, String expected)
  {
    assertTrue(result.isError(), "expected an error mentioning '" + expected + "'; got: " + textOf(result));
    assertTrue(textOf(result).contains(expected), textOf(result));
    assertFalse(textOf(result).contains("Exception"), textOf(result));
  }

  private static boolean posix()
  {
    return FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
  }

  private static Path fifo(Path dir) throws Exception
  {
    Path fifo = dir.resolve("pipe.yaml");
    Process mkfifo = new ProcessBuilder("mkfifo", fifo.toString()).start();
    assumeTrue(mkfifo.waitFor() == 0 && Files.exists(fifo), "mkfifo is not available");
    return fifo;
  }

  // ------------------------------------------------------------------ reading

  @Test void a_device_is_refused_without_reading_it()
  {
    assumeTrue(Files.exists(Path.of("/dev/zero")));
    assertRefused(read("/dev/zero"), "not a regular file");
    assertRefused(convert("/dev/zero", "/tmp/never-written.yaml"), "not a regular file");
  }

  @Test void a_symbolic_link_to_a_device_is_refused(@TempDir Path dir) throws IOException
  {
    assumeTrue(Files.exists(Path.of("/dev/zero")));
    Path link = Files.createSymbolicLink(dir.resolve("zero.yaml"), Path.of("/dev/zero"));
    assertRefused(read(link.toString()), "not a regular file");
  }

  @Test void a_named_pipe_is_refused_without_blocking(@TempDir Path dir) throws Exception
  {
    Path fifo = fifo(dir);
    assertRefused(read(fifo.toString()), "not a regular file");
    assertRefused(write(template(), fifo.toString()), "not a regular file");
  }

  @Test void a_directory_is_refused(@TempDir Path dir)
  {
    assertRefused(read(dir.toString()), "directory");
    assertRefused(write(template(), dir.toString()), "directory");
    assertTrue(Files.isDirectory(dir), "the directory must survive");
  }

  @Test void a_file_over_the_cap_is_refused_without_being_read(@TempDir Path dir) throws IOException
  {
    Path big = dir.resolve("big.json");
    try (RandomAccessFile file = new RandomAccessFile(big.toFile(), "rw")) {
      file.setLength(ArtifactFiles.MAX_FILE_BYTES + 1L);
    }
    assertRefused(read(big.toString()), "bytes");
  }

  @Test void text_that_is_not_utf8_is_refused(@TempDir Path dir) throws IOException
  {
    Path latin1 = dir.resolve("latin1.yaml");
    Files.write(latin1, "type: template\nname: Café\n".getBytes(StandardCharsets.ISO_8859_1));
    assertRefused(read(latin1.toString()), "not UTF-8");
  }

  @Test void a_missing_file_is_named_plainly(@TempDir Path dir)
  {
    assertRefused(read(dir.resolve("absent.yaml").toString()), "no such file");
  }

  // ------------------------------------------------------------------ paths

  @Test void a_nul_character_is_refused_with_the_argument_named()
  {
    assertRefused(read("/tmp/a\u0000b.yaml"), "path is not a usable path");
    assertRefused(write(template(), "/tmp/a\u0000b.yaml"), "path is not a usable path");
    assertRefused(convert("/tmp/a.yaml", "/tmp/a\u0000b.yaml"), "dest_path is not a usable path");
  }

  @Test void the_root_directory_is_refused_as_a_file()
  {
    assertRefused(read("/"), "must name a file");
    assertRefused(write(template(), "/"), "must name a file");
    assertRefused(convert("/", "/tmp/x.yaml"), "must name a file");
    assertRefused(convert("/tmp/x.yaml", "/"), "must name a file");
  }

  /** The contract is absolute paths, not a sandbox: dot-dot segments resolve as the file system resolves them. */
  @Test void an_absolute_path_with_dot_dot_segments_is_the_path_it_names(@TempDir Path dir) throws IOException
  {
    Files.createDirectories(dir.resolve("sub"));
    McpSchema.CallToolResult written = write(template(), dir + "/sub/../study.yaml");
    assertFalse(written.isError(), textOf(written));
    assertTrue(Files.readString(dir.resolve("study.yaml")).contains("type: template"));
    assertRefused(read("relative/../study.yaml"), "absolute");
  }

  @Test void a_parent_that_is_a_file_is_reported(@TempDir Path dir) throws IOException
  {
    Path file = Files.writeString(dir.resolve("plain"), "x");
    assertRefused(write(template(), file.resolve("child.yaml").toString()), "not a directory");
  }

  // ------------------------------------------------------------------ writing

  @Test void a_write_replaces_the_target_and_leaves_no_temporary_file(@TempDir Path dir) throws IOException
  {
    Path target = Files.writeString(dir.resolve("study.yaml"), "old content");
    McpSchema.CallToolResult written = write(template(), target.toString());
    assertFalse(written.isError(), textOf(written));
    assertTrue(Files.readString(target).contains("type: template"));
    try (Stream<Path> files = Files.list(dir)) {
      assertEquals(List.of(target), files.toList());
    }
  }

  @Test void a_refused_artifact_leaves_the_target_untouched(@TempDir Path dir) throws IOException
  {
    Path target = Files.writeString(dir.resolve("study.yaml"), "old content");
    assertTrue(write("type: template\nname: [unclosed", target.toString()).isError());
    assertEquals("old content", Files.readString(target));
    try (Stream<Path> files = Files.list(dir)) {
      assertEquals(List.of(target), files.toList());
    }
  }

  @Test void a_replaced_file_keeps_its_permissions(@TempDir Path dir) throws IOException
  {
    assumeTrue(posix());
    Path target = Files.writeString(dir.resolve("study.yaml"), "old content");
    Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("rw-r-----"));
    assertFalse(write(template(), target.toString()).isError());
    assertEquals("rw-r-----", PosixFilePermissions.toString(Files.getPosixFilePermissions(target)));
  }

  @Test void a_symbolic_link_is_written_through_and_survives(@TempDir Path dir) throws IOException
  {
    Path real = Files.writeString(dir.resolve("real.yaml"), "old content");
    Path link = Files.createSymbolicLink(dir.resolve("link.yaml"), Path.of("real.yaml"));
    assertFalse(write(template(), link.toString()).isError());
    assertTrue(Files.isSymbolicLink(link), "the link must remain a link");
    assertTrue(Files.readString(real).contains("type: template"), "the file the link names must be written");
  }

  @Test void a_dangling_symbolic_link_creates_the_file_it_names(@TempDir Path dir) throws IOException
  {
    Path link = Files.createSymbolicLink(dir.resolve("link.yaml"), dir.resolve("made/real.yaml"));
    assertFalse(write(template(), link.toString()).isError());
    assertTrue(Files.isSymbolicLink(link));
    assertTrue(Files.readString(dir.resolve("made/real.yaml")).contains("type: template"));
  }

  @Test void a_symbolic_link_cycle_is_refused(@TempDir Path dir) throws IOException
  {
    Path a = dir.resolve("a.yaml");
    Path b = dir.resolve("b.yaml");
    Files.createSymbolicLink(a, b);
    Files.createSymbolicLink(b, a);
    assertRefused(write(template(), a.toString()), "symbolic links");
  }

  @Test void a_file_converts_onto_itself(@TempDir Path dir) throws IOException
  {
    Path file = dir.resolve("study.json");
    McpSchema.CallToolResult json = RenderSchemaArtifactTool.handler(null, ToolCalls.request(
        "render_schema_artifact", Map.of("schema_artifact", template(), "format", "json")));
    Files.writeString(file, textOf(json));
    McpSchema.CallToolResult converted = ConvertArtifactFileTool.handler(null, ToolCalls.request(
        "convert_artifact_file", Map.of("source_path", file.toString(), "dest_path", file.toString(),
            "format", "yaml")));
    assertFalse(converted.isError(), textOf(converted));
    assertTrue(Files.readString(file).contains("type: template"), Files.readString(file));
  }

  // ------------------------------------------------------------------ inline size

  @Test void inline_yaml_over_the_parser_limit_is_refused_before_parsing()
  {
    String yaml = "type: template\nname: X\ndescription: \"" + "x".repeat(ArtifactExchange.YAML_CODE_POINT_LIMIT) + "\"\n";
    McpSchema.CallToolResult result = assertTimeoutPreemptively(Duration.ofSeconds(2), () ->
        RenderSchemaArtifactTool.handler(null, ToolCalls.request("render_schema_artifact",
            Map.of("schema_artifact", yaml))));
    assertRefused(result, String.valueOf(ArtifactExchange.YAML_CODE_POINT_LIMIT));
  }

  @Test void inline_json_over_the_cap_is_refused()
  {
    String json = "{\"description\":\"" + "x".repeat(ArtifactExchange.MAX_JSON_CHARS) + "\"}";
    McpSchema.CallToolResult result = ValidateSchemaArtifactTool.handler(null,
        ToolCalls.request("validate_schema_artifact", Map.of("artifact", json)));
    assertRefused(result, String.valueOf(ArtifactExchange.MAX_JSON_CHARS));
  }

  /** The caps sit far above real artifacts: a template with a two-million-character description still reads. */
  @Test void a_large_legitimate_artifact_is_accepted()
  {
    String yaml = template().replaceFirst("(?m)^name: .*$", "$0\ndescription: \"" + "y".repeat(2_000_000) + "\"");
    McpSchema.CallToolResult result = RenderSchemaArtifactTool.handler(null, ToolCalls.request(
        "render_schema_artifact", Map.of("schema_artifact", yaml, "format", "json")));
    assertFalse(result.isError(), textOf(result).substring(0, Math.min(500, textOf(result).length())));
  }

  private static String textOf(McpSchema.CallToolResult result)
  {
    return ((McpSchema.TextContent) result.content().get(0)).text();
  }
}
