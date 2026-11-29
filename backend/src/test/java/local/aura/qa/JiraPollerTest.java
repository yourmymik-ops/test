package local.aura.qa;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JiraPollerTest {
  @TempDir Path temp;
  final ObjectMapper json = new ObjectMapper();
  final Clock clock = Clock.fixed(Instant.parse("2026-01-10T12:00:00Z"), ZoneOffset.UTC);
  final Map<String, String> env =
      Map.of(
          "AURA_JIRA_ENABLED",
          "true",
          "AURA_JIRA_URL",
          "https://test.invalid",
          "AURA_JIRA_EMAIL",
          "qa@example.invalid",
          "AURA_JIRA_TOKEN",
          "TEST-ONLY",
          "AURA_JIRA_BOARD_ID",
          "4",
          "AURA_JIRA_AC_FIELD",
          "customfield_12345",
          "AURA_JIRA_START_AT",
          "2026-01-01T00:00:00Z");
  final JsonNode sprint = json.createObjectNode().put("name", "Sprint 90").put("state", "active");

  private ObjectNode issue(int id, String updated) {
    ObjectNode issue =
        json.createObjectNode().put("key", "APP-" + id).put("id", String.valueOf(id));
    ObjectNode fields =
        issue.putObject("fields").put("updated", updated).put("summary", "Save task order");
    fields.put("description", "A scoped change").set("sprint", sprint.deepCopy());
    fields.set("customfield_12345", json.createObjectNode().put("type", "doc"));
    ObjectNode paragraph =
        ((ObjectNode) fields.get("customfield_12345"))
            .putArray("content")
            .addObject()
            .put("type", "paragraph");
    paragraph.putArray("content").addObject().put("type", "text").put("text", "Order persists");
    return issue;
  }

  private ObjectNode change(String id, String date, String from, String to) {
    ObjectNode h = json.createObjectNode().put("id", id).put("created", date);
    h.putArray("items")
        .addObject()
        .put("fieldId", "status")
        .put("fromString", from)
        .put("toString", to);
    return h;
  }

  private JsonNode board(boolean last, JsonNode... issues) {
    ObjectNode page = json.createObjectNode().put("isLast", last);
    if (!last) page.put("nextPageToken", "page+2");
    page.putArray("issues").addAll(List.of(issues));
    return page;
  }

  private JsonNode history(int start, boolean last, JsonNode... changes) {
    ObjectNode page = json.createObjectNode().put("startAt", start).put("isLast", last);
    page.putArray("values").addAll(List.of(changes));
    return page;
  }

  private JiraPoller open(JiraPoller.PageReader reader, Consumer<JiraPoller.Transition> sink)
      throws IOException {
    JiraPoller poller = new JiraPoller(temp, json, sink, env, clock, reader);
    poller.configure();
    return poller;
  }

  @Test
  void resolvesExactBoardNameAcrossPages() throws Exception {
    var settings = new HashMap<>(env);
    settings.remove("AURA_JIRA_BOARD_ID");
    settings.put("AURA_JIRA_BOARD_NAME", "QA Board");
    var calls = new ArrayList<String>();
    try (var poller = new JiraPoller(temp, json, e -> {}, settings, clock, path -> {
      calls.add(path);
      boolean last = path.endsWith("startAt=1");
      var page = json.createObjectNode().put("isLast", last);
      page.putArray("values").addObject().put("name", last ? "QA Board" : "QA Board Archive").put("id", last ? 42 : 41);
      return page;
    })) {
      poller.configure();
      assertEquals(2, calls.size());
    }
  }

  @Test
  void refreshReplacesPaginatedDiscussionAndInvalidatesStoryPlan() throws Exception {
    var row = issue(7, "2025-12-31T00:00:00Z");
    var page = ((ObjectNode) row.path("fields")).putObject("comment").put("total", 2);
    var first = page.putArray("comments").addObject().put("id", "10").put("body", "Original clarification");
    var tail = json.createObjectNode().put("startAt", 1).put("total", 2);
    tail.putArray("comments").addObject().put("id", "11").put("body", "Second clarification");
    var notes = new GuidanceStore(temp, json);
    try (var poller = open(path -> path.contains("/comment?") ? tail : board(true, row), e -> {})) {
      poller.poll();
      Path file = temp.resolve("application-memory/APP/jira-comments/APP-7.txt");
      assertTrue(Files.readString(file).contains("Second clarification"));
      String revision = notes.read("APP-7").revision();
      first.put("body", "Revised clarification");
      page.put("total", 1);
      poller.poll();
      assertEquals("APP-7 comment 10 — Revised clarification\n", Files.readString(file));
      assertNotEquals(revision, notes.read("APP-7").revision());
    }
  }

  @Test
  void currentBoardGroupsActiveStoriesEvenWithoutANewTransition() throws Exception {
    var row = issue(7, "2025-12-31T00:00:00Z");
    var fields = (ObjectNode)row.get("fields");
    var current = fields.putObject("status").put("name","Ready to Test");
    var poller = open(path -> board(true,row), e -> { throw new AssertionError("Old status triggered new work"); });
    poller.onStory((source,issue) -> {});
    poller.poll();
    assertEquals(Map.of("APP-7",Map.of("status","Ready to Test","lane","Test","type","Story")),poller.status().get("activeStories"));
    current.put("name","Ready for Beta");
    poller.poll();
    assertEquals(Map.of("APP-7",Map.of("status","Ready for Beta","lane","Beta","type","Story")),poller.status().get("activeStories"));
    fields.remove("sprint");
    poller.poll();
    assertEquals(Map.of(),poller.status().get("activeStories"));
  }

  @Test
  void readsEveryPageInOrderAndRestartsFromDurableOffsets() throws Exception {
    ObjectNode main = issue(11, "2026-01-08T13:00:00.000+0000");
    ((ObjectNode) main.get("fields")).putObject("assignee").put("displayName", "Current Assignee");
    ObjectNode old = issue(12, "2025-01-08T13:00:00.000+0000");
    List<String> paths = new ArrayList<>();
    List<JiraPoller.Transition> events = new ArrayList<>();
    JiraPoller.PageReader reader =
        path -> {
          paths.add(path);
          if (path.startsWith("/rest/software/1.0/board/4/issue?")) {
            assertTrue(path.contains("issuetype+in+%28Story%2C+Bug%29"));
            assertFalse(path.contains("assignee"));
            return path.contains("nextPageToken=page%2B2") ? board(true, main) : board(false, old);
          }
          assertTrue(path.startsWith("/rest/api/3/issue/11/changelog?"));
          if (path.endsWith("startAt=0"))
            return history(
                0,
                false,
                change("old", "2024-04-05T02:30:00.000+0000", "Open", "Ready for Beta"),
                change("1", "2026-01-06T10:00:00.000+0000", "Open", "Ready to Test"));
          if (path.endsWith("startAt=2"))
            return history(
                2,
                true,
                change("2", "2026-01-08T13:00:00+00:00", "Ready to Test", "Ready for Beta"));
          if (path.endsWith("startAt=3"))
            return history(
                3, true, change("3", "2026-01-09T10:00:00Z", "Development", "Ready for Beta"));
          throw new IOException("unexpected path");
        };
    JiraPoller first = open(reader, events::add);
    first.poll();
    assertEquals(
        List.of("Ready to Test", "Ready for Beta"),
        events.stream().map(JiraPoller.Transition::status).toList());
    assertEquals("Order persists", events.get(0).story().acceptanceCriteria());
    assertEquals("Sprint 90", events.get(0).story().sprint());
    assertEquals("", events.get(0).story().developer());
    assertEquals("", events.get(0).story().tester());
    assertEquals("Watching", first.status().get("state"));
    paths.clear();
    JiraPoller next = open(reader, events::add);
    next.poll();
    assertEquals(2, events.size());
    assertTrue(paths.stream().noneMatch(p -> p.contains("changelog")));
    ((ObjectNode) main.get("fields")).put("updated", "2026-01-09T10:00:00Z");
    next.poll();
    assertEquals(3, events.size());
    assertNotEquals(events.get(1).id(), events.get(2).id());
    assertEquals("Ready for Beta", events.get(2).status());
  }

  @Test
  void readsConfiguredNamesFromPeoplePickersAndText() throws Exception {
    Map<String, String> mapping = new HashMap<>(env);
    mapping.put("AURA_JIRA_DEVELOPER_FIELD", "assignee");
    mapping.put("AURA_JIRA_TESTER_FIELD", "customfield_456");
    ObjectNode first = issue(11, "2026-01-08T13:00:00Z");
    ObjectNode firstFields = (ObjectNode) first.get("fields");
    firstFields.putObject("assignee").put("displayName", "Dev One").put("accountId", "account-1");
    var testers = firstFields.putArray("customfield_456");
    testers.addObject().put("displayName", "QA One");
    testers.addObject().put("displayName", "QA Two");
    testers.addObject().put("accountId", "account-4");
    testers.addObject().put("displayName", "QA One");
    ObjectNode second = issue(12, "2026-01-08T13:00:00Z");
    ObjectNode secondFields = (ObjectNode) second.get("fields");
    secondFields.putObject("assignee").put("accountId", "account-5");
    secondFields.put("customfield_456", "QA Three");
    List<JiraPoller.Transition> events = new ArrayList<>();
    JiraPoller poller =
        new JiraPoller(
            temp,
            json,
            events::add,
            mapping,
            clock,
            path -> {
              if (path.contains("/board/")) {
                assertTrue(path.contains("assignee"));
                assertTrue(path.contains("customfield_456"));
                return board(true, first, second);
              }
              return history(0, true, change("1", "2026-01-08T13:00:00Z", "Open", "Ready to Test"));
            });
    poller.configure();
    poller.poll();
    assertEquals(2, events.size());
    assertEquals("Dev One", events.getFirst().story().developer());
    assertEquals("QA One, QA Two", events.getFirst().story().tester());
    assertEquals("", events.getLast().story().developer());
    assertEquals("QA Three", events.getLast().story().tester());
  }

  @Test
  void oldQueuedStoriesLoadWithEmptyReportNames() throws Exception {
    JiraPoller.Issue old =
        json.readValue(
            """
{"key":"APP-1","summary":"A story","description":"Details","acceptanceCriteria":"Works","sprint":"Sprint 90"}
""",
            JiraPoller.Issue.class);
    assertEquals(new JiraPoller.Issue("APP-1", "A story", "Details", "Works", "Sprint 90"), old);
    assertEquals("", old.developer());
    assertEquals("", old.tester());
  }

  @Test
  void incompleteReadReplaysTheSameDeliveryIdAndKeepsOtherStoriesMoving() throws Exception {
    ObjectNode first = issue(11, "2026-01-08T13:00:00Z");
    ObjectNode second = issue(12, "2026-01-08T13:00:00Z");
    AtomicBoolean broken = new AtomicBoolean(true);
    Map<String, JiraPoller.Transition> queue = new HashMap<>();
    AtomicInteger calls = new AtomicInteger();
    JiraPoller watcher =
        open(
            path -> {
              if (path.contains("/board/")) return board(true, first, second);
              if (path.contains("/12/"))
                return history(
                    0, true, change("3", "2026-01-02T12:00:00Z", "Open", "Ready to Test"));
              if (path.endsWith("startAt=0"))
                return history(
                    0, false, change("1", "2026-01-02T12:00:00Z", "Open", "Ready to Test"));
              if (broken.get()) throw new IOException("temporarily unavailable");
              return history(
                  1, true, change("2", "2026-01-03T12:00:00Z", "Ready to Test", "Ready for Beta"));
            },
            event -> {
              calls.incrementAndGet();
              queue.putIfAbsent(event.id(), event);
            });
    watcher.poll();
    assertEquals(2, queue.size());
    assertEquals(1, watcher.status().get("blockedStories"));
    broken.set(false);
    watcher.poll();
    assertEquals(3, queue.size());
    assertEquals(4, calls.get());
    assertEquals(0, watcher.status().get("blockedStories"));
  }

  @Test
  void missingSprintIsRetriedOnceResolvedAndSecretsNeverEnterCheckpoint() throws Exception {
    ObjectNode main = issue(11, "2026-01-08T13:00:00Z");
    ((ObjectNode) main.get("fields")).remove("sprint");
    List<JiraPoller.Transition> events = new ArrayList<>();
    JiraPoller watcher =
        open(
            path ->
                path.contains("/board/")
                    ? board(true, main)
                    : history(
                        0, true, change("x", "2026-01-03T12:00:00Z", "Open", "Ready to Test")),
            events::add);
    watcher.poll();
    assertEquals(0, events.size());
    assertEquals(1, watcher.status().get("blockedStories"));
    assertTrue(watcher.status().get("message").toString().contains("active sprint"));
    ((ObjectNode) main.get("fields")).set("sprint", sprint);
    watcher.poll();
    assertEquals(1, events.size());
    try (var files = Files.list(temp.resolve(".jira"))) {
      assertFalse(Files.readString(files.findFirst().orElseThrow()).contains("TEST-ONLY"));
    }
  }
}
