package local.aura.qa;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ReportRecipeTest {
  @TempDir Path temp;
  private final Reports.Context context =
      new Reports.Context(
          "DEMO-1",
          "Task order",
          "Sprint 90",
          "TEST",
          "Run-001",
          "v1",
          "Keep the saved order.",
          "Test source",
          "",
          "QA tester");

  private Reports.CaseRow row(String id) {
    return new Reports.CaseRow(
        id,
        "Order survives reload",
        "Regression",
        List.of("Open the case", "Inspect the order"),
        "A, B, C",
        "FAIL",
        "The summary shows B, A, C",
        "Run-001/" + id + ".docx");
  }

  @Test
  void roundTripsMasterIdsInVisibleOrderAndSuppliesPortableHyperlinks() throws Exception {
    Path path = temp.resolve("Master.docx");
    var cases = List.of(row("TC-002"), row("TC-001"));
    Reports.writeMaster(path, context, cases, Map.of("Run-001", "Run-001/Run-summary.docx"));
    assertEquals(List.of("TC-002", "TC-001"), Reports.readMasterIds(path));
    try (var zip = new ZipFile(path.toFile());
        var in = zip.getInputStream(zip.getEntry("word/_rels/document.xml.rels"))) {
      String rels = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
      assertTrue(rels.contains("Run-001/TC-002.docx"));
      assertFalse(rels.contains("Run-summary.docx"));
    }
    try (var in = Files.newInputStream(path);
        var doc = new XWPFDocument(in)) {
      assertEquals(
          List.of(
              "DEMO-1  Task order",
              "Sprint: Sprint 90",
              "Environment: TEST",
              "Story requirements: Keep the saved order.",
              "Developer: ",
              "Tester: QA tester",
              "0 pass   /   2 fail   /   0 blocked   /   0 not run"),
          doc.getParagraphs().stream().map(p -> p.getText()).toList());
      assertEquals(1, doc.getTables().size());
      assertEquals(
          List.of("Case ID", "Scenario", "Latest result"),
          doc.getTables().getFirst().getRow(0).getTableCells().stream()
              .map(c -> c.getText())
              .toList());
    }
    assertThrows(
        IOException.class,
        () -> Reports.writeMaster(path, context, List.of(row("TC-001"), row("TC-001"))));
    assertEquals(List.of("TC-002", "TC-001"), Reports.readMasterIds(path));
  }

  @Test
  void embedsEvidenceAndPreservesPreviousDocumentOnBadReference() throws Exception {
    Path caseDoc = temp.resolve("TC-002.docx");
    String reference = "Screenshots/TC-002/step-01.png";
    Path png = temp.resolve(reference);
    Files.createDirectories(png.getParent());
    ImageIO.write(new BufferedImage(20, 20, BufferedImage.TYPE_INT_RGB), "png", png.toFile());
    var step = new BrowserChecks.Step("ASSERT_TEXT", "#order", "", "A, B, C");
    var result =
        new BrowserChecks.StepResult(
            step,
            "Expected A, B, C at #order. Visible text: B, A, C",
            "FAIL",
            reference,
            "Summary order");
    Reports.writeCase(
        caseDoc,
        context,
        row("TC-002"),
        new BrowserChecks.Outcome("FAIL", "Wrong order", List.of(result)));
    try (var in = Files.newInputStream(caseDoc);
        var doc = new XWPFDocument(in)) {
      assertEquals(1, doc.getAllPictures().size());
      assertEquals(
          List.of("TC-002  Order survives reload", "ENV: TEST", "RESULT = FAIL"),
          doc.getParagraphs().stream().map(p -> p.getText()).toList());
      var t = doc.getTables().getFirst();
      assertEquals(
          List.of("S.no", "Steps", "Screenshots"),
          t.getRow(0).getTableCells().stream().map(c -> c.getText()).toList());
      var r = t.getRow(1);
      assertEquals("1", r.getCell(0).getText());
      assertTrue(r.getCell(1).getText().contains("Check Summary order."));
      assertTrue(r.getCell(1).getText().contains("Expected: A, B, C"));
      assertTrue(r.getCell(1).getText().contains("Actual: B, A, C"));
      assertFalse(r.getCell(1).getText().contains("#order"));
      assertEquals(
          1,
          r.getCell(2).getParagraphs().getFirst().getRuns().stream()
              .mapToInt(x -> x.getEmbeddedPictures().size())
              .sum());
    }
    try (var zip = new ZipFile(caseDoc.toFile());
        var in = zip.getInputStream(zip.getEntry("word/_rels/document.xml.rels"))) {
      assertTrue(
          new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)
              .contains(reference));
    }
    var invalid = new BrowserChecks.StepResult(step, "Wrong order", "FAIL", "../unrelated.png");
    byte[] original = Files.readAllBytes(caseDoc);
    assertThrows(
        IOException.class,
        () ->
            Reports.writeCase(
                caseDoc,
                context,
                row("TC-002"),
                new BrowserChecks.Outcome("FAIL", "Wrong order", List.of(invalid))));
    assertArrayEquals(original, Files.readAllBytes(caseDoc));
  }

  @Test
  void pendingAndBlockedDocsContainNoFictionalEvidence() throws Exception {
    Path file = temp.resolve("TC-001.docx");
    Reports.writeCase(
        file, context, row("TC-001"), new BrowserChecks.Outcome("NOT RUN", "", List.of()));
    try (var in = Files.newInputStream(file);
        var doc = new XWPFDocument(in)) {
      assertEquals(3, doc.getTables().getFirst().getNumberOfRows());
      assertEquals("1", doc.getTables().getFirst().getRow(1).getCell(0).getText());
      assertEquals("Open the case", doc.getTables().getFirst().getRow(1).getCell(1).getText());
      assertTrue(
          doc.getTables().getFirst().getRow(2).getCell(1).getText().contains("Expected: A, B, C"));
      assertTrue(doc.getAllPictures().isEmpty());
      assertEquals("RESULT = NOT RUN", doc.getParagraphs().getLast().getText());
    }
    Reports.writeCase(
        file,
        context,
        row("TC-001"),
        new BrowserChecks.Outcome(
            "BLOCKED", "The test account cannot open this event.", List.of()));
    try (var in = Files.newInputStream(file);
        var doc = new XWPFDocument(in)) {
      assertEquals(2, doc.getTables().getFirst().getNumberOfRows());
      assertEquals(
          "The test account cannot open this event.",
          doc.getTables().getFirst().getRow(1).getCell(1).getText());
      assertTrue(doc.getAllPictures().isEmpty());
      assertEquals("RESULT = BLOCKED", doc.getParagraphs().getLast().getText());
    }
  }

  @Test
  void rejectsUnscopedNavigationAndMutationsBeforeOpeningABrowser() {
    URI origin = URI.create("https://demo.invalid");
    var foreign = new BrowserChecks.Step("OPEN", "", "//other.invalid", "");
    var open = new BrowserChecks.Step("OPEN", "", "/demo", "");
    var click = new BrowserChecks.Step("CLICK", "#save", "", "");
    var check = new BrowserChecks.Step("ASSERT_TEXT", "#order", "", "A");
    assertThrows(
        IllegalArgumentException.class,
        () -> BrowserChecks.validate(origin, true, List.of(foreign, check)));
    assertThrows(
        IllegalArgumentException.class,
        () -> BrowserChecks.validate(origin, false, List.of(open, click, check)));
    assertThrows(
        IllegalArgumentException.class, () -> BrowserChecks.validate(origin, false, List.of(open)));
    assertDoesNotThrow(() -> BrowserChecks.validate(origin, false, List.of(open, check)));
  }
}
