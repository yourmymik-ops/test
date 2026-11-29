package local.aura.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

final class PushWatcher implements AutoCloseable {
  record Watch(String storyKey, String repository, String remote, String branch) {}

  record Mark(String commit, long sequence) {}

  interface Reader {
    String tip(Watch watch) throws IOException, InterruptedException;
  }

  interface Receiver {
    void accept(String key, String delivery) throws IOException;
  }

  private final ObjectMapper json;
  private final Path config, marks;
  private final Reader reader;
  private final Receiver receiver;
  private volatile Map<String, Object> status = Map.of("enabled", false, "state", "Disabled");
  private final ScheduledExecutorService executor =
      Executors.newSingleThreadScheduledExecutor(
          r -> {
            Thread t = new Thread(r, "sanjaya-deployment-branches");
            t.setDaemon(true);
            return t;
          });

  PushWatcher(Path dir, ObjectMapper json, Receiver receiver) {
    this(dir, json, receiver, PushWatcher::remoteTip);
  }

  PushWatcher(Path dir, ObjectMapper json, Receiver receiver, Reader reader) {
    this.config = dir.resolve("push-watches.json");
    this.marks = dir.resolve(".git-watch");
    this.receiver = receiver;
    this.reader = reader;
    this.json = json;
  }

  void start() {
    executor.scheduleWithFixedDelay(this::poll, 0, 60, TimeUnit.SECONDS);
  }

  Map<String, Object> status() {
    return status;
  }

  void poll() {
    if (!Files.exists(config)) {
      status = Map.of("enabled", false, "state", "Disabled");
      return;
    }
    try {
      var watches = json.readValue(config.toFile(), Watch[].class);
      Files.createDirectories(marks);
      int pending = 0;
      String first = "";
      for (Watch w : watches) {
        try {
          check(w);
        } catch (IOException | RuntimeException e) {
          pending++;
          if (first.isEmpty())
            first =
                (w == null ? "Branch" : w.storyKey())
                    + " — "
                    + (e instanceof IOException
                        ? e.getMessage()
                        : "Check the story and branch configuration.");
        }
      }
      status =
          Map.of(
              "enabled",
              true,
              "state",
              pending == 0 ? "Watching" : "Retry scheduled",
              "watches",
              watches.length,
              "message",
              first);
    } catch (InterruptedException stop) {
      Thread.currentThread().interrupt();
    } catch (Exception invalid) {
      status =
          Map.of(
              "enabled",
              true,
              "state",
              "Needs attention",
              "message",
              "Check push-watches.json and the local data folder.");
    }
  }

  private void check(Watch w) throws IOException, InterruptedException {
    if (w == null
        || w.storyKey() == null
        || !w.storyKey().matches("[A-Z][A-Z0-9_]*-[1-9][0-9]*")
        || w.repository() == null
        || !Path.of(w.repository()).isAbsolute()
        || w.remote() == null
        || !w.remote().matches("[A-Za-z0-9][A-Za-z0-9._-]*")
        || w.branch() == null
        || !w.branch().matches("[A-Za-z0-9][A-Za-z0-9_./-]{0,230}")
        || w.branch().contains(".."))
      throw new IOException("Check story key, absolute local clone path, remote name and branch.");
    String identity = UUID.nameUUIDFromBytes(json.writeValueAsBytes(w)).toString();
    Path mark = marks.resolve(identity + ".json");
    String tip = reader.tip(w);
    if (!tip.matches("(?:[a-f0-9]{40}|[a-f0-9]{64})"))
      throw new IOException("The branch did not return a commit ID.");
    Mark previous = Files.exists(mark) ? json.readValue(mark.toFile(), Mark.class) : null;
    if (previous != null && tip.equals(previous.commit())) return;
    long seq = previous == null ? 0 : previous.sequence() + 1;
    if (previous != null) receiver.accept(w.storyKey(), "git-" + identity + "-" + seq + "-" + tip);
    Path tmp = Files.createTempFile(marks, ".mark-", ".tmp");
    try {
      json.writeValue(tmp.toFile(), new Mark(tip, seq));
      try {
        Files.move(tmp, mark, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(tmp, mark, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  static String remoteTip(Watch w) throws IOException, InterruptedException {
    String ref = "refs/heads/" + w.branch();
    var pb =
        new ProcessBuilder(
            "git", "-C", w.repository(), "ls-remote", "--exit-code", "--heads", w.remote(), ref);
    pb.environment().put("GIT_TERMINAL_PROMPT", "0");
    pb.environment().put("GCM_INTERACTIVE", "Never");
    pb.redirectError(ProcessBuilder.Redirect.DISCARD);
    Process process = pb.start();
    try {
      process.getOutputStream().close();
      if (!process.waitFor(25, TimeUnit.SECONDS))
        throw new IOException("Git timed out. The next check will retry.");
      if (process.exitValue() != 0)
        throw new IOException(
            "Git could not read the deployment branch. Check connectivity and the clone's remote"
                + " access.");
      String line =
          new String(process.getInputStream().readNBytes(2048), StandardCharsets.UTF_8).strip();
      String[] fields = line.split("\\s+");
      if (fields.length != 2 || !ref.equals(fields[1]))
        throw new IOException("The configured branch was not found.");
      return fields[0];
    } finally {
      if (process.isAlive()) {
        process.descendants().forEach(ProcessHandle::destroy);
        process.destroyForcibly();
      }
    }
  }

  public void close() {
    executor.shutdownNow();
  }
}
