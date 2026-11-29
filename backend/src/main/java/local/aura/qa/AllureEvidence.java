package local.aura.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.qameta.allure.ConfigurationBuilder;
import io.qameta.allure.Context;
import io.qameta.allure.ReportGenerator;
import io.qameta.allure.ga.GaPlugin;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

/** Writes one portable, standalone Allure report and its original result bundle per attempt. */
final class AllureEvidence {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Pattern CASE_FILE =
      Pattern.compile("d\\('data/test-cases/([a-fA-F0-9-]+)\\.json'");
  private static final Pattern WEB_ANALYTICS =
      Pattern.compile(
          "(?s)<script async"
              + " src=\"https://www\\.googletagmanager\\.com/gtag/js\\?[^\"]*\"></script>\\s*<script>.*?</script>");
  private static final String OFFLINE_POLICY =
      "<meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; "
          + "script-src 'unsafe-inline' data:; style-src 'unsafe-inline' data:; "
          + "img-src data: blob:; media-src data: blob:; font-src data:; "
          + "connect-src data: blob:; frame-src data: blob:; worker-src blob:; "
          + "base-uri 'none'; form-action 'none'\">";

  private AllureEvidence() {}

  static String write(
      Path runDir,
      Reports.Context story,
      Model.Scenario scenario,
      BrowserChecks.Outcome outcome,
      long startMillis,
      long stopMillis)
      throws IOException {
    if (!scenario.id().matches("TC-[0-9]{3,6}")
        || !story.storyKey().matches("[A-Za-z][A-Za-z0-9_]*-[0-9]+"))
      throw new IOException("Invalid story or scenario ID for the Allure report.");
    Path run = runDir.toRealPath();
    Path base = Files.createDirectories(run.resolve("Allure")).toRealPath();
    if (!base.startsWith(run)) throw new IOException("Invalid Allure evidence folder.");
    Path staged = Files.createTempDirectory(base, ".writing-");
    Path destination = base.resolve(scenario.id());
    // A restart can encounter evidence published just before the process stopped.
    if (Files.exists(destination))
      destination = base.resolve(scenario.id() + "-" + UUID.randomUUID());
    String name =
        ReportNames.stem(story.storyKey(), story.storyTitle()) + " - " + scenario.id() + ".html";
    try {
      Path raw = Files.createDirectory(staged.resolve("allure-results"));
      writeResult(raw, run, story, scenario, outcome, startMillis, stopMillis);
      String displayTitle = story.storyKey() + " · " + scenario.id() + " " + scenario.title();

      // Keep Allure's report plugins. Both generation and viewing run without analytics.
      var plugins =
          ConfigurationBuilder.bundled().build().getExtensions().stream()
              .filter(
                  extension ->
                      !(extension instanceof GaPlugin) && !(extension instanceof Context<?>))
              .toList();
      var configuration =
          ConfigurationBuilder.empty()
              .withExtensions(plugins)
              .withReportName(displayTitle)
              .withReportLanguage("en")
              .build();
      new ReportGenerator(configuration).generateSingleFile(staged, List.of(raw));
      Path index = staged.resolve("index.html");
      String html = Files.readString(index);
      var match = CASE_FILE.matcher(html);
      if (!match.find()) throw new IOException("Allure produced no scenario detail page.");
      String uid = match.group(1);
      if (match.find()) throw new IOException("The Allure page contains more than one scenario.");
      String openCase =
          "<script>if (!location.hash) location.replace('#testresult/" + uid + "');</script>";
      html =
          WEB_ANALYTICS
              .matcher(html)
              .replaceFirst("")
              .replace("<head>", "<head>" + OFFLINE_POLICY + openCase);
      Files.writeString(staged.resolve(name), html);
      Files.delete(index);
      try {
        Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException unsupported) {
        Files.move(staged, destination);
      }
      return run.relativize(destination.resolve(name)).toString().replace('\\', '/');
    } finally {
      if (Files.exists(staged)) {
        try (var paths = Files.walk(staged)) {
          for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
        }
      }
    }
  }

  private static void writeResult(
      Path raw,
      Path run,
      Reports.Context story,
      Model.Scenario scenario,
      BrowserChecks.Outcome outcome,
      long startMillis,
      long stopMillis)
      throws IOException {
    String uuid = UUID.randomUUID().toString();
    String fullName = story.storyKey() + "." + scenario.id();
    String testCaseId = stableId(fullName);
    var result = JSON.createObjectNode();
    result.put("uuid", uuid);
    result.put("historyId", stableId(fullName + "\n" + story.environment()));
    result.put("testCaseId", testCaseId);
    result.put("name", scenario.id() + " " + scenario.title());
    result.put("fullName", fullName);
    result.put("description", scenario.expected());
    result.put("stage", "finished");
    result.put("status", status(outcome.status()));
    result.putObject("statusDetails").put("message", outcome.detail());
    time(result, startMillis, stopMillis);
    var labels = result.putArray("labels");
    labels
        .addObject()
        .put("name", "suite")
        .put("value", story.storyKey() + " " + story.storyTitle());
    labels.addObject().put("name", "story").put("value", story.storyKey());
    var params = result.putArray("parameters");
    params.addObject().put("name", "Environment").put("value", story.environment());
    params.addObject().put("name", "Attempt").put("value", story.runId()).put("excluded", true);
    var steps = result.putArray("steps");
    for (BrowserChecks.StepResult entry : outcome.steps()) {
      var row = steps.addObject();
      row.put("name", Reports.describe(entry));
      row.put("status", status(entry.status()));
      row.put("stage", "finished");
      row.putObject("statusDetails").put("message", entry.actual());
      row.putArray("parameters").addObject().put("name", "Observed").put("value", entry.actual());
      time(row, entry.startMillis(), entry.stopMillis());
      if (entry.screenshot() != null && !entry.screenshot().isBlank()) {
        Path reference = Path.of(entry.screenshot());
        Path image = run.resolve(reference).toRealPath();
        if (reference.isAbsolute()
            || !image.startsWith(run.resolve("Screenshots"))
            || !Files.isRegularFile(image))
          throw new IOException("The step screenshot is outside this run's evidence.");
        String attachment = UUID.randomUUID() + "-attachment.png";
        Files.copy(image, raw.resolve(attachment));
        row.putArray("attachments")
            .addObject()
            .put("name", "Screenshot · step " + steps.size())
            .put("source", attachment)
            .put("type", "image/png");
      }
    }
    JSON.writerWithDefaultPrettyPrinter()
        .writeValue(raw.resolve(uuid + "-result.json").toFile(), result);
  }

  private static String stableId(String value) {
    return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8)).toString();
  }

  private static String status(String verdict) throws IOException {
    return switch (verdict) {
      case "PASS" -> "passed";
      case "FAIL" -> "failed";
      case "BLOCKED" -> "broken";
      case "NOT RUN" -> "skipped";
      default -> throw new IOException("Unrecognized scenario verdict: " + verdict);
    };
  }

  private static void time(ObjectNode node, long started, long stopped) {
    if (started > 0 && stopped >= started) node.put("start", started).put("stop", stopped);
  }
}
