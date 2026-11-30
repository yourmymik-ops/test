package local.aura.qa;

import static local.aura.qa.ApplicationExplorer.*;
import static local.aura.qa.Model.*;

import java.util.*;
import java.util.regex.Pattern;

/**
 * Match a story to observed UI structure; business assertions still come from the acceptance
 * criteria.
 */
final class ApplicationPlanning {
  static final String BASELINE = "Application baseline";
  static final String VISIBLE = "Application visibility requirement";
  private static final Set<String> COMMON =
      Set.of(
          "the",
          "and",
          "for",
          "should",
          "must",
          "with",
          "this",
          "that",
          "test",
          "have",
          "user",
          "page",
          "screen",
          "view",
          "form",
          "app",
          "application",
          "button",
          "visible",
          "check",
          "show",
          "field",
          "when",
          "from",
          "open",
          "heading",
          "navigation",
          "link",
          "display",
          "after",
          "before");

  private ApplicationPlanning() {}

  record Relevant(PageFact page, int score, boolean scanned) {}

  private static Set<String> terms(String source) {
    var set = new LinkedHashSet<String>();
    for (String word : source.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
      if (word.length() >= 2 && !COMMON.contains(word)) set.add(word);
    }
    return set;
  }

  private static int matches(String label, Set<String> wanted) {
    if (label == null) return 0;
    int count = 0;
    for (String part : terms(label)) if (wanted.contains(part)) count++;
    return count;
  }

  private static String label(PageFact page) {
    return page.heading().isBlank()
        ? (page.title().isBlank() ? page.path() : page.title())
        : page.heading();
  }

  private static int score(PageFact page, Set<String> wanted) {
    int place =
        Math.max(
            matches(page.path(), wanted),
            Math.max(matches(page.heading(), wanted), matches(page.title(), wanted)));
    int control =
        page.controls().stream().mapToInt(c -> matches(c.label(), wanted)).max().orElse(0);
    return 2 * place + control;
  }

  static List<Relevant> select(ApplicationMemory.Profile p, String context) {
    if (p == null) return List.of();
    var wanted = terms(context);
    var pages = new LinkedHashMap<String, Relevant>();
    // A scanned page can seed a navigation check. Test-only pages supply context, including new
    // destinations.
    for (var page : p.pages())
      pages.put(page.path(), new Relevant(page, score(page, wanted), true));
    for (var o : Lists.newestFirst(p.observations()))
      for (var page : o.pages()) {
        int observedScore = score(page, wanted);
        Relevant previous = pages.get(page.path());
        if (previous == null || observedScore > previous.score())
          pages.put(page.path(), new Relevant(page, observedScore, false));
      }
    return pages.values().stream()
        .filter(x -> x.score() > 0)
        .sorted(
            Comparator.comparingInt(Relevant::score).reversed().thenComparing(x -> x.page().path()))
        .limit(4)
        .toList();
  }

  static List<String> references(
      ApplicationMemory.Profile p, List<Relevant> selection, String context) {
    if (p == null || selection.isEmpty()) return List.of();
    var refs = new ArrayList<String>();
    var paths = new HashSet<String>();
    var wanted = terms(context);
    for (var item : selection) {
      PageFact page = item.page();
      paths.add(page.path());
      var fields =
          page.controls().stream()
              .filter(c -> !c.label().isBlank())
              .sorted(Comparator.comparingInt((Control c) -> matches(c.label(), wanted)).reversed())
              .map(c -> c.label() + " (" + c.role() + ")")
              .distinct()
              .limit(6)
              .toList();
      refs.add(
          (item.scanned() ? "Explored" : "Observed during a test")
              + " · "
              + page.path()
              + " · "
              + label(page)
              + (fields.isEmpty() ? "" : " · " + String.join(", ", fields)));
    }
    var recent =
        Lists.newestFirst(p.observations()).stream()
            .filter(o -> paths.contains(o.path()))
            .limit(5)
            .toList();
    for (var o : recent) {
      String observed =
          o.pages().isEmpty()
              ? ""
              : o.pages().get(0).controls().stream()
                  .map(Control::label)
                  .filter(s -> matches(s, wanted) > 0)
                  .distinct()
                  .limit(3)
                  .collect(java.util.stream.Collectors.joining(", "));
      refs.add(
          "Test evidence · "
              + o.storyKey()
              + " / "
              + o.runId()
              + " / "
              + o.caseId()
              + " · "
              + o.status()
              + " · "
              + o.path()
              + (observed.isEmpty() ? "" : " · " + observed)
              + (o.checks().isEmpty()
                  ? ""
                  : " · " + String.join(", ", o.checks().stream().limit(3).toList())));
    }
    return List.copyOf(refs);
  }

  static void addChecks(
      List<Scenario> cases, List<Relevant> selection, String context, String requirement) {
    var wanted = terms(context);
    for (var hit : selection) {
      var page = hit.page();
      if (!hit.scanned()) continue;
      var controls =
          page.controls().stream()
              .filter(c -> !c.selector().isBlank() && !c.label().isBlank())
              .sorted(
                  Comparator.comparingInt((Control c) -> matches(c.label(), wanted))
                      .reversed()
                      .thenComparing(c -> !"heading".equals(c.role())))
              .toList();
      boolean explicit = false;
      for (String line :
          requirement.lines().map(String::strip).filter(s -> !s.isEmpty()).toList()) {
        for (var c : controls)
          if (explicitVisibility(line, c, page)
              && selection.stream()
                      .filter(
                          other ->
                              other.page().controls().stream()
                                  .anyMatch(
                                      control -> explicitVisibility(line, control, other.page())))
                      .count()
                  == 1) {
            if (cases.stream().noneMatch(s -> line.equals(s.expected()) && !s.recipe().isEmpty()))
              add(cases, page, c, line, VISIBLE);
            explicit = true;
            break;
          }
      }
      if (!explicit && !controls.isEmpty())
        add(
            cases,
            page,
            controls.get(0),
            "The previously observed "
                + controls.get(0).label()
                + " is visible on "
                + page.path()
                + ".",
            BASELINE);
    }
  }

  private static boolean explicitVisibility(String criterion, Control c, PageFact p) {
    String name = Pattern.quote(c.label().strip());
    // Match the entire simple positive rule; "after approval", role conditions and negations stay
    // manual.
    String surface =
        switch (c.role()) {
          case "heading" -> "(?:heading|title)";
          case "textbox", "text", "combobox", "input" ->
              "(?:" + Pattern.quote(c.role()) + "|field|control)";
          default -> "(?:" + Pattern.quote(c.role()) + "|control)";
        };
    String element = "(?:the )?" + name + "(?: " + surface + ")?";
    String pageName = "(?:the )?" + Pattern.quote(label(p).strip()) + "(?: page| view| screen)?";
    return criterion.matches(
            "(?iu)" + element + " (?:is|must be|should be) visible(?: on " + pageName + ")?[.!]?")
        || criterion.matches("(?iu)" + pageName + " (?:shows|displays) " + element + "[.!]?");
  }

  private static void add(
      List<Scenario> cases, PageFact p, Control control, String expected, String category) {
    var recipe =
        List.of(
            new BrowserChecks.Step("OPEN", "", p.path(), ""),
            new BrowserChecks.Step(
                "ASSERT_CONTROL", control.selector(), control.role(), control.label()));
    if (cases.stream().anyMatch(c -> c.recipe().equals(recipe) && c.expected().equals(expected)))
      return;
    var used = new HashSet<String>();
    cases.forEach(c -> used.add(c.id()));
    int n = 1;
    while (used.contains("TC-%03d".formatted(n))) n++;
    String title =
        (BASELINE.equals(category) ? "Recheck observed " : "Verify required ")
            + control.label()
            + " on "
            + p.path();
    cases.add(
        new Scenario(
            "TC-%03d".formatted(n),
            title,
            category,
            List.of("Open " + p.path() + ".", "Check that " + control.label() + " is visible."),
            expected,
            recipe));
  }

  static boolean isLearned(Scenario c) {
    return BASELINE.equals(c.category()) || VISIBLE.equals(c.category());
  }

  static boolean valid(Scenario scenario, ApplicationMemory.Profile p) {
    if (!isLearned(scenario) || p == null || scenario.recipe().size() != 2) return false;
    var open = scenario.recipe().get(0);
    var check = Lists.last(scenario.recipe());
    if (!"OPEN".equals(open.action())
        || !"ASSERT_CONTROL".equals(check.action())
        || !scenario.actionIds().isEmpty()) return false;
    return p.pages().stream()
        .anyMatch(
            page ->
                page.path().equals(open.value())
                    && page.controls().stream()
                        .anyMatch(
                            c ->
                                !c.selector().isBlank()
                                    && c.selector().equals(check.locator())
                                    && c.role().equals(check.value())
                                    && c.label().equals(check.expected())));
  }
}
