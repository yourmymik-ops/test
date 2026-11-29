package local.aura.qa;

import static java.nio.file.StandardCopyOption.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/**
 * All persisted QA data lives beneath one user-selected directory. Only one process owns it at a
 * time.
 */
final class LocalStore implements Closeable {
  final Path root;
  final Model.State state;
  private final ObjectMapper json;
  private final FileChannel lockChannel;
  private final FileLock lock;

  LocalStore(Path path, ObjectMapper json) throws IOException {
    root = Files.createDirectories(path).toRealPath();
    this.json = json;
    lockChannel =
        FileChannel.open(
            root.resolve(".aura.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
    try {
      lock = lockChannel.tryLock();
      if (lock == null)
        throw new IOException("Another AURA instance is already using this data folder.");
      Path db = root.resolve(".aura-state.json");
      state = Files.exists(db) ? json.readValue(db.toFile(), Model.State.class) : new Model.State();
      if (state.schema != 1)
        throw new IOException(
            "Unknown state format. Preserve the data folder and check the AURA version.");
    } catch (RuntimeException | IOException e) {
      lockChannel.close();
      throw e;
    }
  }

  void save() throws IOException {
    Path temp = Files.createTempFile(root, ".aura-state-", ".tmp");
    try {
      json.writerWithDefaultPrettyPrinter().writeValue(temp.toFile(), state);
      try (var ch = FileChannel.open(temp, StandardOpenOption.WRITE)) {
        ch.force(true);
      }
      try {
        Files.move(temp, root.resolve(".aura-state.json"), ATOMIC_MOVE, REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temp, root.resolve(".aura-state.json"), REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  Path file(String relative) throws IOException {
    Path result = root.resolve(relative).normalize();
    if (!result.startsWith(root)) throw new IOException("Invalid evidence path");
    for (Path p = result; p != null && !p.equals(root); p = p.getParent())
      if (Files.isSymbolicLink(p))
        throw new IOException("A symbolic link is present in an evidence path.");
    return result;
  }

  static String folder(String sprint, String key) throws IOException {
    if (key == null || !key.matches("[A-Z][A-Z0-9_]*-[1-9][0-9]*"))
      throw new IOException("Invalid Jira issue key.");
    if (sprint == null || sprint.isBlank())
      throw new IOException(
          "The issue has no unambiguous sprint. Check its Jira sprint assignment.");
    String name = sprint.strip();
    if (name.matches("[0-9]+")) name = "Sprint " + name;
    if (name.length() > 90
        || name.matches(".*[<>:\"/\\\\|?*\\p{Cntrl}].*")
        || name.endsWith(".")
        || name.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(?:\\..*)?"))
      name =
          "Sprint-"
              + UUID.nameUUIDFromBytes(sprint.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    return name + "/" + key;
  }

  static String digest(Path path) throws IOException {
    try (InputStream in = Files.newInputStream(path)) {
      var hash = MessageDigest.getInstance("SHA-256");
      byte[] buffer = new byte[8192];
      int n;
      while ((n = in.read(buffer)) >= 0) hash.update(buffer, 0, n);
      return HexFormat.of().formatHex(hash.digest());
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  @Override
  public void close() throws IOException {
    try {
      lock.release();
    } finally {
      lockChannel.close();
    }
  }
}
