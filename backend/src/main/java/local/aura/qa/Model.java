package local.aura.qa;

import java.util.*;

/**
 * Disk schema for the local work queue. Browser operations are saved separately from user-visible
 * results.
 */
final class Model {
  private Model() {}

  record Scenario(
      String id,
      String title,
      String category,
      List<String> steps,
      String expected,
      List<BrowserChecks.Step> recipe,
      List<String> actionIds) {
    Scenario(
        String id,
        String title,
        String category,
        List<String> steps,
        String expected,
        List<BrowserChecks.Step> recipe) {
      this(id, title, category, steps, expected, recipe, List.of());
    }

    Scenario {
      actionIds = actionIds == null ? List.of() : List.copyOf(actionIds);
    }
  }

  record Plan(
      String title,
      String environment,
      String origin,
      boolean allowChanges,
      String source,
      String requirement,
      List<Scenario> cases,
      String guidanceVersion,
      String applicationProfileId,
      List<String> applicationReferences) {
    Plan {
      applicationReferences =
          applicationReferences == null ? List.of() : List.copyOf(applicationReferences);
    }

    Plan(
        String title,
        String environment,
        String origin,
        boolean allowChanges,
        String source,
        String requirement,
        List<Scenario> cases,
        String guidanceVersion) {
      this(
          title,
          environment,
          origin,
          allowChanges,
          source,
          requirement,
          cases,
          guidanceVersion,
          "",
          List.of());
    }

    Plan(
        String title,
        String environment,
        String origin,
        boolean allowChanges,
        String source,
        String requirement,
        List<Scenario> cases) {
      this(title, environment, origin, allowChanges, source, requirement, cases, "");
    }
  }

  record Result(String status, String summary, String doc, String allure) {
    Result(String status, String summary, String doc) {
      this(status, summary, doc, null);
    }
  }

  record Evidence(String caseId, BrowserChecks.Outcome outcome, long start, long stop) {}

  static class Run {
    public String id, eventId, startedAt, finishedAt, inFlight, summaryDoc, folder;
    public int version, plannedTotal;
    public String environment, origin, caseId, documentStem, comment;
    public Map<String, String> titles = new LinkedHashMap<>();
    public Map<String, Result> results = new LinkedHashMap<>();
    public Evidence pending;
  }

  static class Story {
    public String key,
        sprint,
        folder,
        planFolder,
        documentStem,
        comment = "",
        developer = "",
        tester = "",
        lastPlanEvent,
        masterHash,
        pendingMasterHash,
        message = "",
        stage = "Queued";
    public int planVersion;
    public boolean local;
    public JiraPoller.Issue issue;
    public Map<String, String> previousMasters = new LinkedHashMap<>();
    public Plan plan;
    public List<Run> runs = new ArrayList<>();

    public Run latest() {
      return runs.isEmpty() ? null : runs.get(runs.size() - 1);
    }
  }

  record Job(
      String id,
      String status,
      String occurredAt,
      JiraPoller.Issue story,
      boolean demo,
      String caseId,
      String comment,
      String requiredPlanEvent) {
    Job(String id, String status, String occurredAt, JiraPoller.Issue story, boolean demo) {
      this(id, status, occurredAt, story, demo, null, null, null);
    }
  }

  static class State {
    public int schema = 1;
    public String jiraSource;
    public Map<String, Story> stories = new LinkedHashMap<>();
    public List<Job> queue = new ArrayList<>();
    public Set<String> handled = new LinkedHashSet<>();
  }
}
