package local.aura.qa;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Reads Jira Cloud board stories and ordered changelogs. The receiving queue must deduplicate
 * delivery IDs.
 */
public final class JiraPoller implements AutoCloseable {
  public record Issue(
      String key,
      String summary,
      String description,
      String acceptanceCriteria,
      String sprint,
      String developer,
      String tester) {
    public Issue {
      developer = Objects.toString(developer, "");
      tester = Objects.toString(tester, "");
    }

    public Issue(
        String key, String summary, String description, String acceptanceCriteria, String sprint) {
      this(key, summary, description, acceptanceCriteria, sprint, "", "");
    }
  }

  public record Transition(String id, String status, String occurredAt, Issue story) {}

  @FunctionalInterface
  interface PageReader {
    JsonNode get(String path) throws IOException, InterruptedException;
  }

  @FunctionalInterface
  interface SnapshotSink {
    void accept(String source, Issue issue) throws IOException;
  }

  private SnapshotSink snapshots;

  void onStory(SnapshotSink sink) {
    snapshots = sink;
  }

  private final java.util.concurrent.atomic.AtomicBoolean checking =
      new java.util.concurrent.atomic.AtomicBoolean();
  private final java.util.concurrent.atomic.AtomicBoolean checkQueued =
      new java.util.concurrent.atomic.AtomicBoolean();
  private volatile Instant lastStarted = Instant.MIN;

  private final Path dataRoot;
  private final ObjectMapper mapper;
  private final Consumer<Transition> sink;
  private final Map<String, String> env;
  private final Clock clock;
  private PageReader reader;
  private Path stateFile;
  private ObjectNode state;
  private String board;
  private String sourceId;
  private String acField;
  private String sprintField;
  private String developerField;
  private String testerField;
  private String planStatus;
  private String runStatus;
  private int interval;
  private volatile Instant retryAt = Instant.MIN;
  private ScheduledExecutorService executor;
  private volatile Map<String, ?> status;

  public JiraPoller(Path dataRoot, ObjectMapper mapper, Consumer<Transition> sink) {
    this(dataRoot, mapper, sink, System.getenv(), Clock.systemUTC(), null);
  }

  JiraPoller(
      Path dataRoot,
      ObjectMapper mapper,
      Consumer<Transition> sink,
      Map<String, String> env,
      Clock clock,
      PageReader reader) {
    this.dataRoot = dataRoot;
    this.mapper = mapper;
    this.sink = sink;
    this.env = env;
    this.clock = clock;
    this.reader = reader;
    boolean enabled = "true".equalsIgnoreCase(env.get("AURA_JIRA_ENABLED"));
    status = Map.of("enabled", enabled, "state", enabled ? "Waiting" : "Disabled");
  }

  private volatile Map<String, Map<String,String>> activeBoard;

  public Map<String, ?> status() {
    var result = new LinkedHashMap<String,Object>(status);
    var active = activeBoard;
    if (active != null) result.put("activeStories", active);
    return result;
  }

  public synchronized void start() {
    if (!Boolean.TRUE.equals(status.get("enabled")) || executor != null) return;
    try {
      configure();
      executor =
          Executors.newSingleThreadScheduledExecutor(
              r -> {
                Thread thread = new Thread(r, "aura-jira-board-reader");
                thread.setDaemon(true);
                return thread;
              });
      executor.scheduleWithFixedDelay(this::poll, 0, interval, TimeUnit.SECONDS);
    } catch (Exception e) {
      problem("Configuration error", e);
    }
  }

  void configure() throws IOException {
    String base = required("AURA_JIRA_URL").replaceAll("/+$", "");
    URI url = URI.create(base);
    if (!"https".equalsIgnoreCase(url.getScheme())
        || url.getHost() == null
        || url.getUserInfo() != null
        || url.getQuery() != null
        || url.getFragment() != null) {
      throw new IOException(
          "AURA_JIRA_URL must be the HTTPS Jira REST base without credentials or query"
              + " parameters.");
    }
    String email = required("AURA_JIRA_EMAIL");
    String token = required("AURA_JIRA_TOKEN");
    if (reader == null) reader = httpReader(base, email, token);
    board = env.getOrDefault("AURA_JIRA_BOARD_ID", "").trim();
    if (board.isEmpty()) board = resolveBoardName(required("AURA_JIRA_BOARD_NAME"));
    if (!board.matches("[1-9][0-9]*"))
      throw new IOException("AURA_JIRA_BOARD_ID must be a positive board number.");
    acField = env.getOrDefault("AURA_JIRA_AC_FIELD", "").trim();
    sprintField = env.getOrDefault("AURA_JIRA_SPRINT_FIELD", "sprint").trim();
    developerField = optionalPersonField("AURA_JIRA_DEVELOPER_FIELD");
    testerField = optionalPersonField("AURA_JIRA_TESTER_FIELD");
    planStatus = env.getOrDefault("AURA_JIRA_PLAN_STATUS", "Ready to Test").trim();
    runStatus = env.getOrDefault("AURA_JIRA_RUN_STATUS", "Ready for Beta").trim();
    if (planStatus.isEmpty() || runStatus.isEmpty() || planStatus.equalsIgnoreCase(runStatus)) {
      throw new IOException("The two Jira trigger status names must be distinct and nonempty.");
    }
    if ((!acField.isEmpty() && !acField.matches("customfield_[0-9]+"))
        || !sprintField.matches("sprint|customfield_[0-9]+")) {
      throw new IOException("Check the configured Jira sprint and acceptance-criteria field IDs.");
    }
    try {
      interval = Integer.parseInt(env.getOrDefault("AURA_JIRA_POLL_SECONDS", "60"));
    } catch (NumberFormatException e) {
      throw new IOException("AURA_JIRA_POLL_SECONDS must be a number of seconds.");
    }
    if (interval < 10 || interval > 86400)
      throw new IOException("Choose a Jira poll interval from 10 to 86400 seconds.");
    sourceId =
        UUID.nameUUIDFromBytes((base + "/board/" + board).getBytes(StandardCharsets.UTF_8))
            .toString();
    stateFile = dataRoot.resolve(".jira").resolve(sourceId + ".json");
    if (Files.exists(stateFile)) {
      JsonNode existing = mapper.readTree(stateFile.toFile());
      if (existing == null
          || !existing.isObject()
          || !existing.path("issues").isObject()
          || existing.path("version").asInt() != 1)
        throw new IOException("The Jira checkpoint format is invalid.");
      state = (ObjectNode) existing;
      Instant.parse(state.required("watchFrom").asText());
    } else {
      String from = env.getOrDefault("AURA_JIRA_START_AT", clock.instant().toString());
      state =
          mapper
              .createObjectNode()
              .put("version", 1)
              .put("watchFrom", Instant.parse(from).toString());
      state.putObject("issues");
      saveState();
    }
  }

  private String required(String name) throws IOException {
    String value = env.get(name);
    if (value == null || value.isBlank()) throw new IOException("Missing " + name);
    return value.trim();
  }

  private String optionalPersonField(String name) throws IOException {
    String field = env.getOrDefault(name, "").trim();
    if (!field.isEmpty() && !field.matches("assignee|customfield_[0-9]+")) {
      throw new IOException(name + " must be assignee or a customfield_<number> ID.");
    }
    return field;
  }

  private String resolveBoardName(String name) throws IOException {
    Set<String> matches = new LinkedHashSet<>();
    int start = 0;
    try {
      while (true) {
        var page = reader.get("/rest/agile/1.0/board?name=" + encode(name) + "&startAt=" + start);
        var rows = array(page, "values");
        for (var row : rows)
          if (name.equalsIgnoreCase(row.path("name").asText())) matches.add(row.path("id").asText());
        start += rows.size();
        if (page.path("isLast").asBoolean() || start >= page.path("total").asInt(Integer.MAX_VALUE)) break;
        if (rows.isEmpty()) throw new IOException("Incomplete Jira board search.");
      }
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
      throw new IOException("Jira board search interrupted.", interrupted);
    }
    if (matches.size() != 1) throw new IOException("Expected one visible board with the exact name. Check the name or enter its board number.");
    return matches.iterator().next();
  }

  private PageReader httpReader(String base, String email, String token) {
    String auth =
        Base64.getEncoder().encodeToString((email + ":" + token).getBytes(StandardCharsets.UTF_8));
    HttpClient client =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();
    return path -> {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create(base + path))
              .timeout(Duration.ofSeconds(30))
              .header("Authorization", "Basic " + auth)
              .header("Accept", "application/json")
              .GET()
              .build();
      HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
      if (response.statusCode() == 401) throw new IOException("Jira authentication failed. Replace the local API token and restart to resume from the saved checkpoint.");
      if (response.statusCode() == 429 || response.statusCode() == 503) {
        long delay =
            response
                .headers()
                .firstValue("Retry-After")
                .filter(s -> s.matches("[0-9]{1,9}"))
                .map(Long::parseLong)
                .orElse((long) interval);
        retryAt = clock.instant().plusSeconds(Math.max(delay, interval));
        throw new RateLimited(
            "Jira returned " + response.statusCode() + ". Retry scheduled after " + retryAt);
      }
      if (response.statusCode() != 200)
        throw new IOException("Jira read returned HTTP " + response.statusCode());
      return mapper.readTree(response.body());
    };
  }

  private static final class RateLimited extends IOException {
    RateLimited(String message) {
      super(message);
    }
  }

  private void problem(String phase, Exception error) {
    // HTTP errors never contain response bodies, credentials, or request headers.
    String detail =
        error instanceof IOException io ? safeDetail(io) : error.getClass().getSimpleName();
    status =
        Map.of(
            "enabled",
            true,
            "state",
            phase,
            "message",
            String.valueOf(detail),
            "checkedAt",
            clock.instant().toString());
  }

  void poll() {
    if (retryAt.isAfter(clock.instant()) || !checking.compareAndSet(false, true)) return;
    lastStarted = clock.instant();
    try {
      readBoard();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
    } catch (Exception e) {
      problem("Poll failed", e);
    } finally {
      checking.set(false);
    }
  }

  synchronized boolean checkNow() {
    if (!Boolean.TRUE.equals(status.get("enabled")))
      throw new IllegalStateException("Jira is disabled in this workspace.");
    if (executor == null) start();
    if (executor == null) throw new IllegalStateException(String.valueOf(status.get("message")));
    if (checking.get()
        || retryAt.isAfter(clock.instant())
        || lastStarted.plusSeconds(2).isAfter(clock.instant())
        || !checkQueued.compareAndSet(false, true)) return false;
    executor.execute(
        () -> {
          try {
            if (!lastStarted.plusSeconds(2).isAfter(clock.instant())) poll();
          } finally {
            checkQueued.set(false);
          }
        });
    return true;
  }

  private void readBoard() throws IOException, InterruptedException {
    String pageToken = "";
    Set<String> tokens = new HashSet<>();
    var activeRows = new LinkedHashMap<String, Map<String,String>>();
    int checked = 0;
    int blocked = 0;
    String firstProblem = "";
    Set<String> fields =
        new LinkedHashSet<>(List.of("summary", "description", "comment", "updated", "status", "issuetype", sprintField));
    fields.addAll(List.of(acField, developerField, testerField));
    fields.remove("");
    String query =
        "/rest/software/1.0/board/"
            + board
            + "/issue?maxResults=100&jql="
            + encode("issuetype in (Story, Bug) ORDER BY key ASC")
            + "&fields="
            + encode(String.join(",", fields));
    Instant watchFrom = Instant.parse(state.path("watchFrom").asText());
    do {
      JsonNode page =
          reader.get(query + (pageToken.isEmpty() ? "" : "&nextPageToken=" + encode(pageToken)));
      JsonNode issues = array(page, "issues");
      for (JsonNode issue : issues) {
        checked++;
        try {
          syncComments(issue);
          if (snapshots != null) {
            JsonNode fieldsNode = issue.path("fields");
            String active = null;
            try {
              active = activeSprint(fieldsNode.path(sprintField));
            } catch (IOException noActiveSprint) {
              /* Backlog items remain outside the local sprint picker. */
            }
            if (active != null) {
              snapshots.accept(sourceId, snapshot(issue, fieldsNode, active));
              String name = fieldsNode.path("status").path("name").asText("");
              String lane = name.equalsIgnoreCase(planStatus) ? "Test" : name.equalsIgnoreCase(runStatus) ? "Beta" : "Other";
              activeRows.put(issue.path("key").asText(), Map.of("status", name, "lane", lane,"type",fieldsNode.path("issuetype").path("name").asText("Story")));
            }
          }
          readIssue(issue, watchFrom);
        } catch (RateLimited limit) {
          throw limit;
        } catch (IOException e) {
          blocked++;
          if (firstProblem.isEmpty())
            firstProblem = issue.path("key").asText("?") + " — " + safeDetail(e);
        } catch (RuntimeException e) {
          blocked++;
          if (firstProblem.isEmpty())
            firstProblem = issue.path("key").asText("?") + " — " + e.getClass().getSimpleName();
        }
      }
      pageToken = page.path("nextPageToken").asText("");
      if (page.path("isLast").asBoolean(false)) break;
      if (pageToken.isEmpty() || !tokens.add(pageToken))
        throw new IOException("Jira board pagination did not advance.");
    } while (!Thread.currentThread().isInterrupted());
    if (Thread.currentThread().isInterrupted()) return;
    activeBoard = Map.copyOf(activeRows);
    if (checked == 0)
      firstProblem =
          "No visible Story issues. Check the board filter, status mappings, and Jira access.";
    status =
        Map.of(
            "enabled",
            true,
            "state",
            blocked == 0 ? "Watching" : "Needs attention",
            "board",
            board,
            "storiesScanned",
            checked,
            "blockedStories",
            blocked,
            "message",
            firstProblem,
            "watchFrom",
            watchFrom.toString(),
            "checkedAt",
            clock.instant().toString());
  }

  private static String safeDetail(IOException e) {
    if (e.getClass().equals(IOException.class) || e instanceof RateLimited)
      return String.valueOf(e.getMessage());
    return e.getClass().getSimpleName();
  }

  private void syncComments(JsonNode issue) throws IOException, InterruptedException {
    String key = issue.path("key").asText();
    if (!key.matches("[A-Z][A-Z0-9_]*-[1-9][0-9]*")) return;
    var page = issue.path("fields").path("comment");
    Path folder = dataRoot.resolve("application-memory").resolve(ApplicationMemory.project(key)).resolve("jira-comments");
    Path file = folder.resolve(key + ".txt");
    if (!page.has("comments")) {
      Files.deleteIfExists(file);
      return;
    }
    StringBuilder notes = new StringBuilder();
    int offset = 0;
    while (true) {
      if (page.path("startAt").asInt(0) != offset) throw new IOException("Unexpected Jira comment offset.");
      var comments = array(page, "comments");
      for (var comment : comments) {
        String body = richText(comment.path("body")).strip().replaceAll("\\s+", " ");
        if (!body.isEmpty()) notes.append(key).append(" comment ").append(comment.path("id").asText())
            .append(" — ").append(body).append('\n');
      }
      offset += comments.size();
      if (offset >= page.path("total").asInt(offset)) break;
      if (comments.isEmpty()) throw new IOException("Incomplete Jira comment page.");
      page = reader.get("/rest/api/3/issue/" + key + "/comment?maxResults=100&startAt=" + offset);
    }
    String text = notes.toString();
    if (text.isEmpty()) { Files.deleteIfExists(file); return; }
    if (Files.exists(file) && Files.readString(file).equals(text)) return;
    Files.createDirectories(folder);
    Path tmp = Files.createTempFile(folder, ".comments-", ".tmp");
    try {
      Files.writeString(tmp, text);
      Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally { Files.deleteIfExists(tmp); }
  }

  private void readIssue(JsonNode issue, Instant watchFrom)
      throws IOException, InterruptedException {
    String issueId = issue.path("id").asText();
    if (!issueId.matches("[0-9]+")) throw new IOException("Jira issue ID is missing.");
    JsonNode fields = issue.path("fields");
    String updated = fields.path("updated").asText();
    if (updated.isBlank()) throw new IOException("Missing updated field.");
    Instant modified = parseJiraTime(updated);
    if (modified.isBefore(watchFrom)) return;
    ObjectNode marks = (ObjectNode) state.path("issues");
    JsonNode previous = marks.path(issueId);
    // Recheck offsets periodically even when board search and changelog indexing briefly disagree.
    if (updated.equals(previous.path("updated").asText())
        && clock
            .instant()
            .isBefore(Instant.parse(previous.path("checkedAt").asText()).plus(Duration.ofHours(1))))
      return;
    int offset = previous.path("offset").asInt(0);
    while (true) {
      JsonNode page =
          reader.get(
              "/rest/api/3/issue/" + issueId + "/changelog?maxResults=100&startAt=" + offset);
      JsonNode changes = array(page, "values");
      if (page.path("startAt").asInt(-1) != offset)
        throw new IOException("Incorrect Jira changelog page offset.");
      for (JsonNode change : changes) {
        Instant occurred = parseJiraTime(change.path("created").asText());
        if (!occurred.isBefore(watchFrom)) dispatch(issue, fields, issueId, change, occurred);
        offset++;
      }
      if (page.path("isLast").asBoolean(false)) break;
      if (changes.isEmpty()) throw new IOException("Jira changelog pagination did not advance.");
    }
    // The sink durably accepts events before this cursor advances; a crash can only replay
    // identical delivery IDs.
    ObjectNode mark =
        mapper
            .createObjectNode()
            .put("updated", updated)
            .put("offset", offset)
            .put("checkedAt", clock.instant().toString());
    JsonNode old = marks.replace(issueId, mark);
    try {
      saveState();
    } catch (IOException e) {
      if (old == null) marks.remove(issueId);
      else marks.set(issueId, old);
      throw e;
    }
  }

  private void dispatch(
      JsonNode issue, JsonNode fields, String issueId, JsonNode change, Instant occurred)
      throws IOException {
    for (JsonNode item : array(change, "items")) {
      if (!"status".equalsIgnoreCase(item.path("fieldId").asText(item.path("field").asText())))
        continue;
      String to = item.path("toString").asText().trim();
      String statusName;
      if (to.equalsIgnoreCase(planStatus)) statusName = "Ready to Test";
      else if (to.equalsIgnoreCase(runStatus)) statusName = "Ready for Beta";
      else continue;
      if (to.equalsIgnoreCase(item.path("fromString").asText().trim())) continue;
      String id = change.path("id").asText();
      String key = issue.path("key").asText();
      if (id.isBlank() || !key.matches("[A-Za-z][A-Za-z0-9_]*-[0-9]+")) {
        throw new IOException("Missing changelog ID or invalid story key.");
      }
      String sprint = activeSprint(fields.path(sprintField));
      Issue story = snapshot(issue, fields, sprint);
      sink.accept(
          new Transition(
              sourceId + "/" + issueId + "/" + id + "/" + statusName,
              statusName,
              occurred.toString(),
              story));
    }
  }

  private Issue snapshot(JsonNode issue, JsonNode fields, String sprint) {
    return new Issue(
        issue.path("key").asText(),
        fields.path("summary").asText(),
        richText(fields.path("description")),
        acField.isEmpty() ? "" : richText(fields.path(acField)),
        sprint,
        developerField.isEmpty() ? "" : displayNames(fields.path(developerField)),
        testerField.isEmpty() ? "" : displayNames(fields.path(testerField)));
  }

  private static String displayNames(JsonNode field) {
    Set<String> names = new LinkedHashSet<>();
    Iterable<JsonNode> values = field.isArray() ? field : List.of(field);
    for (JsonNode value : values) {
      String name;
      if (value.isTextual()) name = value.textValue();
      else if ("doc".equals(value.path("type").asText())) name = richText(value);
      else name = value.path("displayName").asText("");
      if (!name.isBlank()) names.add(name.strip());
    }
    return String.join(", ", names);
  }

  static String activeSprint(JsonNode data) throws IOException {
    Set<String> names = new LinkedHashSet<>();
    Iterable<JsonNode> sprints = data.isArray() ? data : java.util.List.of(data);
    for (JsonNode sprint : sprints) {
      if ("active".equalsIgnoreCase(sprint.path("state").asText())
          && !sprint.path("name").asText().isBlank()) {
        names.add(sprint.path("name").asText().strip());
      }
    }
    if (names.size() != 1)
      throw new IOException(
          "Expected one visible active sprint. Check the sprint assignment or"
              + " AURA_JIRA_SPRINT_FIELD.");
    return names.iterator().next();
  }

  static String richText(JsonNode node) {
    if (node.isTextual()) return node.asText();
    String type = node.path("type").asText();
    if (type.equals("text")) return node.path("text").asText();
    if (type.equals("hardBreak")) return "\n";
    StringBuilder out = new StringBuilder();
    JsonNode children = node.isArray() ? node : node.path("content");
    if (children.isArray()) {
      for (JsonNode child : children) {
        if (out.length() > 0
            && Set.of("paragraph", "heading", "listItem", "bulletList", "orderedList", "tableRow")
                .contains(child.path("type").asText())) out.append('\n');
        out.append(richText(child));
      }
    }
    return out.toString();
  }

  private static Instant parseJiraTime(String value) {
    // Jira examples use an offset like +0000. ISO timestamps with a colon are also accepted.
    return OffsetDateTime.parse(value.replaceFirst("([+-][0-9]{2})([0-9]{2})$", "$1:$2"))
        .toInstant();
  }

  private static JsonNode array(JsonNode parent, String field) throws IOException {
    if (parent == null || !parent.path(field).isArray())
      throw new IOException("Missing Jira response array: " + field);
    return parent.path(field);
  }

  private static String encode(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }

  private void saveState() throws IOException {
    Files.createDirectories(stateFile.getParent());
    Path pending = Files.createTempFile(stateFile.getParent(), "checkpoint-", ".tmp");
    try {
      mapper.writeValue(pending.toFile(), state);
      try {
        Files.move(
            pending,
            stateFile,
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(pending, stateFile, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(pending);
    }
  }

  @Override
  public synchronized void close() {
    if (executor != null) executor.shutdownNow();
  }
}
