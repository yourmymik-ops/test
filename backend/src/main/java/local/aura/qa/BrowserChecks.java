package local.aura.qa;

import static com.microsoft.playwright.assertions.PlaywrightAssertions.assertThat;

import com.microsoft.playwright.APIResponse;
import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.Route;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import com.microsoft.playwright.options.WaitUntilState;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/** Executes only the operator's configured browser recipes, in a fresh context per case. */
public final class BrowserChecks {
  private BrowserChecks() {}

  public record Step(String action, String locator, String value, String expected) {}

  public record StepResult(
      Step step,
      String actual,
      String status,
      String screenshot,
      String label,
      long startMillis,
      long stopMillis) {
    public StepResult(Step step, String actual, String status, String screenshot, String label) {
      this(step, actual, status, screenshot, label, 0, 0);
    }

    public StepResult(Step step, String actual, String status, String screenshot) {
      this(step, actual, status, screenshot, "");
    }
  }

  public record Visit(ApplicationExplorer.PageFact page, List<String> checks) {}

  public record Outcome(String status, String detail, List<StepResult> steps, List<Visit> visits) {
    public Outcome(String status, String detail, List<StepResult> steps) {
      this(status, detail, steps, List.of());
    }

    public Outcome {
      steps = List.copyOf(steps);
      visits = visits == null ? List.of() : List.copyOf(visits);
    }
  }

  private static final Set<String> ACTIONS =
      Set.of(
          "OPEN",
          "CLICK",
          "FILL",
          "SELECT",
          "DRAG",
          "PRESS",
          "RELOAD",
          "ASSERT_CONTROL",
          "ASSERT_TEXT",
          "ASSERT_VALUE",
          "ASSERT_COUNT",
          "ASSERT_VISIBLE",
          "ASSERT_DISABLED");
  private static final Set<String> INTERACTIONS =
      Set.of("CLICK", "FILL", "SELECT", "DRAG", "PRESS");
  private static final Set<String> KEYS =
      Set.of(
          "Enter",
          "Space",
          "Escape",
          "Tab",
          "ArrowUp",
          "ArrowDown",
          "ArrowLeft",
          "ArrowRight",
          "Home",
          "End");
  private static final double TIMEOUT_MS = 7_000;

  public static Outcome run(
      URI approvedOrigin, boolean allowChanges, List<Step> recipe, Path screenshotsDir) {
    return run(approvedOrigin, allowChanges, recipe, screenshotsDir, null);
  }

  static Outcome run(
      URI approvedOrigin,
      boolean allowChanges,
      List<Step> recipe,
      Path screenshotsDir,
      URI learnAt) {
    return run(approvedOrigin, allowChanges, recipe, screenshotsDir, learnAt, "", "");
  }

  static Outcome run(URI approvedOrigin, boolean allowChanges, List<Step> recipe, Path screenshotsDir,
      URI learnAt, String title, String rules) {
    List<StepResult> results = new ArrayList<>();
    var visits = new LinkedHashMap<String, Visit>();
    try {
      validate(approvedOrigin, allowChanges, recipe);
      Files.createDirectories(screenshotsDir);
      var driver =
          new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1"));
      try (Playwright pw = Playwright.create(driver)) {
        var launch = new BrowserType.LaunchOptions().setHeadless(false).setTimeout(30_000);
        String executable = System.getenv("AURA_CHROMIUM_PATH");
        if (executable != null && !executable.isBlank())
          launch.setExecutablePath(Path.of(executable));
        try (Browser browser = pw.chromium().launch(launch)) {
          var options =
              new Browser.NewContextOptions()
                  .setViewportSize(1280, 800)
                  .setAcceptDownloads(false)
                  .setServiceWorkers(ServiceWorkerPolicy.BLOCK);
          String state = System.getenv("AURA_BROWSER_STATE_PATH");
          if (state != null && !state.isBlank()) {
            Path stateFile = Path.of(state);
            if (!Files.isRegularFile(stateFile) || !Files.isReadable(stateFile))
              throw new IllegalArgumentException(
                  "The configured browser session file is unavailable.");
            options.setStorageStatePath(stateFile);
          }
          try (BrowserContext context = browser.newContext(options)) {
            context.setDefaultTimeout(TIMEOUT_MS);
            context.setDefaultNavigationTimeout(15_000);
            var blocked = new AtomicReference<String>();
            URI observedPage =
                !allowChanges
                        && recipe.size() == 2
                        && "ASSERT_CONTROL".equals(recipe.getLast().action())
                    ? target(approvedOrigin, recipe.getFirst().value())
                    : null;
            if (observedPage != null) {
              var requests = new java.util.concurrent.atomic.AtomicInteger();
              context.route(
                  "**/*",
                  route -> ApplicationExplorer.readOnlyRequest(route, observedPage, requests));
            } else {
              context.route(
                  "**/*", route -> routeRequest(route, approvedOrigin, allowChanges, blocked));
            }
            context.routeWebSocket("**/*", socket -> socket.close());
            Page page = context.newPage();
            for (Step step : recipe) {
              StepResult row =
                  runStep(
                      page,
                      step,
                      approvedOrigin,
                      observedPage,
                      blocked,
                      screenshotsDir,
                      results.size() + 1);
              results.add(row);
              if (learnAt != null && !"BLOCKED".equals(row.status()))
                rememberPage(page, learnAt, step, row.status(), visits);
              if (!"PASS".equals(row.status())) {
                String detail = row.actual();
                if ("FAIL".equals(row.status()) && learnAt != null && !rules.isBlank()
                    && step.action().startsWith("ASSERT_") && !"ASSERT_CONTROL".equals(step.action())
                    && !page.isClosed() && sameOrigin(approvedOrigin, URI.create(page.url()))) {
                  try {
                    String finding = followUp(page, approvedOrigin, step, title, rules, allowChanges,
                        blocked, screenshotsDir, results);
                    detail += " Runtime review: " + finding;
                    var visit = visits.get(URI.create(page.url()).getPath());
                    if (visit != null) {
                      var checks = new ArrayList<>(visit.checks());
                      checks.add(0, finding);
                      visits.put(visit.page().path(), new Visit(visit.page(), List.copyOf(checks)));
                    }
                  } catch (RuntimeException unavailable) {
                    detail += " Runtime review: follow-up unavailable; the original assertion failed.";
                  }
                }
                return new Outcome(row.status(), detail, results, List.copyOf(visits.values()));
              }
            }
            return new Outcome(
                "PASS",
                "All configured checks passed in an isolated browser session.",
                results,
                List.copyOf(visits.values()));
          }
        }
      }
    } catch (IOException | RuntimeException e) {
      return new Outcome(
          "BLOCKED",
          "Browser setup or test configuration: " + brief(e),
          results,
          List.copyOf(visits.values()));
    }
  }

  private static String followUp(Page page, URI origin, Step failed, String title, String rules,
      boolean allowChanges, AtomicReference<String> blocked, Path directory, List<StepResult> results) {
    var terms = java.util.Arrays.stream((title + " " + failed.expected()).toLowerCase(Locale.ROOT)
        .split("[^a-z0-9]+")).filter(t -> t.length() >= 4).collect(java.util.stream.Collectors.toSet());
    boolean refresh = !allowChanges && rules.lines().map(line -> line.toLowerCase(Locale.ROOT))
        .anyMatch(line -> line.matches(".*\\b(after|following|on) (a |page )?(refresh|reload)\\b.*")
            && java.util.Arrays.stream(line.split("[^a-z0-9]+")).anyMatch(terms::contains));
    Step probe;
    String reason;
    if (refresh) {
      var reload = runStep(page, new Step("RELOAD", "", "", ""), origin, null, blocked, directory, results.size()+1);
      results.add(reload);
      if (!"PASS".equals(reload.status())) return "Knowledge-based refresh check could not reload the page.";
      probe = failed;
      reason = "Saved guidance mentions this check after refresh. Rechecked " + failed.action() + " after reload";
    } else {
      probe = "ASSERT_VISIBLE".equals(failed.action())
          ? new Step("ASSERT_COUNT", failed.locator(), "", "1")
          : new Step("ASSERT_VISIBLE", failed.locator(), "", "");
      reason = "Investigated the failing control with " + probe.action();
    }
    var result = runStep(page, probe, origin, null, blocked, directory, results.size()+1);
    results.add(result);
    return reason + " · " + result.status() + ".";
  }

  private static void rememberPage(
      Page page, URI start, Step step, String status, Map<String, Visit> visits) {
    try {
      var fact = ApplicationExplorer.observe(page, start);
      if (fact == null || (visits.size() >= 12 && !visits.containsKey(fact.path()))) return;
      var previous = visits.get(fact.path());
      var checks = new ArrayList<String>(previous == null ? List.of() : previous.checks());
      if (step.action().startsWith("ASSERT_")) {
        String label =
            fact.controls().stream()
                .filter(c -> !c.selector().isBlank() && c.selector().equals(step.locator()))
                .map(ApplicationExplorer.Control::label)
                .findFirst()
                .orElse("");
        String check = step.action() + (label.isEmpty() ? "" : " · " + label) + " · " + status;
        if (!checks.contains(check) && checks.size() < 32) checks.add(check);
      }
      visits.put(fact.path(), new Visit(fact, List.copyOf(checks)));
    } catch (RuntimeException ignored) {
      // Learning is supplemental to the test result, including when navigation has just changed.
    }
  }

  static void validate(URI origin, boolean allowChanges, List<Step> steps) {
    if (origin == null
        || origin.getHost() == null
        || origin.getUserInfo() != null
        || !Set.of("http", "https").contains(origin.getScheme().toLowerCase(Locale.ROOT))
        || origin.getQuery() != null
        || origin.getFragment() != null
        || !(origin.getPath().isEmpty() || "/".equals(origin.getPath())))
      throw new IllegalArgumentException(
          "Configure a single HTTP(S) origin with no path or credentials.");
    if (steps == null || steps.isEmpty())
      throw new IllegalArgumentException("No executable recipe is configured for this case.");
    if (steps.get(0) == null || !"OPEN".equals(steps.get(0).action()))
      throw new IllegalArgumentException("The first step must open the test page.");
    if (steps.size() > 100)
      throw new IllegalArgumentException("A recipe supports at most 100 steps.");
    boolean assertion = false;
    for (Step s : steps) {
      if (s == null || s.action() == null || !ACTIONS.contains(s.action()))
        throw new IllegalArgumentException("Unrecognized browser action.");
      String action = s.action();
      if (INTERACTIONS.contains(action) && !allowChanges)
        throw new IllegalArgumentException(
            "The recipe requires interactions; this target is configured for read-only checks.");
      if ("OPEN".equals(action)) target(origin, s.value());
      else if (!"RELOAD".equals(action)) selector(s.locator());
      if ("DRAG".equals(action)) selector(s.value());
      if ("PRESS".equals(action) && (s.value() == null || !KEYS.contains(s.value())))
        throw new IllegalArgumentException("This keyboard action is not supported.");
      if (("FILL".equals(action) || "SELECT".equals(action)) && s.value() == null)
        throw new IllegalArgumentException(action + " requires a configured test value.");
      if (action.startsWith("ASSERT_")) assertion = true;
      if (("ASSERT_TEXT".equals(action) || "ASSERT_VALUE".equals(action)) && s.expected() == null)
        throw new IllegalArgumentException(action + " requires an expected value.");
      if ("ASSERT_CONTROL".equals(action)
          && (s.value() == null
              || s.value().isBlank()
              || s.expected() == null
              || s.expected().isBlank()))
        throw new IllegalArgumentException(
            "An observed control requires its role and visible label.");
      if ("ASSERT_COUNT".equals(action)
          && (s.expected() == null || !s.expected().matches("[0-9]{1,6}")))
        throw new IllegalArgumentException("ASSERT_COUNT requires a nonnegative expected integer.");
    }
    if (!assertion)
      throw new IllegalArgumentException(
          "At least one explicit expected-state assertion is required.");
    if (!steps.getLast().action().startsWith("ASSERT_"))
      throw new IllegalArgumentException(
          "End the recipe with an assertion that verifies the final business outcome.");
  }

  private static String selector(String css) {
    if (css == null || css.isBlank() || css.length() > 1024 || css.contains(">>"))
      throw new IllegalArgumentException(
          "Provide a single CSS selector from the test configuration.");
    return "css=" + css;
  }

  private static URI target(URI origin, String path) {
    if (path == null || !path.startsWith("/") || path.startsWith("//") || path.contains("\\"))
      throw new IllegalArgumentException(
          "OPEN requires a path on the configured origin beginning with one slash.");
    URI target = origin.resolve(URI.create(path));
    if (!sameOrigin(origin, target))
      throw new IllegalArgumentException("The page is outside the configured origin.");
    return target;
  }

  private static boolean sameOrigin(URI origin, URI target) {
    return target.getUserInfo() == null
        && target.getHost() != null
        && origin.getScheme().equalsIgnoreCase(target.getScheme())
        && origin.getHost().equalsIgnoreCase(target.getHost())
        && port(origin) == port(target);
  }

  private static int port(URI uri) {
    if (uri.getPort() >= 0) return uri.getPort();
    return "https".equalsIgnoreCase(uri.getScheme()) ? 443 : 80;
  }

  private static void routeRequest(
      Route route, URI origin, boolean allowChanges, AtomicReference<String> blocked) {
    var request = route.request();
    try {
      if (!sameOrigin(origin, URI.create(request.url()))) {
        if (request.isNavigationRequest())
          blocked.compareAndSet(null, "Navigation left the configured test origin.");
        route.abort();
        return;
      }
      if (!allowChanges && !Set.of("GET", "HEAD", "OPTIONS").contains(request.method())) {
        blocked.compareAndSet(
            null, "The page attempted a data-changing request in read-only mode.");
        route.abort();
        return;
      }
      // Browser routing alone can skip redirects. Fetch one hop and never forward a redirect.
      APIResponse fetched =
          route.fetch(new Route.FetchOptions().setMaxRedirects(0).setTimeout(15_000));
      try {
        if (fetched.status() >= 300
            && fetched.status() < 400
            && fetched.headers().containsKey("location")) {
          if (request.isNavigationRequest())
            blocked.compareAndSet(
                null, "The target redirected. Configure its final approved test path.");
          route.abort();
        } else {
          route.fulfill(new Route.FulfillOptions().setResponse(fetched));
        }
      } finally {
        fetched.dispose();
      }
    } catch (RuntimeException e) {
      if (request.isNavigationRequest())
        blocked.compareAndSet(null, "The approved test page could not be loaded.");
      try {
        route.abort();
      } catch (PlaywrightException alreadyClosed) {
        /* Page closed during the request. */
      }
    }
  }

  private static StepResult runStep(
      Page page,
      Step step,
      URI origin,
      URI observedPage,
      AtomicReference<String> blocked,
      Path directory,
      int index) {
    long started = System.currentTimeMillis();
    String actual;
    String status = "PASS";
    String label = controlLabel(page, step, origin);
    try {
      if ("ASSERT_CONTROL".equals(step.action())
          && observedPage != null
          && !observedPage.equals(URI.create(page.url())))
        throw new IllegalStateException(
            "The browser did not reach the previously observed application page.");
      actual = perform(page, step, origin);
      if (!sameOrigin(origin, URI.create(page.url())))
        throw new IllegalStateException("The active page is outside the approved origin.");
    } catch (AssertionError mismatch) {
      status = "FAIL";
      String expected =
          switch (step.action()) {
            case "ASSERT_VISIBLE" -> "visible";
            case "ASSERT_DISABLED" -> "disabled";
            default ->
                step.expected() == null || step.expected().isEmpty()
                    ? "(empty)"
                    : truncate(step.expected(), 500);
          };
      actual = "Expected " + expected + " at " + step.locator() + ". " + inspectActual(page, step);
    } catch (RuntimeException e) {
      status = "BLOCKED";
      actual = "Could not complete " + step.action() + ": " + brief(e);
    }
    if (blocked.get() != null) {
      status = "BLOCKED";
      actual = blocked.get();
    }
    String reference = "";
    try {
      if (!sameOrigin(origin, URI.create(page.url())))
        throw new IllegalStateException("There is no approved page to capture.");
      Path shot = directory.resolve("step-%02d.png".formatted(index));
      String masks = System.getenv("AURA_SCREENSHOT_MASK");
      Locator sensitive =
          page.locator(
              "input[type=password], [data-aura-mask]"
                  + (masks == null || masks.isBlank() ? "" : ", " + masks));
      page.screenshot(
          new Page.ScreenshotOptions()
              .setMask(List.of(sensitive))
              .setPath(shot)
              .setTimeout(TIMEOUT_MS));
      if (!Files.isRegularFile(shot))
        throw new IllegalStateException("The screenshot was not written.");
      Path cursor = shot.toAbsolutePath().normalize().getParent();
      while (cursor != null
          && (cursor.getFileName() == null
              || !"Screenshots".equalsIgnoreCase(cursor.getFileName().toString())))
        cursor = cursor.getParent();
      if (cursor == null || cursor.getParent() == null)
        throw new IllegalArgumentException("Expected a Screenshots directory inside the run.");
      reference =
          cursor
              .getParent()
              .relativize(shot.toAbsolutePath().normalize())
              .toString()
              .replace('\\', '/');
    } catch (RuntimeException e) {
      if ("PASS".equals(status)) status = "BLOCKED";
      actual += " Screenshot unavailable: " + brief(e);
    }
    if ("OPEN".equals(step.action()) && "PASS".equals(status)) {
      try {
        label = truncate(page.title().strip(), 120);
      } catch (RuntimeException unavailable) {
        // The step can still be described without a page title.
      }
    }
    return new StepResult(
        step, actual, status, reference, label, started, System.currentTimeMillis());
  }

  private static String controlLabel(Page page, Step step, URI origin) {
    if (step.locator() == null || step.locator().isBlank()) return "";
    try {
      if (!sameOrigin(origin, URI.create(page.url()))) return "";
      var target = page.locator(selector(step.locator()));
      if (target.count() != 1) return "";
      Object label =
          target.evaluate(
              "el => el.getAttribute('aria-label') || el.labels?.[0]?.textContent || el.title || "
                  + "(el.matches('button, a, [role=button]') ? el.textContent : '')",
              null,
              new Locator.EvaluateOptions().setTimeout(600));
      return truncate(label == null ? "" : label.toString().strip(), 120);
    } catch (RuntimeException unavailable) {
      return "";
    }
  }

  private static String perform(Page page, Step s, URI origin) {
    if ("OPEN".equals(s.action()) || "RELOAD".equals(s.action())) {
      Response response =
          "RELOAD".equals(s.action())
              ? page.reload(new Page.ReloadOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED))
              : page.navigate(
                  target(origin, s.value()).toString(),
                  new Page.NavigateOptions().setWaitUntil(WaitUntilState.DOMCONTENTLOADED));
      if (response == null || response.status() >= 400)
        throw new IllegalStateException(
            response == null
                ? "No page response was received."
                : "Test page returned HTTP " + response.status());
      return "Loaded " + URI.create(page.url()).getPath() + " (HTTP " + response.status() + ").";
    }
    Locator locator = page.locator(selector(s.locator()));
    switch (s.action()) {
      case "CLICK" -> locator.click();
      case "FILL" -> {
        if (locator.count() == 1 && "password".equalsIgnoreCase(locator.getAttribute("type")))
          throw new IllegalArgumentException(
              "Password fields cannot be used in a recorded recipe.");
        locator.fill(s.value());
      }
      case "PRESS" -> locator.press(s.value());
      case "SELECT" -> locator.selectOption(s.value());
      case "DRAG" -> locator.dragTo(page.locator(selector(s.value())));
      case "ASSERT_COUNT" -> assertThat(locator).hasCount(Integer.parseInt(s.expected()));
      case "ASSERT_VISIBLE" -> assertThat(locator).isVisible();
      case "ASSERT_CONTROL" -> {
        assertThat(locator).isVisible();
        var actual = observedControl(page, origin, s.locator());
        if (actual == null
            || !actual.role().equals(s.value())
            || !actual.label().equals(s.expected()))
          throw new AssertionError("The visible control differs from the expected role or label.");
      }
      case "ASSERT_DISABLED" -> assertThat(locator).isDisabled();
      case "ASSERT_VALUE" -> {
        if (locator.count() == 1 && "password".equalsIgnoreCase(locator.getAttribute("type")))
          throw new IllegalArgumentException("Password fields cannot be recorded as evidence.");
        assertThat(locator).hasValue(s.expected());
      }
      case "ASSERT_TEXT" ->
          assertThat(locator)
              .hasText(
                  s.expected(),
                  new com.microsoft.playwright.assertions.LocatorAssertions.HasTextOptions()
                      .setUseInnerText(true));
      default -> throw new IllegalArgumentException("Unsupported action.");
    }
    if (s.action().startsWith("ASSERT_")) return inspectActual(page, s);
    return s.action() + " completed on " + s.locator() + ".";
  }

  private static ApplicationExplorer.Control observedControl(
      Page page, URI origin, String selector) {
    var observed = ApplicationExplorer.observe(page, origin);
    return observed == null
        ? null
        : observed.controls().stream()
            .filter(c -> selector.equals(c.selector()))
            .findFirst()
            .orElse(null);
  }

  private static String inspectActual(Page page, Step s) {
    try {
      Locator loc = page.locator(selector(s.locator()));
      int count = loc.count();
      if ("ASSERT_COUNT".equals(s.action()) || count != 1)
        return "Matching elements: " + count + ".";
      return switch (s.action()) {
        case "ASSERT_CONTROL" -> {
          var observed = observedControl(page, URI.create(page.url()), s.locator());
          yield observed == null
              ? "No matching labeled control was visible."
              : "Visible " + observed.role() + ": " + observed.label() + ".";
        }
        case "ASSERT_VISIBLE" -> "Visible: " + loc.isVisible() + ".";
        case "ASSERT_DISABLED" -> "Disabled: " + loc.isDisabled() + ".";
        case "ASSERT_VALUE" -> "Value: " + truncate(loc.inputValue(), 500);
        case "ASSERT_TEXT" -> "Visible text: " + truncate(loc.innerText(), 500);
        default -> "The expected condition was not met.";
      };
    } catch (RuntimeException e) {
      return "The assertion could not be inspected after execution: " + brief(e);
    }
  }

  private static String brief(Throwable e) {
    String message = e.getMessage();
    if (message == null || message.isBlank()) return e.getClass().getSimpleName();
    String detail =
        message
            .lines()
            .map(String::strip)
            .filter(line -> !line.isBlank() && !line.equals("Error {") && !line.equals("}"))
            .findFirst()
            .orElse(e.getClass().getSimpleName());
    if (detail.startsWith("message='")) detail = detail.substring("message='".length());
    return truncate(detail, 350);
  }

  private static String truncate(String text, int length) {
    return text.length() <= length ? text : text.substring(0, length) + "…";
  }
}
