package local.aura.qa;

import java.io.IOException;
import java.util.HashSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** An exploration is local background work, independent of Jira stories and the dashboard tab. */
final class ApplicationDiscovery implements AutoCloseable {
  interface Browser {
    ApplicationExplorer.Discovery explore(String url) throws IOException;
  }

  private final ApplicationMemory memory;
  private final Browser browser;
  private final ExecutorService worker;
  private final Set<String> active = new HashSet<>();
  private volatile boolean closing;

  ApplicationDiscovery(ApplicationMemory memory, Browser browser) {
    this.memory = memory;
    this.browser = browser;
    worker =
        Executors.newSingleThreadExecutor(
            r -> {
              var thread = new Thread(r, "vyuhatrace-application-explorer");
              thread.setDaemon(true);
              return thread;
            });
  }

  void resume() throws IOException {
    var unfinished =
        memory.profiles().stream().filter(p -> "Exploring".equals(p.status())).toList();
    memory.recoverInterrupted();
    for (var p : unfinished) {
      try {
        start(p.projectKey(), p.startUrl(), p.environment());
      } catch (IllegalArgumentException invalidOldUrl) {
        /* The Interrupted record remains available. */
      }
    }
  }

  synchronized String start(String project, String url, String env) throws IOException {
    if (closing) throw new IllegalStateException("The workspace is stopping.");
    String key = Objects.toString(project, "").strip().toUpperCase(Locale.ROOT);
    if (!key.matches("[A-Z][A-Z0-9_]{0,24}"))
      throw new IllegalArgumentException(
          "Enter the project prefix you will use for stories, such as APP.");
    String environment = Objects.toString(env, "").strip();
    if (environment.isEmpty()) environment = "TEST";
    if (environment.length() > 120 || environment.chars().anyMatch(Character::isISOControl))
      throw new IllegalArgumentException("Enter a short environment name.");
    String target;
    try {
      target = ApplicationExplorer.validateStart(Objects.toString(url, "").strip()).toASCIIString();
    } catch (IOException e) {
      throw new IllegalArgumentException(e.getMessage());
    }
    if (active.contains(key))
      throw new IllegalStateException("This project already has an exploration in progress.");
    String token = memory.begin(key, target, environment);
    active.add(key);
    worker.execute(() -> run(key, token, target));
    return key;
  }

  private void run(String key, String token, String target) {
    try {
      if (closing) return;
      var visit = browser.explore(target);
      if (closing) return; // On restart a fresh browser resumes this read-only exploration.
      if (visit.pages().isEmpty()) {
        memory.fail(
            key,
            token,
            visit.notes().isEmpty()
                ? "No application pages could be read."
                : String.join(" ", visit.notes()));
      } else {
        memory.finish(key, token, visit.pages(), String.join(" ", visit.notes()));
      }
    } catch (IOException | RuntimeException e) {
      if (!closing) {
        // Raw browser exception messages can contain navigation details or DOM content.
        String reason =
            "Could not complete exploration. Check the application URL, browser, and test session,"
                + " then retry.";
        if (e.getClass().equals(IOException.class)
            && e.getMessage() != null
            && !e.getMessage().contains("://")
            && e.getMessage().length() < 240
            && !e.getMessage().contains("\n")) reason = e.getMessage();
        try {
          memory.fail(key, token, reason);
        } catch (IOException persistError) {
          System.err.println("Could not save application exploration status for " + key + ".");
        }
      }
    } finally {
      synchronized (this) {
        active.remove(key);
      }
    }
  }

  @Override
  public void close() {
    synchronized (this) {
      closing = true;
      worker.shutdownNow();
    }
    try {
      worker.awaitTermination(5, TimeUnit.SECONDS);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
