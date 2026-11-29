package local.aura.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.*;
import java.net.URI;
import java.nio.file.*;
import java.util.*;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.web.context.WebServerApplicationContext;
import org.springframework.context.event.EventListener;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

@SpringBootApplication
public class Aura {
  public static void main(String[] args) {
    SpringApplication.run(Aura.class, args);
  }
}

@RestController
class Api {
  private final ObjectMapper json;
  private volatile Engine engine;
  private JiraPoller jira;
  private PushWatcher git;
  private Planner configuration;
  private ApplicationDiscovery discovery;

  Api(ObjectMapper json) {
    this.json = json;
  }

  @EventListener(ApplicationReadyEvent.class)
  public synchronized void open(ApplicationReadyEvent event) throws IOException {
    int port =
        ((WebServerApplicationContext) event.getApplicationContext()).getWebServer().getPort();
    Path root =
        Path.of(
            System.getenv()
                .getOrDefault(
                    "AURA_HOME", Path.of(System.getProperty("user.home"), "AURA-Data").toString()));
    var runner =
        new Engine(root, json, "http://127.0.0.1:" + port, System.getenv("AURA_LOCAL_MODEL"));
    jira = new JiraPoller(runner.store.root, json, runner::accept);
    jira.onStory(runner::registerStory);
    git = new PushWatcher(runner.store.root, json, runner::acceptPush);
    configuration =
        new Planner(json, runner.store.root.resolve("workflows.json"), null, runner.applicationMemory());
    discovery = new ApplicationDiscovery(runner.applicationMemory(), ApplicationExplorer::explore);
    for (var profile : runner.applicationMemory().profiles()) configuration.guidance.ensureMarkdown(profile.projectKey());
    discovery.resume();
    engine = runner;
    runner.start();
    jira.start();
    git.start();
  }

  private Engine runner() {
    if (engine == null)
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Starting local workspace");
    return engine;
  }

  @GetMapping("/api/health")
  Map<String, String> health() {
    runner();
    return Map.of("status", "UP", "application", "AURA", "name", "VyuhaTrace");
  }

  record ExploreRequest(String projectKey, String url, String environment, String betaUrl) {}

  @GetMapping("/api/applications")
  Map<String, Object> applications() throws IOException {
    var profiles=runner().applicationMemory().profiles();
    var targets=new java.util.HashMap<String,String>();
    for(var p:profiles) targets.put(p.projectKey(),runner().targets.read(p.projectKey()).beta());
    return Map.of("applications",profiles,"betaUrls",targets);
  }

  @PostMapping(value = "/api/applications/explore", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<?> explore(@RequestBody ExploreRequest input) throws IOException {
    runner();
    String beta=input.betaUrl();
    if(beta!=null && beta.isBlank() && runner().applicationMemory().profile(input.projectKey())==null)
      beta=runner().targets.read(input.projectKey()).beta();
    var pair = EnvironmentTargets.validate(input.url(), beta);
    String key = discovery.start(input.projectKey(), input.url(), input.environment());
    if(input.betaUrl()!=null) runner().targets.save(key,pair);
    configuration.guidance.ensureMarkdown(key);
    return ResponseEntity.accepted().body(Map.of("projectKey", key, "status", "Exploring"));
  }

  private void requireApplication(String project) {
    if (runner().applicationMemory().profile(project) == null)
      throw new IllegalArgumentException("Explore an application for this project first.");
  }

  @GetMapping("/api/applications/{project}/rules")
  GuidanceStore.ProjectRules applicationRules(@PathVariable String project) throws IOException {
    requireApplication(project);
    return configuration.guidance.rules(project);
  }

  @PutMapping(
      value = "/api/applications/{project}/rules",
      consumes = MediaType.APPLICATION_JSON_VALUE)
  GuidanceStore.ProjectRules saveApplicationRules(
      @PathVariable String project, @RequestBody GuidanceStore.ProjectRules rules)
      throws IOException {
    requireApplication(project);
    return configuration.guidance.saveRules(project, rules);
  }

  @GetMapping("/api/dashboard")
  Map<String, Object> dashboard() {
    var data = new LinkedHashMap<>(runner().dashboard(jira.status()));
    data.put("git", git.status());
    return data;
  }

  record StoryAction(String action, String caseId, String comment, String requestId) {}

  record NewStory(String key, String title, String sprint, String requirements) {}

  @PostMapping(value = "/api/stories/{key}/actions", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<?> action(@PathVariable String key, @RequestBody StoryAction input)
      throws IOException {
    runner().request(key, input.action(), input.caseId(), input.comment(), input.requestId());
    return ResponseEntity.accepted().body(Map.of("queued", true));
  }

  @PostMapping(value = "/api/local-stories", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<?> addStory(@RequestBody NewStory s) throws IOException {
    String key = Objects.toString(s.key(), "").strip().toUpperCase(Locale.ROOT);
    if (!key.matches("[A-Z][A-Z0-9_]{0,24}-[1-9][0-9]{0,12}")
        || s.title() == null
        || s.title().isBlank()
        || s.title().length() > 400
        || s.sprint() == null
        || s.sprint().isBlank()
        || s.sprint().length() > 90
        || s.requirements() == null
        || s.requirements().isBlank()
        || s.requirements().length() > 40000)
      throw new IllegalArgumentException(
          "Enter a story key such as TEAM-123, its title, sprint and requirements.");
    runner()
        .addLocalStory(
            new JiraPoller.Issue(
                key, s.title().strip(), "", s.requirements().strip(), s.sprint().strip()));
    return ResponseEntity.status(201).body(Map.of("key", key));
  }

  @PostMapping(value = "/api/jira/check", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<?> checkJira() {
    runner();
    return ResponseEntity.accepted().body(Map.of("queued", jira.checkNow()));
  }

  private String knownTitle(String key) {
    var engine = runner();
    synchronized (engine) {
      if (DemoWorkflow.KEY.equals(key)) return DemoWorkflow.ISSUE.summary();
      var s = engine.store.state.stories.get(key);
      if (s == null) throw new IllegalArgumentException("Choose a story from this workspace.");
      return s.issue != null ? s.issue.summary() : s.plan != null ? s.plan.title() : key;
    }
  }

  private Map<String, Object> guidanceView(
      String key, GuidanceStore.Edit edit, Planner.Mapping mapping) {
    return Map.of(
        "targetConfigured",
        DemoWorkflow.KEY.equals(key) || mapping != null,
        "projectKnowledge",
        edit.projectKnowledge(),
        "storyKnowledge",
        edit.storyKnowledge(),
        "scenarios",
        edit.scenarios(),
        "revision",
        edit.revision(),
        "actions",
        mapping == null
            ? List.of()
            : mapping.actions().stream()
                .map(
                    a ->
                        Map.of(
                            "id",
                            a.id(),
                            "description",
                            Objects.toString(a.description(), ""),
                            "expected",
                            Objects.toString(a.expected(), "")))
                .toList());
  }

  @GetMapping("/api/stories/{key}/guidance")
  Map<String, Object> guidance(@PathVariable String key) throws IOException {
    String title = knownTitle(key);
    return guidanceView(
        key, configuration.guidance.read(key), configuration.match(key, title).orElse(null));
  }

  @PutMapping(value = "/api/stories/{key}/guidance", consumes = MediaType.APPLICATION_JSON_VALUE)
  Map<String, Object> saveGuidance(@PathVariable String key, @RequestBody GuidanceStore.Edit input)
      throws IOException {
    String title = knownTitle(key);
    var mapping = configuration.match(key, title).orElse(null);
    if (input.scenarios() != null)
      for (var extra : input.scenarios())
        if (extra != null
            && !extra.actionIds().isEmpty()
            && Planner.approvedActions(mapping, extra.actionIds(), extra.expected()).isEmpty())
          throw new IllegalArgumentException(
              "Check the action order for "
                  + extra.title()
                  + ". Start by opening the page and end with the action whose expected result"
                  + " matches this scenario.");
    return guidanceView(key, configuration.guidance.save(key, input), mapping);
  }

  @PostMapping(value = "/api/stories/{key}/test-page", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<?> connectTestPage(@PathVariable String key, @RequestBody Planner.TestPage page)
      throws IOException {
    configuration.connectTestPage(key, knownTitle(key), page);
    return ResponseEntity.status(201).body(guidance(key));
  }

  @ExceptionHandler(IllegalArgumentException.class)
  ResponseEntity<?> invalid(IllegalArgumentException e) {
    return ResponseEntity.badRequest()
        .body(Map.of("message", Objects.toString(e.getMessage(), "Invalid request.")));
  }

  @ExceptionHandler(IllegalStateException.class)
  ResponseEntity<?> conflict(IllegalStateException e) {
    return ResponseEntity.status(409)
        .body(
            Map.of(
                "message",
                Objects.toString(e.getMessage(), "Story changed. Refresh the dashboard.")));
  }

  @GetMapping("/api/allure")
  ResponseEntity<?> allure(@RequestParam String path) throws IOException {
    try {
      return ResponseEntity.ok()
          .cacheControl(CacheControl.noStore())
          .contentType(MediaType.TEXT_HTML)
          .body(new FileSystemResource(runner().allureDocument(path)));
    } catch (FileNotFoundException absent) {
      return ResponseEntity.notFound().build();
    }
  }

  @PostMapping(value = "/api/demo/{action}", consumes = MediaType.APPLICATION_JSON_VALUE)
  ResponseEntity<?> demo(@PathVariable String action) {
    if (!Set.of("plan", "run").contains(action)) return ResponseEntity.notFound().build();
    try {
      runner().demo(action.equals("run"));
      return ResponseEntity.accepted().body(Map.of("queued", true));
    } catch (IllegalStateException e) {
      return ResponseEntity.status(409).body(Map.of("message", e.getMessage()));
    }
  }

  @GetMapping("/api/document")
  ResponseEntity<?> document(@RequestParam String path) throws IOException {
    try {
      Path file = runner().document(path);
      return ResponseEntity.ok()
          .cacheControl(CacheControl.noStore())
          .contentType(
              MediaType.parseMediaType(
                  "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
          .header(
              HttpHeaders.CONTENT_DISPOSITION,
              ContentDisposition.attachment()
                  .filename(file.getFileName().toString(), java.nio.charset.StandardCharsets.UTF_8)
                  .build()
                  .toString())
          .body(new FileSystemResource(file));
    } catch (FileNotFoundException e) {
      return ResponseEntity.notFound().build();
    }
  }

  @PreDestroy
  synchronized void close() throws IOException {
    if (jira != null) jira.close();
    if (git != null) git.close();
    if (discovery != null) discovery.close();
    if (engine != null) engine.close();
  }
}

@Component
class LocalOnly extends OncePerRequestFilter {
  private static final Set<String> LOCAL = Set.of("127.0.0.1", "localhost", "[::1]");

  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    if (!LOCAL.contains(req.getServerName())
        || "cross-site".equalsIgnoreCase(req.getHeader("Sec-Fetch-Site"))) {
      res.sendError(403);
      return;
    }
    String origin = req.getHeader("Origin");
    if (origin != null) {
      try {
        var u = URI.create(origin);
        if (!"http".equals(u.getScheme())
            || !LOCAL.contains(Objects.toString(u.getHost(), ""))
            || !(u.getPort() == req.getLocalPort() || u.getPort() == 5173)) {
          res.sendError(403);
          return;
        }
      } catch (IllegalArgumentException invalid) {
        res.sendError(403);
        return;
      }
    }
    res.setHeader("X-Content-Type-Options", "nosniff");
    res.setHeader("Referrer-Policy", "no-referrer");
    res.setHeader("X-Frame-Options", "DENY");
    chain.doFilter(req, res);
  }
}
