package local.aura.qa;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EngineTest {
  @TempDir Path root;
  final ObjectMapper json = new ObjectMapper();
  final JiraPoller.Issue issue =
      new JiraPoller.Issue(
          "QA-10",
          "Update the review status",
          "",
          "A completed review appears on Event Summary.",
          "Sprint 91");

  JiraPoller.Transition event(String id, String status) {
    return new JiraPoller.Transition(id, status, Instant.now().toString(), issue);
  }

  void await(Engine engine) throws InterruptedException {
    var deadline = Instant.now().plusSeconds(60);
    while (Boolean.TRUE.equals(engine.dashboard(Map.of()).get("busy"))
        && Instant.now().isBefore(deadline)) Thread.sleep(35);
    assertFalse((boolean) engine.dashboard(Map.of()).get("busy"), "queue should drain");
  }

  @Test
  void persistedQueueResumesAndDuplicateBetaKeepsOneEvidenceSet() throws Exception {
    var plan = event("change-1", "Ready to Test");
    var beta = event("change-2", "Ready for Beta");
    try (var first = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      first.accept(plan);
      first.accept(beta);
    }
    try (var next = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      next.start();
      await(next);
      var story = next.store.state.stories.get("QA-10");
      assertEquals("Needs attention", story.stage);
      assertEquals(1, story.runs.size());
      assertEquals(
          4,
          Reports.readMasterIds(
                  next.document("Sprint 91/QA-10/QA-10 - Update the review status - Master.docx"))
              .size());
      assertEquals(
          4,
          story.latest().results.values().stream()
              .filter(r -> r.status().equals("BLOCKED"))
              .count());
      assertTrue(
          Files.isRegularFile(
              next.allureDocument(story.latest().results.get("TC-001").allure())));
      next.accept(beta);
      await(next);
      assertEquals(1, story.runs.size());
      next.accept(event("change-3", "Ready for Beta"));
      await(next);
      assertEquals(2, story.runs.size());
      assertTrue(
          Files.isRegularFile(
              next.document(
                  "Sprint 91/QA-10/Run-001/QA-10 - Update the review status - Run-summary.docx")));
      assertThrows(
          java.io.FileNotFoundException.class, () -> next.document("../../.aura-state.json"));
    }
  }

  @Test
  void readyToTestLinksToManualCasesBeforeAnyBrowserRun() throws Exception {
    var assigned =
        new JiraPoller.Issue(
            issue.key(),
            issue.summary(),
            issue.description(),
            issue.acceptanceCriteria(),
            issue.sprint(),
            "Dev One",
            "QA Two");
    try (var engine = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      engine.start();
      engine.accept(
          new JiraPoller.Transition("p", "Ready to Test", Instant.now().toString(), assigned));
      await(engine);
      String story = "Sprint 91/QA-10/";
      try (var master =
          new org.apache.poi.xwpf.usermodel.XWPFDocument(
              Files.newInputStream(
                  engine.document(story + "QA-10 - Update the review status - Master.docx")))) {
        var text = master.getParagraphs().stream().map(p -> p.getText()).toList();
        assertTrue(text.contains("Developer: Dev One"));
        assertTrue(text.contains("Tester: QA Two"));
        assertTrue(
            Arrays.stream(master.getHyperlinks())
                .anyMatch(
                    link ->
                        link.getURL()
                            .equals(
                                "Plans/Plan-001/QA-10%20-%20Update%20the%20review%20status%20-%20TC-001.docx")));
      }
      var view =
          json.valueToTree(engine.dashboard(Map.of())).path("stories").get(0).path("cases").get(0);
      assertFalse(view.path("planUrl").asText().isBlank());
      assertEquals("", view.path("reportUrl").asText());
      assertEquals("", view.path("suggestion").asText());
      try (var manual =
          new org.apache.poi.xwpf.usermodel.XWPFDocument(
              Files.newInputStream(
                  engine.document(
                      story + "Plans/Plan-001/QA-10 - Update the review status - TC-001.docx")))) {
        assertTrue(
            manual.getParagraphs().stream().anyMatch(p -> p.getText().equals("RESULT = NOT RUN")));
        assertTrue(manual.getAllPictures().isEmpty());
        assertTrue(manual.getTables().getFirst().getRows().size() > 1);
      }
      assertThrows(
          java.io.FileNotFoundException.class,
          () -> engine.document(story + "Plans/Plan-001/not-a-planned-case.docx"));
    }
  }

  @Test
  void targetedRetrySurvivesRestartAndUpdatesOnlyTheSelectedScenario() throws Exception {
    String firstId = UUID.randomUUID().toString();
    String retryId = UUID.randomUUID().toString();
    Map<String, Model.Result> original;
    try (var engine = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      engine.addLocalStory(issue);
      assertThrows(IllegalStateException.class, () -> engine.registerStory("other", issue));
      engine.request(issue.key(), "validate", null, "Check the client-facing status.", firstId);
      engine.request(issue.key(), "validate", null, "", firstId);
      assertEquals(2, engine.store.state.queue.size());
      engine.start();
      await(engine);
      original = Map.copyOf(engine.store.state.stories.get(issue.key()).latest().results);
      assertEquals(4, original.size());
      engine.request(issue.key(), "retry", "TC-002", "Retry one case.", retryId);
    }
    try (var engine = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      engine.start();
      await(engine);
      var s = engine.store.state.stories.get(issue.key());
      assertEquals("Retry one case.", s.comment);
      assertEquals(2, s.runs.size());
      assertEquals(Set.of("TC-002"), s.latest().results.keySet());
      assertEquals(original, s.runs.getFirst().results);
      var retried = s.latest().results.get("TC-002");
      assertNotEquals(original.get("TC-002").allure(), retried.allure());
      assertTrue(Files.size(engine.allureDocument(retried.allure())) > 0);
      assertThrows(
          java.io.FileNotFoundException.class, () -> engine.allureDocument("../../private.html"));
      var cases = json.valueToTree(engine.dashboard(Map.of())).path("stories").get(0).path("cases");
      for (var c : cases) {
        var target = c.path("id").asText().equals("TC-002") ? "Run-002" : "Run-001";
        assertTrue(c.path("reportUrl").asText().isEmpty());
        assertTrue(c.path("allureUrl").asText().contains(target));
        assertTrue(c.path("canRetry").asBoolean());
      }
      try (var master =
          new org.apache.poi.xwpf.usermodel.XWPFDocument(
              Files.newInputStream(
                  engine.document(
                      s.folder + "/" + ReportNames.document(s.documentStem, "Master"))))) {
        var links = Arrays.stream(master.getHyperlinks()).map(l -> l.getURL()).toList();
        assertEquals(1, links.stream().filter(l -> l.contains("Run-002/")).count());
        assertEquals(3, links.stream().filter(l -> l.contains("Run-001/")).count());
      }
      engine.request(issue.key(), "retry", "TC-002", "", retryId);
      assertTrue(engine.store.state.queue.isEmpty());
      var knowledge = new GuidanceStore(root, json);
      knowledge.save(
          issue.key(),
          new GuidanceStore.Edit("Recheck client state after save.", "", List.of(), ""));
      var stale = json.valueToTree(engine.dashboard(Map.of())).path("stories").get(0);
      assertTrue(stale.path("needsReplan").asBoolean());
      assertTrue(stale.path("replanReason").asText().contains("guidance"));
      assertFalse(stale.path("canRun").asBoolean());
      assertFalse(stale.path("cases").get(1).path("canRetry").asBoolean());
      assertThrows(
          IllegalStateException.class,
          () -> engine.request(issue.key(), "retry", "TC-002", "", UUID.randomUUID().toString()));
      assertThrows(
          IllegalStateException.class,
          () -> engine.request(issue.key(), "run", null, "", UUID.randomUUID().toString()));
      assertTrue(engine.store.state.queue.isEmpty());
    }
  }

  @Test
  void pushUsesOneRecordedPlanAndDiscoveredStoriesAreSelectable() throws Exception {
    try (var engine = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      assertThrows(IllegalStateException.class, () -> engine.acceptPush("QA-10", "abc"));
      engine.registerStory("site1", issue);
      var available = json.valueToTree(engine.dashboard(Map.of())).path("stories").get(0);
      assertEquals("Available", available.path("stage").asText());
      assertEquals(issue.summary(), available.path("title").asText());
      assertTrue(available.path("canPlan").asBoolean());
      assertFalse(available.path("canRun").asBoolean());
      engine.acceptPush("QA-10", "abc");
      engine.acceptPush("QA-10", "abc");
      assertEquals(2, engine.store.state.queue.size());
      assertEquals(
          engine.store.state.queue.getFirst().id(),
          engine.store.state.queue.getLast().requiredPlanEvent());
      engine.start();
      await(engine);
      engine.acceptPush("QA-10", "abc");
      assertTrue(engine.store.state.queue.isEmpty());
      engine.registerStory(
          "site1",
          new JiraPoller.Issue("QA-10", "A different summary", "", "New rule", "Sprint 91"));
      assertThrows(
          IllegalStateException.class,
          () -> engine.request("QA-10", "run", null, "", UUID.randomUUID().toString()));
    }
  }

  @Test
  void oldMasterAndPlannedDocumentsRemainReadableAcrossAStoryNamedReplan() throws Exception {
    try (var e = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      e.start();
      e.accept(event("first", "Ready to Test"));
      await(e);
      var s = e.store.state.stories.get(issue.key());
      var legacyRows = new ArrayList<Reports.CaseRow>();
      for (var c : s.plan.cases()) {
        Files.move(
            root.resolve(s.planFolder).resolve(ReportNames.document(s.documentStem, c.id())),
            root.resolve(s.planFolder).resolve(c.id() + ".docx"));
        legacyRows.add(
            new Reports.CaseRow(
                c.id(),
                c.title(),
                c.category(),
                c.steps(),
                c.expected(),
                "NOT RUN",
                "",
                "Plans/Plan-001/" + c.id() + ".docx"));
      }
      Files.delete(root.resolve(s.folder).resolve(ReportNames.document(s.documentStem, "Master")));
      s.documentStem = null;
      s.issue = null;
      var legacy = root.resolve(s.folder).resolve("Master.docx");
      Reports.writeMaster(
          legacy, new Reports.Context(s.key, s.plan.title(), s.sprint, "TEST", "", ""), legacyRows);
      s.masterHash = LocalStore.digest(legacy);
      e.store.save();
    }
    try (var e = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      e.start();
      String folder = "Sprint 91/QA-10/";
      String legacyHash = LocalStore.digest(e.document(folder + "Master.docx"));
      assertTrue(Files.isRegularFile(e.document(folder + "Plans/Plan-001/TC-001.docx")));
      e.request(issue.key(), "plan", null, "", UUID.randomUUID().toString());
      await(e);
      assertEquals(legacyHash, LocalStore.digest(e.document(folder + "Master.docx")));
      assertTrue(
          Files.isRegularFile(
              e.document(folder + "QA-10 - Update the review status - Master.docx")));
    }
  }

  @Test
  void windowsDocumentNamesKeepIdentityAndStripReservedCharacters() {
    assertEquals("ABC-1 - Compare A B C", ReportNames.stem("ABC-1", "Compare A/B: C..."));
    assertTrue(ReportNames.stem("ABC-1", "x".repeat(100)).length() < 80);
  }

  @Test
  void externallyEditedMasterCannotStartUnreviewedActions() throws Exception {
    try (var engine = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      engine.start();
      engine.accept(event("p", "Ready to Test"));
      await(engine);
      Files.writeString(
          root.resolve("Sprint 91/QA-10/QA-10 - Update the review status - Master.docx"),
          "externally changed");
      engine.accept(event("b", "Ready for Beta"));
      await(engine);
      var s = engine.store.state.stories.get("QA-10");
      assertTrue(s.runs.isEmpty());
      assertTrue(s.message.contains("changed outside AURA"));
    }
  }

  @Test
  void readsMappedRecipeAndRevocationAppliesToSavedPlan() throws Exception {
    var target = root.resolve("workflows.json");
    Files.copy(Path.of("../config/workflows.example.json"), target);
    var planner = new Planner(json, target, null);
    var info =
        new JiraPoller.Issue(
            "APP-123",
            "Inspect request heading",
            "",
            "The request overview heading is visible and reads Request overview.",
            "Sprint 90");
    var plan = planner.prepare(info, "");
    assertEquals(1, plan.cases().size());
    assertEquals("ASSERT_TEXT", plan.cases().getFirst().recipe().getLast().action());
    assertTrue(planner.stillApproved(info.key(), plan));
    Files.writeString(target, "[]");
    assertFalse(planner.stillApproved(info.key(), plan));
  }

  @Test
  void modelCanComposeAnApprovedRegressionAndCannotInventABrowserAction() throws Exception {
    var target = root.resolve("workflows.json");
    Files.copy(Path.of("../config/workflows.example.json"), target);
    var planner = new Planner(json, target, null);
    var mapping = planner.mappings().getFirst();
    var cases = new ArrayList<Model.Scenario>(mapping.cases());
    String expected = mapping.cases().getFirst().expected();
    var proposals =
        List.of(
            Map.of(
                "title",
                "Reopen overview",
                "category",
                "Regression",
                "steps",
                List.of("Reload"),
                "expected",
                expected,
                "actionIds",
                List.of("open-overview", "reopen-overview", "verify-overview")),
            Map.of(
                "title",
                "Check unconfigured interaction",
                "category",
                "Exploratory",
                "steps",
                List.of("Inspect"),
                "expected",
                expected,
                "actionIds",
                List.of("invented-action", "verify-overview")));
    assertEquals(2, Planner.addSuggestions(cases, json.valueToTree(proposals), mapping));
    assertEquals("RELOAD", cases.get(1).recipe().get(1).action());
    assertTrue(cases.get(2).recipe().isEmpty());
    var plan =
        new Model.Plan(
            "Inspect",
            mapping.environment(),
            mapping.origin(),
            false,
            "Local catalog",
            expected,
            cases);
    assertTrue(planner.stillApproved("APP-123", plan));
    var custom = json.readTree(target.toFile());
    ((com.fasterxml.jackson.databind.node.ObjectNode) custom.get(0)).remove("actions");
    json.writeValue(target.toFile(), custom);
    assertFalse(planner.stillApproved("APP-123", plan));
  }

  @Test
  void interruptedInFlightCaseIsAccountedForWithoutRepeatingTheWrite() throws Exception {
    try (var first = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      first.start();
      first.accept(event("plan", "Ready to Test"));
      await(first);
    }
    var beta = event("beta", "Ready for Beta");
    try (var paused = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      paused.accept(beta);
      var s = paused.store.state.stories.get("QA-10");
      var run = new Model.Run();
      run.id = "Run-001";
      run.startedAt = Instant.now().toString();
      run.folder = s.folder + "/" + run.id;
      run.eventId = "beta";
      run.version = s.planVersion;
      run.inFlight = "TC-001";
      run.plannedTotal = s.plan.cases().size();
      s.runs.add(run);
      Files.createDirectories(root.resolve(run.folder));
      paused.store.save();
    }
    try (var resumed = new Engine(root, json, "http://127.0.0.1:8080", null)) {
      resumed.start();
      await(resumed);
      var s = resumed.store.state.stories.get("QA-10");
      assertEquals(1, s.runs.size());
      assertNotNull(s.latest().finishedAt);
      assertTrue(s.latest().results.get("TC-001").summary().contains("uncertain"));
    }
  }
}
