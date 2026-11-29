package local.aura.qa;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AllureEvidenceTest {
  @TempDir Path run;
  private static final Reports.Context STORY =
      new Reports.Context("APP-7", "Cross-view order", "Sprint 9", "TEST", "Run-001", "1");
  private static final Model.Scenario CASE =
      new Model.Scenario(
          "TC-006",
          "Verify saved order",
          "regression",
          List.of("Compare order"),
          "C, A, B",
          List.of());

  private JsonNode raw(Path report) throws Exception {
    try (var files = Files.list(report.getParent().resolve("allure-results"))) {
      return new ObjectMapper()
          .readTree(
              files
                  .filter(f -> f.toString().endsWith("-result.json"))
                  .findFirst()
                  .orElseThrow()
                  .toFile());
    }
  }

  @Test
  void evidenceOpensOneOfficialScenarioAndKeepsAnEarlierAttempt() throws Exception {
    var image = run.resolve("Screenshots/TC-006/step-01.png");
    Files.createDirectories(image.getParent());
    ImageIO.write(new BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB), "png", image.toFile());
    var step = new BrowserChecks.Step("ASSERT_TEXT", "#order", "", "C, A, B");
    var observation = "Expected C, A, B at #order. Visible text: A, B, C";
    var outcome =
        new BrowserChecks.Outcome(
            "FAIL",
            observation,
            List.of(
                new BrowserChecks.StepResult(
                    step,
                    observation,
                    "FAIL",
                    "Screenshots/TC-006/step-01.png",
                    "Summary order",
                    1010,
                    1890)));
    var first = run.resolve(AllureEvidence.write(run, STORY, CASE, outcome, 1000, 1900));
    String html = Files.readString(first);
    assertTrue(html.contains("allure-report-uuid"));
    assertTrue(html.contains("location.replace('#testresult/"));
    assertTrue(html.contains("data/test-cases/"));
    assertTrue(html.contains("Content-Security-Policy"));
    assertFalse(html.contains("src=\"https://www.googletagmanager.com"));
    var result = raw(first);
    assertEquals("failed", result.path("status").asText());
    assertEquals(observation, result.at("/steps/0/statusDetails/message").asText());
    assertEquals(1010, result.at("/steps/0/start").asLong());
    assertEquals(1890, result.at("/steps/0/stop").asLong());
    var shot = result.at("/steps/0/attachments/0");
    var copy = first.getParent().resolve("allure-results").resolve(shot.path("source").asText());
    assertEquals(-1L, Files.mismatch(image, copy));
    var recovery =
        new BrowserChecks.Outcome("BLOCKED", "Interrupted before verification", List.of());
    var second = run.resolve(AllureEvidence.write(run, STORY, CASE, recovery, 0, 0));
    assertNotEquals(first, second);
    assertEquals(html, Files.readString(first));
    var blocked = raw(second);
    assertEquals("broken", blocked.path("status").asText());
    assertEquals(result.path("historyId"), blocked.path("historyId"));
    assertNotEquals(result.path("uuid"), blocked.path("uuid"));
    assertFalse(blocked.has("start"));
    assertTrue(blocked.path("steps").isEmpty());
  }
}
