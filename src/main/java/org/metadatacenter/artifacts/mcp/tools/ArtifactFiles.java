package org.metadatacenter.artifacts.mcp.tools;

import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.SecureRandom;

/**
 * Filesystem helpers for the artifact file tools ({@code read_artifact_file}, {@code
 * write_artifact_file}, {@code convert_artifact_file}). Paths must be absolute — a localhost MCP's
 * working directory is rarely what a user expects, so a relative path would resolve somewhere
 * surprising. Any absolute path the user can reach is allowed. The server runs as the user, on the
 * user's machine, and confining it to a directory is not part of its contract. Reads and writes are
 * UTF-8.
 */
final class ArtifactFiles
{
  /**
   * The largest file the tools read. The largest artifact in production is under 1 MB as JSON, so
   * the cap leaves ample room, while keeping a device such as {@code /dev/zero}, a disk image or an
   * archive from being read into memory.
   */
  static final int MAX_FILE_BYTES = 32 * 1024 * 1024;

  /** Most operating systems give up on a chain of symbolic links at about this length. */
  private static final int MAX_LINK_HOPS = 40;

  private static final SecureRandom RANDOM = new SecureRandom();

  private ArtifactFiles() {}

  /**
   * Resolve a required absolute path argument.
   *
   * @throws IllegalArgumentException if blank, not a path, not absolute, or the root directory
   */
  static Path requireAbsolute(@Nullable String value, String argName)
  {
    if (value == null || value.isBlank())
      throw new IllegalArgumentException(argName + " is required and must not be blank");
    Path path;
    try {
      path = Path.of(value);
    } catch (InvalidPathException e) {
      throw new IllegalArgumentException(argName + " is not a usable path: " + e.getReason());
    }
    if (!path.isAbsolute())
      throw new IllegalArgumentException(
          argName + " must be an absolute path (got '" + value + "')");
    if (path.getFileName() == null)
      throw new IllegalArgumentException(argName + " must name a file, not the root directory");
    return path;
  }

  /**
   * Read a file's text. A missing path, a directory, anything other than a regular file (a device,
   * a pipe, a socket), a file over {@link #MAX_FILE_BYTES} and text that is not UTF-8 are refused
   * with a message that says which.
   */
  static String read(Path path) throws IOException
  {
    if (!Files.exists(path))
      throw new IOException("no such file");
    if (Files.isDirectory(path))
      throw new IOException("it is a directory, not a file");
    if (!Files.isRegularFile(path))
      throw new IOException("it is not a regular file");
    if (Files.size(path) > MAX_FILE_BYTES)
      throw tooLarge(Files.size(path));
    byte[] bytes;
    // The size is checked again on the bytes read, because the file can grow after it was measured.
    try (InputStream in = Files.newInputStream(path)) {
      bytes = in.readNBytes(MAX_FILE_BYTES + 1);
    }
    if (bytes.length > MAX_FILE_BYTES)
      throw tooLarge(bytes.length);
    try {
      return StandardCharsets.UTF_8.newDecoder()
          .onMalformedInput(CodingErrorAction.REPORT)
          .onUnmappableCharacter(CodingErrorAction.REPORT)
          .decode(ByteBuffer.wrap(bytes)).toString();
    } catch (CharacterCodingException e) {
      throw new IOException("it is not UTF-8 text");
    }
  }

  private static IOException tooLarge(long bytes)
  {
    return new IOException("it is " + bytes + " bytes, more than the " + MAX_FILE_BYTES
        + " bytes an artifact file may have");
  }

  /**
   * Write text to a file (UTF-8), creating parent directories and replacing any existing file.
   *
   * <p>The text goes to a new file beside the target first, which then replaces the target in one
   * rename, so a write that fails part way leaves the target as it was rather than truncated. A
   * symbolic link is followed, as an in-place write would follow it, so the link keeps pointing at
   * the file it names. A replaced file keeps its permissions. A directory, a device or a pipe at the
   * path is refused rather than replaced.
   *
   * @return the number of bytes written
   */
  static long write(Path path, String content) throws IOException
  {
    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
    Path target = followLinks(path);
    if (Files.isDirectory(target))
      throw new IOException("it is a directory, not a file");
    boolean replacing = Files.exists(target);
    if (replacing && !Files.isRegularFile(target))
      throw new IOException("it exists and is not a regular file");
    Path parent = target.toAbsolutePath().getParent();
    if (parent == null)
      throw new IOException("it is the root directory, not a file");
    Files.createDirectories(parent);
    Path temp = parent.resolve(".cedar-artifact-" + Long.toUnsignedString(RANDOM.nextLong(), 36) + ".tmp");
    try {
      try (OutputStream out = Files.newOutputStream(temp, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
        out.write(bytes);
      }
      if (replacing)
        keepPermissions(target, temp);
      try {
        Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(temp);
    }
    return bytes.length;
  }

  /** The file a chain of symbolic links ends at, which need not exist yet. */
  private static Path followLinks(Path path) throws IOException
  {
    Path target = path;
    for (int hops = 0; Files.isSymbolicLink(target); hops++) {
      if (hops == MAX_LINK_HOPS)
        throw new IOException("it is a chain of more than " + MAX_LINK_HOPS + " symbolic links");
      target = target.resolveSibling(Files.readSymbolicLink(target));
    }
    return target;
  }

  private static void keepPermissions(Path from, Path to)
  {
    try {
      Files.setPosixFilePermissions(to, Files.getPosixFilePermissions(from));
    } catch (UnsupportedOperationException | IOException e) {
      // A file system without POSIX permissions gives the new file its default ones.
    }
  }

  /**
   * A short account of why a file operation failed, for a tool's error message. A file system
   * exception's own message repeats the path, and a parent that is a file surfaces as the
   * parent "already existing", so both are restated.
   */
  static String describe(IOException e)
  {
    if (e instanceof NoSuchFileException)
      return "no such file or directory";
    if (e instanceof AccessDeniedException)
      return "permission denied";
    if (e instanceof FileAlreadyExistsException || e instanceof NotDirectoryException)
      return "a parent of the path is not a directory";
    if (e instanceof FileSystemException fs && fs.getReason() != null)
      return fs.getReason();
    return e.getMessage() == null ? "an input or output error" : e.getMessage();
  }

  /**
   * Whether to render YAML (vs JSON), from an explicit {@code format} argument or, when absent,
   * the path's extension ({@code .json} → JSON; anything else → YAML, the default).
   *
   * @throws IllegalArgumentException if an explicit format is neither yaml/yml nor json
   */
  static boolean wantsYaml(@Nullable String formatArg, Path path)
  {
    if (formatArg != null && !formatArg.isBlank()) {
      String format = formatArg.trim().toLowerCase();
      if (format.equals("yaml") || format.equals("yml"))
        return true;
      if (format.equals("json"))
        return false;
      throw new IllegalArgumentException("format must be 'yaml' or 'json' (got '" + formatArg + "')");
    }
    Path name = path.getFileName();
    return name == null || !name.toString().toLowerCase().endsWith(".json");
  }

  /** The optional {@code compact} flag (YAML only), defaulting to false (expanded, lossless). */
  static boolean compactFlag(@Nullable Object raw)
  {
    if (raw == null)
      return false;
    if (raw instanceof Boolean b)
      return b;
    throw new IllegalArgumentException("compact must be a boolean (got " + ArtifactExchange.jsonType(raw) + ")");
  }

  /**
   * Reject {@code compact: true} paired with JSON output. Compaction drops nested artifact identity
   * and provenance to produce the lean, read-only YAML form — there is no analogous compact JSON, so the combination is a
   * mistake rather than a silent no-op.
   */
  static void requireCompactCompatibleWith(boolean asYaml, boolean compact)
  {
    if (compact && !asYaml)
      throw new IllegalArgumentException(
          "compact applies only to YAML output; drop it or use format: yaml");
  }
}
