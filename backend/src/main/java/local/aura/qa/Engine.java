package local.aura.qa;

import static local.aura.qa.Model.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

final class Engine implements AutoCloseable {
  final EnvironmentTargets targets;
  final LocalStore store;
  final ApplicationMemory applicationMemory;

  ApplicationMemory applicationMemory() {
    return applicationMemory;
  }

  private final Planner planner;
  private final String demoOrigin;
  private final ScheduledExecutorService worker;
  private String problem = "";
  private volatile boolean closing;
  private static final String GUIDANCE_CHANGED =
      "The saved workflow guidance has changed. Create a new plan before testing.";
  private static final String GUIDANCE_UNAVAILABLE =
      "The saved workflow guidance could not be read. Check knowledge.json before testing.";

  Engine(Path root, ObjectMapper json, String demoOrigin, String localModel) throws IOException {
    targets = new EnvironmentTargets(root);
    store = new LocalStore(root, json);
    this.demoOrigin = demoOrigin;
    try {
      applicationMemory = new ApplicationMemory(store.root, json);
      planner =
          new Planner(json, store.root.resolve("workflows.json"), localModel, applicationMemory);
      for (Story s : store.state.stories.values())
        if (s.pendingMasterHash != null) finishMasterWrite(s);
    } catch (IOException e) {
      store.close();
      throw e;
    }
    worker =
        Executors.newSingleThreadScheduledExecutor(
            r -> {
              var t = new Thread(r, "aura-local-runner");
              t.setDaemon(true);
              return t;
            });
  }

  void start() {
    worker.scheduleWithFixedDelay(this::drain, 0, 350, TimeUnit.MILLISECONDS);
  }

  synchronized void registerStory(String source, JiraPoller.Issue issue) {
    validateStory(issue);
    if (source == null || source.isBlank())
      throw new IllegalArgumentException("Jira board identity is missing.");
    Story existing = store.state.stories.get(issue.key());
    if (existing != null && existing.local)
      throw new IllegalStateException("This key already belongs to a local story.");
    if (store.state.jiraSource != null && !store.state.jiraSource.equals(source))
      throw new IllegalStateException(
          "Use a separate data folder for a different Jira board or site.");
    if (source.equals(store.state.jiraSource) && existing != null && issue.equals(existing.issue))
      return;
    String oldSource = store.state.jiraSource;
    JiraPoller.Issue oldIssue = existing == null ? null : existing.issue;
    String oldSprint = existing == null ? null : existing.sprint;
    store.state.jiraSource = source;
    remember(issue, false);
    try {
      save();
    } catch (UncheckedIOException failure) {
      store.state.jiraSource = oldSource;
      if (existing == null) store.state.stories.remove(issue.key());
      else {
        existing.issue = oldIssue;
        existing.sprint = oldSprint;
      }
      throw failure;
    }
  }

  synchronized void addLocalStory(JiraPoller.Issue issue) {
    validateStory(issue);
    if (store.state.stories.containsKey(issue.key()))
      throw new IllegalStateException("This story already exists in the local workspace.");
    remember(issue, true);
    try {
      save();
    } catch (UncheckedIOException failure) {
      store.state.stories.remove(issue.key());
      throw failure;
    }
  }

  private void validateStory(JiraPoller.Issue issue) {
    if (issue == null
        || issue.key() == null
        || !issue.key().matches("[A-Z][A-Z0-9_]*-[1-9][0-9]*")
        || DemoWorkflow.KEY.equals(issue.key())
        || issue.summary() == null
        || issue.summary().isBlank()
        || issue.sprint() == null
        || issue.sprint().isBlank())
      throw new IllegalArgumentException(
          "Provide a story key, title and sprint. DEMO-101 is reserved for training.");
  }

  private void remember(JiraPoller.Issue issue, boolean local) {
    Story s =
        store.state.stories.computeIfAbsent(
            issue.key(),
            k -> {
              var fresh = new Story();
              fresh.key = k;
              fresh.stage = "Available";
              fresh.local = local;
              return fresh;
            });
    s.issue = issue;
    if (s.plan == null) s.sprint = issue.sprint();
  }

  synchronized void accept(JiraPoller.Transition e) {
    validateStory(e.story());
    if (e.id().contains("/")) registerStory(e.id().split("/", 2)[0], e.story());
    else remember(e.story(), false);
    enqueue(new Job(e.id(), e.status(), e.occurredAt(), e.story(), false));
  }

  synchronized void demo(boolean run) {
    request(DemoWorkflow.KEY, run ? "run" : "plan", null, null, UUID.randomUUID().toString());
  }

  private static String requirement(JiraPoller.Issue issue) {
    return issue.acceptanceCriteria() == null || issue.acceptanceCriteria().isBlank()
        ? Objects.toString(issue.description(), "").strip()
        : issue.acceptanceCriteria().strip();
  }

  private static boolean matches(Story s, JiraPoller.Issue issue) {
    return s != null
        && s.plan != null
        && s.masterHash != null
        && issue != null
        && Objects.equals(s.sprint, issue.sprint())
        && Objects.equals(s.plan.title(), issue.summary())
        && Objects.equals(s.plan.requirement(), requirement(issue));
  }

  private JiraPoller.Issue knownIssue(String key) {
    if (DemoWorkflow.KEY.equals(key)) return DemoWorkflow.ISSUE;
    Story s = store.state.stories.get(key);
    if (s == null) return null;
    if (s.issue != null) return s.issue;
    return s.plan == null
        ? null
        : new JiraPoller.Issue(
            key, s.plan.title(), "", s.plan.requirement(), s.sprint, s.developer, s.tester);
  }

  synchronized void request(
      String key, String action, String caseId, String comment, String requestId) {
    if (requestId == null
        || !requestId.matches("(?i)[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}"))
      throw new IllegalArgumentException("A request ID is required for a local action.");
    if (action == null || !Set.of("plan", "run", "retry", "validate","beta","retry-beta","run-case","run-case-beta").contains(action))
      throw new IllegalArgumentException("Choose plan, run, validate, or retry.");
    if (comment != null && comment.length() > 2000)
      throw new IllegalArgumentException("Keep the local note under 2,001 characters.");
    boolean single = action.startsWith("retry") || action.startsWith("run-case");
    if (!single && caseId != null && !caseId.isBlank())
      throw new IllegalArgumentException("Choose a single-scenario action when supplying a scenario ID.");
    String id = "local:" + key + ":" + requestId.toLowerCase(Locale.ROOT);
    if (received(id) || received(id + "/plan")) return;
    JiraPoller.Issue issue = knownIssue(key);
    if (issue == null)
      throw new IllegalArgumentException("Select a story available in this workspace.");
    if (!problem.isEmpty()) throw new IllegalStateException(problem);
    if (store.state.queue.stream().anyMatch(j -> j.story().key().equals(key)))
      throw new IllegalStateException("An action for this story is already queued or running.");
    String note = comment == null ? "" : comment.strip();
    boolean demo = DemoWorkflow.KEY.equals(key);
    if (action.equals("validate")) {
      planAndRun(id, issue, demo, note);
      return;
    }
    Story s = store.state.stories.get(key);
    if (!action.equals("plan")) {
      if (!matches(s, issue))
        throw new IllegalStateException(
            "Create a plan for the current story title, requirements and sprint first.");
      try {
        if (!planner.targetCurrent(key, s.plan))
          throw new IllegalStateException(
              "The project application target changed. Create a new plan.");
        if (!planner.guidanceMatches(key, s.plan))
          throw new IllegalStateException(GUIDANCE_CHANGED);
      } catch (IOException error) {
        throw new IllegalStateException(GUIDANCE_UNAVAILABLE, error);
      }
      if (single && s.plan.cases().stream().noneMatch(c -> c.id().equals(caseId)))
        throw new IllegalArgumentException("Select a scenario from the current plan.");
      if (action.startsWith("retry") && (caseId == null || !currentResults(s,action.equals("retry-beta")?"BETA":s.plan.environment()).containsKey(caseId)))
        throw new IllegalStateException("Select a scenario already attempted in the current plan.");
    }
    enqueue(
        new Job(
            id,
            action.equals("plan") ? "Ready to Test" : action.endsWith("beta") ? "Run Beta" : "Ready for Beta",
            now(),
            issue,
            demo,
            single ? caseId : null,
            note,
            null));
  }

  synchronized void acceptPush(String key, String deliveryId) {
    if (deliveryId == null || deliveryId.isBlank() || deliveryId.length() > 1024)
      throw new IllegalArgumentException("Push delivery identity is missing or too long.");
    if (DemoWorkflow.KEY.equals(key))
      throw new IllegalArgumentException("Use a project story for a developer push.");
    String id =
        "push:" + key + ":" + UUID.nameUUIDFromBytes(deliveryId.getBytes(StandardCharsets.UTF_8));
    if (received(id + "/plan") && received(id + "/run")) return;
    JiraPoller.Issue issue = knownIssue(key);
    if (issue == null)
      throw new IllegalStateException("Waiting for story " + key + " to become available.");
    if (!problem.isEmpty()) throw new IllegalStateException(problem);
    planAndRun(id, issue, false, null);
  }

  private void planAndRun(String id, JiraPoller.Issue issue, boolean demo, String comment) {
    String time = now();
    enqueue(
        new Job(id + "/plan", "Ready to Test", time, issue, demo, null, comment, null),
        new Job(id + "/run", "Ready for Beta", time, issue, demo, null, comment, id + "/plan"));
  }

  private boolean received(String id) {
    return store.state.handled.contains(id)
        || store.state.queue.stream().anyMatch(q -> q.id().equals(id));
  }

  private void save() {
    try {
      store.save();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private void enqueue(Job... jobs) {
    var added = Arrays.stream(jobs).filter(j -> !received(j.id())).toList();
    if (added.isEmpty()) return;
    store.state.queue.addAll(added);
    try {
      save();
    } catch (UncheckedIOException e) {
      store.state.queue.removeAll(added);
      throw e;
    }
  }

  private void drain() {
    Job j;
    synchronized (this) {
      if (closing || store.state.queue.isEmpty() || !problem.isEmpty()) return;
      j =
          store.state.queue.stream()
              .filter(
                  candidate -> {
                    var p =
                        applicationMemory.profile(
                            ApplicationMemory.project(candidate.story().key()));
                    return p == null || !"Exploring".equals(p.status()) || !p.pages().isEmpty();
                  })
              .findFirst()
              .orElse(null);
      if (j == null) return;
    }
    try {
      if (j.status().equals("Ready to Test")) plan(j);
      else if (j.status().equals("Ready for Beta") || j.status().equals("Run Beta")) execute(j);
      else throw new IllegalArgumentException("Unknown transition: " + j.status());
      synchronized (this) {
        if (!closing && problem.isEmpty()) completeJob(j);
      }
    } catch (Exception e) {
      if (closing || Thread.currentThread().isInterrupted()) return;
      synchronized (this) {
        Story s = story(j);
        s.stage = "Needs attention";
        s.message = message(e);
        if (e instanceof FileSystemException && !(e instanceof NoSuchFileException)) {
          problem =
              "File access interrupted. Close open reports, check folder access and restart to"
                  + " continue: "
                  + message(e);
          return;
        }
        try {
          completeJob(j);
        } catch (IOException storageError) {
          problem = "Saving run state failed. Restore access to the data folder and restart AURA.";
        }
      }
    }
  }

  private synchronized void completeJob(Job j) throws IOException {
    store.state.handled.add(j.id());
    store.state.queue.remove(j);
    try {
      store.save();
    } catch (IOException e) {
      store.state.handled.remove(j.id());
      store.state.queue.addFirst(j);
      problem = "Cannot persist the queue. Check data-folder access and restart AURA.";
      throw e;
    }
  }

  private Story story(Job j) {
    return store.state.stories.computeIfAbsent(
        j.story().key(),
        key -> {
          var s = new Story();
          s.key = key;
          return s;
        });
  }

  private void plan(Job j) throws Exception {
    String history;
    synchronized (this) {
      if (j.id().equals(story(j).lastPlanEvent)) return;
      history = priorHistory(j.story().key());
      if (j.comment() != null && !j.comment().isBlank())
        history += "\nLocal tester comment: " + j.comment();
    }
    String folder = LocalStore.folder(j.story().sprint(), j.story().key());
    Plan newPlan =
        j.demo()
            ? planner.withGuidance(DemoWorkflow.plan(demoOrigin), j.story())
            : planner.prepare(j.story(), history);
    synchronized (this) {
      Story s = story(j);
      String stem = ReportNames.stem(s.key, newPlan.title());
      String destination = folder + "/" + ReportNames.document(stem, "Master");
      String current = s.folder == null ? null : masterPath(s);
      if (s.masterHash != null && !s.masterHash.equals(LocalStore.digest(store.file(current))))
        throw new IOException(
            "The master was edited outside the workspace. Preserve your changes and restore the"
                + " last generated file before replanning.");
      String priorDigest =
          Objects.equals(current, destination) ? s.masterHash : s.previousMasters.get(destination);
      Path target = store.file(destination);
      if (Files.exists(target) && !Objects.equals(priorDigest, LocalStore.digest(target)))
        throw new IOException("A different document already exists at the new story report path.");
      int version = s.planVersion + 1;
      String planFolder = folder + "/Plans/Plan-%03d".formatted(version);
      var planned =
          new Reports.Context(
              s.key,
              newPlan.title(),
              j.story().sprint(),
              newPlan.environment(),
              "",
              "v" + version,
              newPlan.requirement(),
              newPlan.source(),
              j.story().developer(),
              j.story().tester());
      var index = new ArrayList<Reports.CaseRow>();
      for (Scenario c : newPlan.cases()) {
        if (!c.id().matches("TC-[A-Za-z0-9][A-Za-z0-9_-]{0,47}"))
          throw new IOException("Invalid case ID for a scenario document.");
        String doc = planFolder + "/" + ReportNames.document(stem, c.id());
        index.add(row(c, null, relative(folder, doc)));
        Reports.writeCase(
            store.file(doc),
            planned,
            row(c, null, ""),
            new BrowserChecks.Outcome("NOT RUN", "", List.of()));
      }
      Path stagedMaster = store.file(folder + "/.Master-next.docx");
      Reports.writeMaster(stagedMaster, planned, index);
      String stagedHash = LocalStore.digest(stagedMaster);
      if (current != null && !current.equals(destination) && s.masterHash != null)
        s.previousMasters.put(current, s.masterHash);
      s.masterHash = Files.exists(target) ? priorDigest : null;
      s.documentStem = stem;
      if (j.comment() != null && !j.comment().isBlank()) s.comment = j.comment();
      s.folder = folder;
      s.planFolder = planFolder;
      s.developer = j.story().developer();
      s.tester = j.story().tester();
      s.sprint = j.story().sprint();
      s.planVersion = version;
      s.plan = newPlan;
      s.stage = "Planned";
      s.message = newPlan.source();
      s.lastPlanEvent = j.id();
      s.pendingMasterHash = stagedHash;
      store.save();
      finishMasterWrite(s);
    }
  }

  private String priorHistory(String key) {
    StringBuilder history = new StringBuilder();
    // Scope earlier observations to the same Jira project. A prior pass/failure is evidence for
    // that run only.
    String project = key.split("-", 2)[0] + "-";
    var app = applicationMemory.profile(ApplicationMemory.project(key));
    for (Story s :
        store.state.stories.values().stream()
            .filter(s -> s.key.startsWith(project) && !s.key.equals(DemoWorkflow.KEY))
            .sorted(Comparator.comparing(s -> !key.equals(s.key)))
            .toList())
      for (Run r : s.runs.reversed()) {
        if (app != null
            && (!app.matches(r.origin, r.environment)
                || s.plan == null
                || !app.profileId().equals(s.plan.applicationProfileId())
                || r.version != s.planVersion)) continue;
        for (var e : r.results.entrySet()) {
          history
              .append(s.key)
              .append(" ")
              .append(r.id)
              .append(" ")
              .append(r.environment)
              .append(" ")
              .append(r.titles.getOrDefault(e.getKey(), e.getKey()))
              .append(" ")
              .append(e.getValue().status())
              .append(": ")
              .append(app == null ? e.getValue().summary() : "Recorded browser result")
              .append("\n");
          if (history.length() >= 3500) return history.toString();
        }
      }
    return history.toString();
  }

  private static String masterPath(Story s) {
    return s.folder + "/" + ReportNames.document(s.documentStem, "Master");
  }

  // A full run begins a fresh result set. A single-case retry replaces only that case
  // after its evidence is committed. Earlier attempts remain in the history.
  private static Map<String, Result> currentResults(Story s) {
    Run last=s.latest();
    if(s.plan==null) return Map.of();
    return currentResults(s,last!=null && last.version==s.planVersion?last.environment:s.plan.environment());
  }
  private static Map<String, Result> currentResults(Story s,String environment) {
    var latest = new LinkedHashMap<String, Result>();
    for (Run run : s.runs) {
      if (run.version != s.planVersion || !Objects.equals(run.environment,environment)) continue;
      if (run.caseId == null) latest.clear();
      latest.putAll(run.results);
    }
    return latest;
  }

  private void execute(Job j) throws Exception {
    Story s;
    Run run;
    List<String> ids;
    synchronized (this) {
      s = story(j);
      run = s.runs.stream().filter(r -> j.id().equals(r.eventId)).findFirst().orElse(null);
      if (run != null && run.finishedAt != null) return;
      if (s.plan == null || s.masterHash == null)
        throw new IOException(
            "No saved master for this story. A Ready to Test transition must create a plan.");
      if (j.demo() && !demoOrigin.equals(s.plan.origin()))
        throw new IOException(
            "The local demo port changed. Create the demo plan on the current port before running"
                + " it.");
      if (!matches(s, j.story()) || (j.id().startsWith("local:") && !matches(s, knownIssue(s.key))))
        throw new IOException(
            "The story title, requirements or sprint changed since planning. Create a current"
                + " plan.");
      if (j.requiredPlanEvent() != null && !j.requiredPlanEvent().equals(s.lastPlanEvent))
        throw new IOException(
            "The plan for this validation was not created. A previous plan cannot be used for this"
                + " run.");
      if (!planner.guidanceMatches(s.key, s.plan)) throw new IOException(GUIDANCE_CHANGED);
      if (!planner.targetCurrent(s.key, s.plan))
        throw new IOException("The project application target changed. Create a new plan.");
      Path master = store.file(masterPath(s));
      if (!s.masterHash.equals(LocalStore.digest(master)))
        throw new IOException(
            "The master changed outside AURA. Preserve the edit and replan before execution.");
      ids = Reports.readMasterIds(master);
      if (!ids.equals(s.plan.cases().stream().map(Scenario::id).toList()))
        throw new IOException("Master case IDs do not match the saved plan.");
      boolean beta = j.status().equals("Run Beta") || j.id().endsWith("/Ready for Beta");
      String environment=beta?"BETA":s.plan.environment();
      String origin=beta?targets.betaOrigin(ApplicationMemory.project(s.key),s.plan.origin()):s.plan.origin();
      if(run!=null && run.origin==null && !beta){run.origin=origin;run.environment=environment;}
      if(run!=null && !Objects.equals(run.origin,origin)) throw new IOException("The target changed during execution. Review the interrupted run.");
      if (j.caseId() != null) {
        if (!ids.contains(j.caseId()))
          throw new IOException(
              "The scenario no longer exists in the current plan.");
        ids = List.of(j.caseId());
      }
      if (run == null) {
        run = new Run();
        run.caseId = j.caseId();
        run.documentStem = ReportNames.stem(s.key, s.plan.title());
        run.comment = j.comment();
        if (j.comment() != null && !j.comment().isBlank()) s.comment = j.comment();
        run.id = "Run-%03d".formatted(s.runs.size() + 1);
        run.folder = s.folder + "/" + run.id;
        run.startedAt = now();
        run.eventId = j.id();
        run.version = s.planVersion;
        run.environment = environment;
        run.origin = origin;
        run.plannedTotal = ids.size();
        for (var c : s.plan.cases()) if (ids.contains(c.id())) run.titles.put(c.id(), c.title());
        Files.createDirectories(store.file(run.folder));
        s.runs.add(run);
      }
      s.stage = "Testing";
      s.message =
          j.caseId() == null
              ? "Executing saved master " + run.id
              : "Running " + j.caseId() + " · " + run.id;
      store.save();
    }
    var recipes = new LinkedHashMap<String, Scenario>();
    s.plan.cases().forEach(c -> recipes.put(c.id(), c));
    for (String id : ids) {
      if (closing) return;
      if (run.results.containsKey(id)) continue;
      Scenario c = recipes.get(id);
      boolean uncertain;
      Evidence evidence;
      synchronized (this) {
        uncertain = id.equals(run.inFlight);
        evidence = run.pending;
        if (evidence != null && !id.equals(evidence.caseId()))
          throw new IOException("A different scenario has pending evidence.");
        run.inFlight = id;
        s.message = "Running " + id + " · " + c.title();
        store.save();
      }
      if (evidence == null) {
        long started = System.currentTimeMillis();
        BrowserChecks.Outcome outcome = performCase(j, s, run, c, uncertain);
        // A stopped process may have completed a data-changing step without recording its outcome.
        // Save completed outcomes before reporting, so a renderer or disk failure does not replay
        // it.
        evidence =
            new Evidence(
                id, outcome, uncertain ? 0 : started, uncertain ? 0 : System.currentTimeMillis());
        synchronized (this) {
          run.pending = evidence;
          store.save();
        }
      }
      if (closing) return;

      var outcome = evidence.outcome();
      Result result;
      try {
        var info = context(s, run);

        String html =
            AllureEvidence.write(
                store.file(run.folder), info, c, outcome, evidence.start(), evidence.stop());
        result = new Result(outcome.status(), outcome.detail(), "", run.folder + "/" + html);
        applicationMemory.learn(
            s.plan.applicationProfileId(),
            s.key,
            run.id,
            id,
            run.origin,
            run.environment,
            outcome,
            Instant.ofEpochMilli(evidence.stop()).toString());
      } catch (IOException | RuntimeException error) {
        synchronized (this) {
          problem =
              "Could not finish the report for "
                  + id
                  + ". "
                  + message(error)
                  + " Restore access and restart to resume from the recorded outcome.";
          s.message = problem;
          store.save();
        }
        return;
      }
      synchronized (this) {
        run.results.put(id, result);
        run.pending = null;
        run.inFlight = null;
        // Commit the case first. Refreshing the human-readable master is resumable.
        store.save();
        writeMaster(s, run);
        store.save();
      }
    }
    synchronized (this) {
      String summary = run.folder + "/" + ReportNames.document(run.documentStem, "Run-summary");
      Reports.writeMaster(store.file(summary), context(s, run), rows(s, run, run.folder));
      run.summaryDoc = summary;
      run.finishedAt = now();
      s.stage =
          currentResults(s).size() == s.plan.cases().size()
                  && currentResults(s).values().stream().allMatch(r -> r.status().equals("PASS"))
              ? "Complete"
              : "Needs attention";
      s.message = run.id + " finished. Open the case documents for the evidence.";
      writeMaster(s, run);
      store.save();
    }
  }

  private BrowserChecks.Outcome performCase(Job j, Story s, Run run, Scenario c, boolean uncertain)
      throws IOException {
    if (uncertain) {
      String detail =
          "The workspace stopped during this case. Its last action is uncertain; inspect the record"
              + " before a retest.";
      Path prior = store.file(run.folder + "/" + ReportNames.document(run.documentStem, c.id()));
      if (Files.isRegularFile(prior)) {
        Path archived =
            prior.resolveSibling(c.id() + "-interrupted-" + UUID.randomUUID() + ".docx");
        Files.move(prior, archived);
        detail += " Earlier evidence: " + archived.getFileName();
      }
      return blocked(detail);
    }
    if (c.recipe().isEmpty())
      return blocked(
          "Manual scenario. Configure its browser steps and confirm its expected result, then"
              + " replan.");
    try {
      var app = planner.boundProfile(s.key, s.plan);
      boolean learned = ApplicationPlanning.isLearned(c);
      if (!planner.targetCurrent(s.key, s.plan)
          || (learned && !ApplicationPlanning.valid(c, app))
          || (!j.demo() && !planner.stillApproved(s.key, s.plan)))
        return blocked(
            "The local workflow or permissions changed after planning. Replan against the current"
                + " mapping.");
      var outcome =
          BrowserChecks.run(
              Planner.validateOrigin(run.origin),
              s.plan.allowChanges() && !learned,
              c.recipe(),
              store.file(run.folder + "/Screenshots/" + c.id()),
              app == null || !app.matches(run.origin, run.environment) ? null : URI.create(app.startUrl()),
              c.title(), app == null ? "" : planner.guidance.rules(ApplicationMemory.project(s.key)).projectKnowledge());
      if (ApplicationPlanning.BASELINE.equals(c.category()) && "FAIL".equals(outcome.status())) {
        var steps = new ArrayList<>(outcome.steps());
        var last = steps.removeLast();
        String detail =
            "Observed UI changed. Confirm the current application baseline before treating this as"
                + " a product defect. "
                + last.actual();
        steps.add(
            new BrowserChecks.StepResult(
                last.step(),
                detail,
                "BLOCKED",
                last.screenshot(),
                last.label(),
                last.startMillis(),
                last.stopMillis()));
        return new BrowserChecks.Outcome("BLOCKED", detail, steps, outcome.visits());
      }
      return outcome;
    } catch (IOException | IllegalArgumentException configError) {
      return blocked(
          "The target or local workflow could not be read. Check workflows.json before retesting.");
    }
  }

  private void writeMaster(Story s, Run run) throws IOException {
    Path master = store.file(masterPath(s));
    Files.createDirectories(master.getParent());
    Path next = store.file(s.folder + "/.Master-next.docx");
    Reports.writeMaster(next, context(s, run), rows(s, run, s.folder));
    s.pendingMasterHash = LocalStore.digest(next);
    store.save();
    finishMasterWrite(s);
  }

  /**
   * Journal the new digest before swapping the Word document. Recover either side of a power loss.
   */
  private void finishMasterWrite(Story s) throws IOException {
    Path master = store.file(masterPath(s)), next = store.file(s.folder + "/.Master-next.docx");
    String actual = Files.exists(master) ? LocalStore.digest(master) : null;
    if (!s.pendingMasterHash.equals(actual)) {
      if (!Objects.equals(actual, s.masterHash)
          || !Files.isRegularFile(next)
          || !s.pendingMasterHash.equals(LocalStore.digest(next)))
        throw new IOException(
            "Cannot safely reconcile Master.docx. Preserve the files in "
                + s.folder
                + " before restoring the saved version.");
      try {
        Files.move(
            next, master, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(next, master, StandardCopyOption.REPLACE_EXISTING);
      }
    }
    s.masterHash = s.pendingMasterHash;
    s.pendingMasterHash = null;
    store.save();
  }

  private List<Reports.CaseRow> rows(Story s, Run r, String base) {
    boolean master = base.equals(s.folder);
    Map<String, Result> results = r == null ? Map.of() : master ? currentResults(s) : r.results;
    return s.plan.cases().stream()
        .filter(c -> master || r == null || r.caseId == null || c.id().equals(r.caseId))
        .map(
            c -> {
              Result v = results.get(c.id());
              String path = v != null ? Objects.requireNonNullElse(v.allure(),v.doc()) : master ? plannedDoc(s, c) : "";
              return row(c, v, path.isEmpty() ? "" : relative(base, path));
            })
        .toList();
  }

  private static String relative(String base, String path) {
    return Path.of(base).relativize(Path.of(path)).toString().replace('\\', '/');
  }

  private static String plannedDoc(Story s, Scenario c) {
    return s.planFolder == null
        ? ""
        : s.planFolder + "/" + ReportNames.document(s.documentStem, c.id());
  }

  private static Reports.CaseRow row(Scenario c, Result r, String link) {
    return new Reports.CaseRow(
        c.id(),
        c.title(),
        c.category(),
        c.steps(),
        c.expected(),
        r == null ? "NOT RUN" : r.status(),
        r == null ? "" : r.summary(),
        link);
  }

  private static Reports.Context context(Story s, Run r) {
    return new Reports.Context(
        s.key,
        s.plan.title(),
        s.sprint,
        r == null ? s.plan.environment() : r.environment,
        r == null ? "Planning" : r.id,
        "v" + s.planVersion,
        s.plan.requirement(),
        s.plan.source(),
        s.developer,
        s.tester);
  }

  private static BrowserChecks.Outcome blocked(String detail) {
    return new BrowserChecks.Outcome("BLOCKED", detail, List.of());
  }

  private static String now() {
    return Instant.now().toString();
  }

  private static String message(Exception e) {
    String m = e.getMessage();
    return m == null ? e.getClass().getSimpleName() : m;
  }

  private static String url(String path) {
    return "/api/document?path=" + URLEncoder.encode(path, StandardCharsets.UTF_8);
  }

  synchronized Path document(String name) throws IOException {
    if (name == null || name.isBlank()) throw new FileNotFoundException();
    boolean permitted =
        store.state.stories.values().stream()
            .anyMatch(
                s ->
                    (s.plan != null
                            && (masterPath(s).equals(name)
                                || (s.planFolder != null
                                    && s.plan.cases().stream()
                                        .anyMatch(c -> plannedDoc(s, c).equals(name)))))
                        || s.previousMasters.containsKey(name)
                        || s.runs.stream()
                            .anyMatch(
                                r ->
                                    Objects.equals(r.summaryDoc, name)
                                        || r.results.values().stream()
                                            .anyMatch(v -> v.doc().equals(name))));
    if (!permitted) throw new FileNotFoundException();
    Path p = store.file(name);
    if (!Files.isRegularFile(p)) throw new FileNotFoundException();
    return p;
  }

  private static String allureUrl(Result r) {
    return r == null || r.allure() == null
        ? ""
        : "/api/allure?path=" + URLEncoder.encode(r.allure(), StandardCharsets.UTF_8);
  }

  synchronized Path allureDocument(String name) throws IOException {
    if (name == null
        || !name.endsWith(".html")
        || store.state.stories.values().stream()
            .flatMap(s -> s.runs.stream())
            .flatMap(r -> r.results.values().stream())
            .noneMatch(v -> name.equals(v.allure()))) throw new FileNotFoundException();
    Path p = store.file(name);
    if (!Files.isRegularFile(p)) throw new FileNotFoundException();
    return p;
  }

  synchronized Map<String, Object> dashboard(Map<String, ?> jira) {
    var stories = new ArrayList<Map<String, Object>>();
    Map<String, String> revisions;
    try {
      revisions = planner.guidance.revisions(store.state.stories.keySet());
    } catch (IOException error) {
      revisions = Map.of();
    }
    for (Story s : store.state.stories.values()) {
      var view = new LinkedHashMap<String, Object>();
      JiraPoller.Issue issue = knownIssue(s.key);
      boolean queued = store.state.queue.stream().anyMatch(j -> j.story().key().equals(s.key));
      var results = currentResults(s);
      String replanReason = "";
      if (s.plan != null) {
        if (!matches(s, issue))
          replanReason =
              "The story changed. Create a plan for its current title, requirements and sprint.";
        else if (!planner.targetCurrent(s.key, s.plan))
          replanReason = "The project application target changed. Create a new plan.";
        else if (!revisions.containsKey(s.key)) replanReason = GUIDANCE_UNAVAILABLE;
        else if (!revisions.get(s.key).equals(Objects.toString(s.plan.guidanceVersion(), "")))
          replanReason = GUIDANCE_CHANGED;
      }
      boolean canRun = s.plan != null && replanReason.isEmpty() && !queued;
      view.put("key", s.key);
      view.put("queued", queued);
      view.put("canPlan", issue != null && !queued);
      view.put("canRun", canRun);
      view.put("needsReplan", !replanReason.isEmpty());
      view.put("replanReason", replanReason);
      view.put("requirement", issue == null ? "" : requirement(issue));
      view.put("planSource", s.plan == null ? "" : s.plan.source());
      view.put(
          "applicationReferences", s.plan == null ? List.of() : s.plan.applicationReferences());
      view.put("comment", Objects.toString(s.comment, ""));
      view.put("origin", s.local ? "Local" : DemoWorkflow.KEY.equals(s.key) ? "Demo" : "Jira");
      view.put("title", issue == null ? s.key : issue.summary());
      view.put("stage", s.stage);
      view.put("sprint", issue == null ? s.sprint : issue.sprint());
      view.put("message", s.message);
      view.put("planVersion", s.planVersion);
      view.put("environment", s.plan == null ? "" : s.plan.environment());
      view.put("masterUrl", s.masterHash == null ? "" : url(masterPath(s)));
      var cases = new ArrayList<Object>();
      if (s.plan != null)
        for (var c : s.plan.cases()) {
          var r = results.get(c.id());
          var item =
              new LinkedHashMap<String, Object>(
                  Map.of(
                      "id",
                      c.id(),
                      "title",
                      c.title(),
                      "category",
                      Objects.toString(c.category(), ""),
                      "status",
                      r == null ? "NOT RUN" : r.status(),
                      "summary",
                      r == null ? "" : r.summary(),
                      "suggestion",
                      r == null ? "" : Planner.developerSuggestion(c, r),
                      "planUrl",
                      s.planFolder == null ? "" : url(plannedDoc(s, c)),
                      "allureUrl",
                      allureUrl(r),
                      "canRetry",
                      r != null && canRun,
                      "reportUrl",
                      r == null || r.doc().isEmpty() ? "" : url(r.doc())));
          item.put("automated", !c.recipe().isEmpty());
          cases.add(item);
        }
      view.put("cases", cases);
      var scenarios = new HashMap<String, Scenario>();
      if (s.plan != null) s.plan.cases().forEach(c -> scenarios.put(c.id(), c));
      var runs = new ArrayList<Object>();
      for (var r : s.runs.reversed()) {
        var counts = new LinkedHashMap<String, Integer>();
        for (String status : List.of("PASS", "FAIL", "BLOCKED", "NOT RUN")) counts.put(status, 0);
        r.results.values().forEach(v -> counts.merge(v.status(), 1, Integer::sum));
        counts.put("NOT RUN", Math.max(0, r.plannedTotal - r.results.size()));
        var rv = new LinkedHashMap<String, Object>();
        rv.put("id", r.id);
        rv.put("environment",r.environment);
        rv.put("planVersion",r.version);
        rv.put("caseId", Objects.toString(r.caseId, ""));
        rv.put("comment", Objects.toString(r.comment, ""));
        rv.put("startedAt", r.startedAt);
        rv.put("finishedAt", r.finishedAt);
        rv.put(
            "status",
            r.finishedAt == null
                ? "Testing"
                : (counts.get("FAIL") + counts.get("BLOCKED") > 0
                    ? "Needs attention"
                    : "Complete"));
        rv.put("counts", counts);
        rv.put("summaryUrl", r.summaryDoc == null ? "" : url(r.summaryDoc));
        rv.put(
            "cases",
            r.results.entrySet().stream()
                .map(
                    e ->
                        Map.of(
                            "id",
                            e.getKey(),
                            "title",
                            r.titles.getOrDefault(e.getKey(), e.getKey()),
                            "status",
                            e.getValue().status(),
                            "summary", Objects.toString(e.getValue().summary(),""),
                            "suggestion", Planner.developerSuggestion(
                                r.version == s.planVersion ? scenarios.get(e.getKey()) : null, e.getValue()),
                            "architectReview", Planner.architectReview(
                                r.titles.getOrDefault(e.getKey(), ""), e.getValue()),
                            "allureUrl",
                            allureUrl(e.getValue()),
                            "reportUrl",
                            e.getValue().doc().isEmpty() ? "" : url(e.getValue().doc())))
                .toList());
        runs.add(rv);
      }
      view.put("runs", runs);
      stories.add(view);
    }
    return Map.of(
        "stories",
        stories,
        "busy",
        !store.state.queue.isEmpty(),
        "jira",
        jira,
        "demoKey",
        DemoWorkflow.KEY,
        "message",
        problem);
  }

  @Override
  public void close() throws IOException {
    closing = true;
    worker.shutdown();
    try {
      if (!worker.awaitTermination(12, TimeUnit.SECONDS)) {
        worker.shutdownNow();
        if (!worker.awaitTermination(5, TimeUnit.SECONDS)) return;
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return;
    }
    store.close();
  }
}
