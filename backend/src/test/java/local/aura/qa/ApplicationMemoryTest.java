package local.aura.qa;

import static local.aura.qa.ApplicationExplorer.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class ApplicationMemoryTest {
  @TempDir Path root;
  final ObjectMapper json = new ObjectMapper();
  final String url = "https://qa.example.test/review";
  final PageFact review =
      new PageFact(
          "/review",
          "Workspace",
          "Review",
          List.of(new Control("button", "Approve", "#approve")),
          List.of());
  final JiraPoller.Issue issue =
      new JiraPoller.Issue(
          "APP-7",
          "Review approvals",
          "",
          "The Approve button is visible on the Review page.\n"
              + "The account approver must approve the correct account.",
          "Sprint 7");

  ApplicationMemory ready() throws Exception {
    var memory = new ApplicationMemory(root, json);
    memory.finish("APP", memory.begin("APP", url, "TEST"), List.of(review), "");
    return memory;
  }

  @Test
  void mapsAreUsableBeforeTheFirstStoryAndBoundToTheirTargetAcrossRestarts() throws Exception {
    var memory = ready();
    var profile = memory.profile("app");
    assertTrue(profile.overview().contains("Approve"));
    var planner = new Planner(json, root.resolve("workflows.json"), null, memory);
    var plan = planner.prepare(issue, "");
    var executable = plan.cases().stream().filter(c -> !c.recipe().isEmpty()).toList();
    assertEquals(1, executable.size());
    assertEquals(ApplicationPlanning.VISIBLE, executable.getFirst().category());
    assertEquals(
        new BrowserChecks.Step("ASSERT_CONTROL", "#approve", "button", "Approve"),
        executable.getFirst().recipe().getLast());
    assertTrue(
        plan.cases().stream()
            .anyMatch(
                c ->
                    c.recipe().isEmpty()
                        && c.expected().contains("correct account")
                        && c.steps().getFirst().contains("/review")));
    assertTrue(planner.stillApproved(issue.key(), plan));
    assertEquals(profile, new ApplicationMemory(root, json).profile("APP"));
    assertTrue(
        planner
            .prepare(
                new JiraPoller.Issue(
                    "OTHER-7", "Review approvals", "", issue.acceptanceCriteria(), "Sprint 1"),
                "")
            .applicationReferences()
            .isEmpty());
    String second = memory.begin("APP", url, "BETA");
    assertFalse(planner.targetCurrent(issue.key(), plan));
    assertFalse(planner.stillApproved(issue.key(), plan));
    assertFalse(memory.finish("APP", profile.token(), List.of(review), "late result"));
    assertTrue(memory.fail("APP", second, "Could not open https://private.example.test/?secret=abc"));
    assertTrue(
        Files.exists(
            root.resolve("application-memory/archive/APP").resolve(profile.profileId() + ".json")));
    assertFalse(memory.profile("APP").detail().contains("secret"));
    assertThrows(java.io.IOException.class, () -> planner.prepare(issue, ""));
  }

  @Test
  void runEvidenceImprovesLaterPlanningWithoutInvalidatingAnActivePlan() throws Exception {
    var memory = ready();
    var planner = new Planner(json, root.resolve("workflows.json"), null, memory);
    var first = planner.prepare(issue, "");
    var page =
        new PageFact(
            "/review",
            "Workspace",
            "Review",
            List.of(new Control("button", "Settlement", "#settle")),
            List.of());
    var outcome =
        new BrowserChecks.Outcome(
            "PASS",
            "secret-customer-value",
            List.of(),
            List.of(new BrowserChecks.Visit(page, List.of("ASSERT_CONTROL · Settlement · PASS"))));
    for (int i = 0; i < 2; i++)
      memory.learn(
          first.applicationProfileId(),
          "APP-7",
          "Run-001",
          "TC-001",
          first.origin(),
          "TEST",
          outcome,
          "2026-01-01T00:00:00Z");
    memory.learn(
        first.applicationProfileId(),
        "APP-7",
        "Run-002",
        "TC-001",
        first.origin(),
        "BETA",
        outcome,
        "now");
    assertEquals(1, memory.profile("APP").observations().size());
    assertTrue(planner.stillApproved("APP-7", first));
    assertFalse(
        Files.readString(root.resolve("application-memory/APP.json")).contains("secret-customer"));
    var follow =
        new Planner(json, root.resolve("workflows.json"), null)
            .prepare(
                new JiraPoller.Issue(
                    "APP-9", "Settlement rules", "", "A settlement requires review.", "Sprint 8"),
                "");
    assertTrue(
        follow.applicationReferences().stream()
            .anyMatch(s -> s.contains("Settlement") && s.contains("Observed during a test")));
    assertTrue(
        follow.applicationReferences().stream()
            .anyMatch(s -> s.contains("APP-7 / Run-001 / TC-001")));
    assertTrue(
        follow.cases().stream()
            .noneMatch(c -> c.expected().contains("settlement requires") && !c.recipe().isEmpty()));
    var old = memory.profile("APP");
    memory.fail("APP", memory.begin("APP", url, "TEST"), "Browser unavailable.");
    assertEquals(old.pages(), memory.profile("APP").pages());
    assertEquals(old.observations(), memory.profile("APP").observations());
  }

  @Test
  void namedControlChangingItsLabelCannotPassUsingAnUnchangedSelector() throws Exception {
    var chrome = System.getenv("AURA_CHROMIUM_PATH");
    Assumptions.assumeTrue(
        chrome != null && Files.isExecutable(Path.of(chrome)),
        "Set AURA_CHROMIUM_PATH to run Chromium.");
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/review",
        exchange -> {
          byte[] data =
              "<title>Review</title><h1>Review</h1><button id='approve'>Decline</button>"
                  .getBytes(java.nio.charset.StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "text/html");
          exchange.sendResponseHeaders(200, data.length);
          try (var output = exchange.getResponseBody()) {
            output.write(data);
          }
        });
    server.start();
    try {
      var origin = URI.create("http://127.0.0.1:" + server.getAddress().getPort());
      var page = ApplicationExplorer.explore(origin + "/review").pages().getFirst();
      var selector =
          page.controls().stream()
              .filter(c -> c.label().equals("Decline"))
              .findFirst()
              .orElseThrow()
              .selector();
      var result =
          BrowserChecks.run(
              origin,
              false,
              List.of(
                  new BrowserChecks.Step("OPEN", "", "/review", ""),
                  new BrowserChecks.Step("ASSERT_CONTROL", selector, "button", "Approve")),
              root.resolve("Run-001/Screenshots/TC-001"),
              origin);
      assertEquals("FAIL", result.status(), result.detail());
      assertTrue(result.detail().contains("Decline"));
      assertFalse(result.visits().isEmpty());
      var diagnostic = BrowserChecks.run(origin, false, List.of(
          new BrowserChecks.Step("OPEN", "", "/review", ""),
          new BrowserChecks.Step("ASSERT_TEXT", selector, "", "Approve")),
          root.resolve("Run-002/Screenshots/TC-001"), origin, "Review approval",
          "The approval button should be visible.");
      assertEquals("FAIL", diagnostic.status());
      assertEquals("ASSERT_VISIBLE", diagnostic.steps().getLast().step().action());
      assertEquals("PASS", diagnostic.steps().getLast().status());
      assertTrue(diagnostic.visits().getFirst().checks().getFirst().contains("Investigated"));

    } finally {
      server.stop(0);
    }
  }
}
