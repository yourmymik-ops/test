package local.aura.qa;

import static local.aura.qa.Model.*;

import java.util.*;

final class DemoWorkflow {
  static final String KEY = "DEMO-101";
  static final JiraPoller.Issue ISSUE =
      new JiraPoller.Issue(
          KEY,
          "Keep task order in sync across event views",
          "An operations analyst reorders tasks for an event and expects the order to survive"
              + " reopening.",
          "Keep all task identities. Cancel discards unsaved changes. Event Summary must show the"
              + " saved order.",
          "Sprint 90");

  private static BrowserChecks.Step step(
      String action, String target, String value, String expected) {
    return new BrowserChecks.Step(
        action, target.isEmpty() ? "" : "[data-testid='" + target + "']", value, expected);
  }

  private static BrowserChecks.Step click(String target) {
    return step("CLICK", target, "", "");
  }

  private static BrowserChecks.Step order(String value) {
    return step("ASSERT_TEXT", "order-value", "", value);
  }

  private static Scenario test(
      String id,
      String title,
      String category,
      List<String> manual,
      String expected,
      BrowserChecks.Step... actions) {
    var recipe = new ArrayList<BrowserChecks.Step>();
    recipe.add(step("OPEN", "", "/demo.html?fixture=stale-summary", ""));
    recipe.addAll(List.of(actions));
    return new Scenario(id, title, category, manual, expected, List.copyOf(recipe));
  }

  static Plan plan(String origin) {
    var cases =
        List.of(
            test(
                "TC-001",
                "Open the seeded event",
                "Positive",
                List.of("Open the training event. Verify its three tasks and their initial order."),
                "A, B, C",
                order("A, B, C")),
            test(
                "TC-002",
                "Save a changed order and reopen",
                "Persistence",
                List.of(
                    "Move C to the first position using Move up twice.",
                    "Save the order. Reload Event Details and compare all three task IDs."),
                "C, A, B",
                click("up-C"),
                click("up-C"),
                click("save-order"),
                step("RELOAD", "", "", ""),
                order("C, A, B")),
            test(
                "TC-003",
                "Discard an accidental reorder",
                "Negative / recovery",
                List.of("Move B up. Verify B, A, C.", "Cancel and reload. Verify A, B, C."),
                "A, B, C",
                click("up-B"),
                order("B, A, C"),
                click("cancel-order"),
                step("RELOAD", "", "", ""),
                order("A, B, C")),
            test(
                "TC-004",
                "Prevent a move beyond the list",
                "Boundary",
                List.of(
                    "Verify the first task cannot move up.",
                    "Verify the last task cannot move down. Check the order is intact."),
                "Both boundary controls are disabled. A, B, C.",
                step("ASSERT_DISABLED", "up-A", "", ""),
                step("ASSERT_DISABLED", "down-C", "", ""),
                order("A, B, C")),
            test(
                "TC-005",
                "Drag the last task to the first position",
                "Interaction",
                List.of(
                    "Drag task C onto task A.",
                    "Check the visible order. Save, reload and check again."),
                "C, A, B",
                step("DRAG", "task-C", "[data-testid='task-A']", ""),
                order("C, A, B"),
                click("save-order"),
                step("RELOAD", "", "", ""),
                order("C, A, B")),
            test(
                "TC-006",
                "Compare the saved order on Event Summary",
                "Regression",
                List.of(
                    "Move C up twice, save and confirm C, A, B on Event Details.",
                    "Open Event Summary for the same event and compare the order."),
                "Event Summary shows C, A, B.",
                click("up-C"),
                click("up-C"),
                click("save-order"),
                order("C, A, B"),
                click("summary-tab"),
                step("ASSERT_TEXT", "summary-order-value", "", "C, A, B")));
    return new Plan(
        ISSUE.summary(),
        "TEST",
        origin,
        true,
        "Built-in training workflow",
        ISSUE.acceptanceCriteria(),
        cases);
  }
}
