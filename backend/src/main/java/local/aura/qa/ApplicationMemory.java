package local.aura.qa;

import static local.aura.qa.ApplicationExplorer.*;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;

/**
 * Local, project and target scoped UI observations. No page body, entered values or assertion
 * values.
 */
final class ApplicationMemory {
  record Observation(
      String path,
      String storyKey,
      String runId,
      String caseId,
      String status,
      String checkedAt,
      List<String> checks,
      List<PageFact> pages) {}

  record Profile(
      String projectKey,
      String startUrl,
      String environment,
      String profileId,
      String token,
      String status,
      String detail,
      String scannedAt,
      List<PageFact> pages,
      List<Observation> observations) {
    @JsonProperty(value = "overview", access = JsonProperty.Access.READ_ONLY)
    public String overview() {
      if (pages.isEmpty()) return "No application pages have been observed yet.";
      var names =
          pages.stream()
              .map(
                  p ->
                      !p.heading().isBlank()
                          ? p.heading()
                          : !p.title().isBlank() ? p.title() : p.path())
              .distinct()
              .limit(5)
              .toList();
      var controls =
          pages.stream()
              .flatMap(p -> p.controls().stream())
              .filter(c -> !"heading".equals(c.role()))
              .map(Control::label)
              .distinct()
              .limit(5)
              .toList();
      var links =
          pages.getFirst().links().stream()
              .map(Link::label)
              .filter(s -> !s.isBlank())
              .distinct()
              .limit(4)
              .toList();
      return "Explored "
          + pages.size()
          + (pages.size() == 1 ? " page" : " pages")
          + ", including "
          + String.join(", ", names)
          + "."
          + (links.isEmpty() ? "" : " The entry page links to " + String.join(", ", links) + ".")
          + (controls.isEmpty()
              ? ""
              : " Visible controls include " + String.join(", ", controls) + ".");
    }

    boolean matches(String origin, String env) {
      return origin().equals(normalOrigin(origin))
          && environment.equalsIgnoreCase(Objects.toString(env, "").strip());
    }

    String origin() {
      return normalOrigin(startUrl);
    }
  }

  private final Path directory;
  private final ObjectMapper json;
  private final Map<String, Profile> profiles = new TreeMap<>();

  ApplicationMemory(Path root, ObjectMapper mapper) throws IOException {
    json = mapper;
    directory = root.resolve("application-memory");
    if (!Files.isDirectory(directory)) return;
    try (var files = Files.newDirectoryStream(directory, "*.json")) {
      for (Path file : files) {
        String base = file.getFileName().toString();
        if (!base.matches("[A-Z][A-Z0-9_]{0,39}\\.json")) continue;
        Profile profile = json.readValue(file.toFile(), Profile.class);
        if (!base.equals(profile.projectKey() + ".json")
            || profile.pages() == null
            || profile.observations() == null)
          throw new IOException("Invalid application profile in " + base);
        profiles.put(profile.projectKey(), profile);
      }
    }
  }

  private static String normalOrigin(String url) {
    try {
      URI uri = URI.create(Objects.toString(url, ""));
      if (uri.getHost() == null || uri.getUserInfo() != null) return "";
      int port = uri.getPort();
      String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
      return scheme
          + "://"
          + uri.getHost().toLowerCase(Locale.ROOT)
          + ((port < 0
                  || (scheme.equals("https") && port == 443)
                  || (scheme.equals("http") && port == 80))
              ? ""
              : ":" + port);
    } catch (IllegalArgumentException invalid) {
      return "";
    }
  }

  static String key(String value) {
    String key = Objects.toString(value, "").strip().toUpperCase(Locale.ROOT);
    if (!key.matches("[A-Z][A-Z0-9_]{0,39}"))
      throw new IllegalArgumentException("Enter a project key such as APP.");
    return key;
  }

  static String project(String story) {
    return Objects.toString(story, "").split("-", 2)[0];
  }

  synchronized List<Profile> profiles() {
    return List.copyOf(profiles.values());
  }

  synchronized Profile profile(String key) {
    return profiles.get(Objects.toString(key, "").strip().toUpperCase(Locale.ROOT));
  }

  synchronized String begin(String key, String startUrl, String env) throws IOException {
    key = key(key);
    String url = ApplicationExplorer.validateStart(Objects.toString(startUrl, "")).toString();
    String environment = Objects.toString(env, "").strip();
    if (environment.isEmpty()
        || environment.length() > 120
        || environment.chars().anyMatch(Character::isISOControl))
      throw new IllegalArgumentException("Enter the environment name, such as TEST.");
    Profile prior = profile(key);
    boolean same =
        prior != null
            && prior.startUrl().equals(url)
            && prior.environment().equalsIgnoreCase(environment);
    if (prior != null && !same)
      write(directory.resolve("archive").resolve(key).resolve(prior.profileId() + ".json"), prior);
    String token = UUID.randomUUID().toString();
    persist(
        new Profile(
            key,
            url,
            environment,
            same ? prior.profileId() : UUID.randomUUID().toString(),
            token,
            "Exploring",
            "Reading visible pages.",
            same ? prior.scannedAt() : "",
            same ? prior.pages() : List.of(),
            same ? prior.observations() : List.of()));
    return token;
  }

  synchronized boolean finish(String key, String token, List<PageFact> pages, String detail)
      throws IOException {
    var p = profile(key);
    if (!current(p, token)) return false;
    if (pages == null || pages.isEmpty())
      return fail(key, token, "No eligible application page was observed.");
    persist(
        new Profile(
            p.projectKey(),
            p.startUrl(),
            p.environment(),
            p.profileId(),
            p.token(),
            "Ready",
            safeDetail(detail),
            Instant.now().toString(),
            List.copyOf(pages),
            p.observations()));
    return true;
  }

  synchronized boolean fail(String key, String token, String detail) throws IOException {
    var p = profile(key);
    if (!current(p, token)) return false;
    changeStatus(p, "Failed", safeDetail(detail));
    return true;
  }

  synchronized void recoverInterrupted() throws IOException {
    for (var p : List.copyOf(profiles.values()))
      if ("Exploring".equals(p.status()))
        changeStatus(
            p,
            "Interrupted",
            "The workspace closed during exploration. Explore again to update the map.");
  }

  private void changeStatus(Profile p, String status, String detail) throws IOException {
    persist(
        new Profile(
            p.projectKey(),
            p.startUrl(),
            p.environment(),
            p.profileId(),
            p.token(),
            status,
            detail,
            p.scannedAt(),
            p.pages(),
            p.observations()));
  }

  private static boolean current(Profile p, String token) {
    return p != null && "Exploring".equals(p.status()) && p.token().equals(token);
  }

  private static String safeDetail(String text) {
    String msg = Objects.toString(text, "").strip();
    if (msg.contains("://")
        || msg.contains("?")
        || msg.contains("@")
        || msg.contains("\n")
        || msg.contains("\r"))
      return "See the local browser setup and check that the application can be opened.";
    return msg.substring(0, Math.min(400, msg.length()));
  }

  private void persist(Profile p) throws IOException {
    write(directory.resolve(p.projectKey() + ".json"), p);
    profiles.put(p.projectKey(), p);
  }

  private void write(Path file, Profile p) throws IOException {
    Files.createDirectories(file.getParent());
    Path tmp = Files.createTempFile(file.getParent(), ".app-map-", ".tmp");
    try {
      json.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), p);
      try {
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException unsupported) {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  synchronized void learn(
      String profileId,
      String story,
      String run,
      String caseId,
      String origin,
      String env,
      BrowserChecks.Outcome outcome,
      String at)
      throws IOException {
    if (profileId == null || outcome.visits().isEmpty()) return;
    var p = profile(project(story));
    if (p == null || !p.profileId().equals(profileId) || !p.matches(origin, env)) return;
    var history = new ArrayList<>(p.observations());
    if (history.stream()
        .anyMatch(
            o -> o.storyKey().equals(story) && o.runId().equals(run) && o.caseId().equals(caseId)))
      return;
    // The durable run already has full evidence. Keep the newest field and page observations
    // bounded.
    for (var visit : outcome.visits())
      history.add(
          new Observation(
              visit.page().path(),
              story,
              run,
              caseId,
              outcome.status(),
              at,
              visit.checks(),
              List.of(visit.page())));
    if (history.size() > 240)
      history = new ArrayList<>(history.subList(history.size() - 240, history.size()));
    persist(
        new Profile(
            p.projectKey(),
            p.startUrl(),
            p.environment(),
            p.profileId(),
            p.token(),
            p.status(),
            p.detail(),
            p.scannedAt(),
            p.pages(),
            List.copyOf(history)));
  }
}
