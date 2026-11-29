package local.aura.qa;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PlannerPerspectiveTest {
  @TempDir Path root;
  final ObjectMapper json = new ObjectMapper();

  @Test
  void usesSavedProjectLimitForAStoryWithoutManualInstructions() throws Exception {
    var dir = java.nio.file.Files.createDirectories(root.resolve("application-memory"));
    java.nio.file.Files.writeString(dir.resolve("APP.md"), "One eligible request can contain up to three intake forms.");
    var issue = new JiraPoller.Issue("APP-9", "Add intake forms", "",
        "Save an intake form and show it on the request dashboard.", "Sprint 4");
    var cases = new Planner(json, root.resolve("workflows.json"), null).prepare(issue, "").cases();
    assertTrue(cases.stream().anyMatch(c -> c.category().equals("Positive / boundary") && c.steps().getFirst().contains("2 existing")));
    assertTrue(cases.stream().anyMatch(c -> c.category().equals("Negative / boundary") && c.title().contains("Attempt item 4")));
    assertTrue(cases.stream().anyMatch(c -> c.category().equals("Regression") && c.title().contains("receiving view")));
  }

  @Test
  void choosesUserRecoveryBoundariesAndReceivingViewForAnOrderingStory() throws Exception {
    var issue =
        new JiraPoller.Issue(
            "APP-4",
            "Reorder the review queue",
            "",
            "A reviewer saves the new sequence. The executive dashboard shows the saved order.",
            "Sprint 90");
    var plan = new Planner(json, root.resolve("workflows.json"), null).prepare(issue, "");
    assertEquals(4, plan.cases().size());
    assertEquals(issue.acceptanceCriteria(), plan.cases().getFirst().expected());
    assertTrue(plan.cases().stream().anyMatch(c -> c.title().contains("Correct one item")));
    assertTrue(plan.cases().stream().anyMatch(c -> c.title().contains("item identity")));
    assertTrue(plan.cases().stream().anyMatch(c -> c.title().contains("receiving view")));
    assertTrue(plan.cases().stream().allMatch(c -> c.recipe().isEmpty()));
  }

  @Test
  void readOnlyHeadingDoesNotGetIrrelevantListLimitOrEditTests() throws Exception {
    var issue =
        new JiraPoller.Issue(
            "QA-9", "View a heading", "", "The review heading reads Account review.", "Sprint 2");
    var plan = new Planner(json, root.resolve("workflows.json"), null).prepare(issue, "");
    assertEquals(1, plan.cases().size());
    assertTrue(plan.cases().getFirst().steps().getLast().contains("user who relies"));
    var unknown = new JiraPoller.Issue("QA-10", "Review the screen", "", "", "Sprint 2");
    var unknownPlan = new Planner(json, root.resolve("workflows.json"), null).prepare(unknown, "");
    assertEquals("Requirement question", unknownPlan.cases().getFirst().category());
  }

  @Test
  void modelSuggestionWithAnUnspecifiedPolicyStaysAnOpenManualCheck() {
    var cases = new ArrayList<Model.Scenario>();
    var proposed =
        json.valueToTree(
            List.of(
                Map.of(
                    "title",
                    "Choose the same filename twice",
                    "category",
                    "Recovery",
                    "steps",
                    List.of("Try two test files with the same name."),
                    "expected",
                    "The second file is always rejected.")));
    Planner.addSuggestions(cases, proposed, null);
    assertTrue(cases.getFirst().expected().startsWith("Confirm the proposed expectation"));
    assertTrue(cases.getFirst().recipe().isEmpty());
  }

  @Test
  void fileSelectionCoversRecoveryAndDuplicateBehaviorWithoutInventingAPolicy() throws Exception {
    var issue =
        new JiraPoller.Issue(
            "QA-11",
            "Users attach files",
            "",
            "Users can attach two documents to a request.",
            "Sprint 2");
    var plan = new Planner(json, root.resolve("workflows.json"), null).prepare(issue, "");
    assertTrue(
        plan.cases().stream().anyMatch(c -> c.title().contains("accidental file selection")));
    var duplicate =
        plan.cases().stream()
            .filter(c -> c.title().contains("same name"))
            .findFirst()
            .orElseThrow();
    assertTrue(duplicate.expected().contains("confirmed duplicate-filename policy"));
    assertTrue(duplicate.steps().getLast().contains("unknown"));
    assertTrue(duplicate.recipe().isEmpty());
  }

  @Test
  void suggestsCrossViewInvestigationOnlyAfterMatchingAnObservedFailure() {
    var scenario = DemoWorkflow.plan("http://127.0.0.1:8080").cases().getLast();
    String observed =
        "Expected C, A, B at [data-testid='summary-order-value']. Visible text: A, B, C";
    var failed = new Model.Result("FAIL", observed, "TC-006.docx");
    assertTrue(Planner.developerSuggestion(scenario, failed).contains("saved item IDs"));
    assertFalse(
        Planner.developerSuggestion(
                scenario,
                new Model.Result(
                    "FAIL",
                    "Expected C, A, B at [data-testid='order-value']. Visible text: A, B, C",
                    "TC-006.docx"))
            .contains("saved item IDs"));
    for (String status : List.of("PASS", "BLOCKED", "NOT RUN")) {
      assertEquals(
          "", Planner.developerSuggestion(scenario, new Model.Result(status, observed, "")));
    }
    assertEquals("", Planner.developerSuggestion(scenario, null));
  }
}
