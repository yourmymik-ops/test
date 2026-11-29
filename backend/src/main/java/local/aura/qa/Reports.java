package local.aura.qa;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import org.apache.poi.openxml4j.exceptions.InvalidFormatException;
import org.apache.poi.util.Units;
import org.apache.poi.xwpf.usermodel.*;
import org.openxmlformats.schemas.wordprocessingml.x2006.main.STTblLayoutType;

/** Portable Word reports. All evidence links are relative to the document being written. */
public final class Reports {
  private Reports() {}

  public record Context(
      String storyKey,
      String storyTitle,
      String sprint,
      String environment,
      String runId,
      String planVersion,
      String requirement,
      String source,
      String developer,
      String tester) {
    public Context(
        String storyKey,
        String storyTitle,
        String sprint,
        String environment,
        String runId,
        String planVersion,
        String requirement,
        String source) {
      this(
          storyKey,
          storyTitle,
          sprint,
          environment,
          runId,
          planVersion,
          requirement,
          source,
          "",
          "");
    }

    public Context(
        String storyKey,
        String storyTitle,
        String sprint,
        String environment,
        String runId,
        String planVersion) {
      this(storyKey, storyTitle, sprint, environment, runId, planVersion, "", "");
    }
  }

  public record CaseRow(
      String id,
      String title,
      String category,
      List<String> steps,
      String expected,
      String status,
      String summary,
      String reportLink) {
    public CaseRow {
      steps = steps == null ? List.of() : List.copyOf(steps);
    }
  }

  private static final String INK = "1B3442";
  private static final String TEAL = "146B62";
  private static final String GRAY = "49606B";
  // US Letter, 0.6-inch side margins. Widths are in twentieths of a point.
  private static final int[] MASTER_WIDTHS = {1550, 6200, 2762};
  private static final int[] CASE_WIDTHS = {660, 2500, 7352};
  private static final int[] MANUAL_WIDTHS = {660, 6470, 3382};
  private static final String CASE_ID = "Case ID";
  private static final Pattern ID = Pattern.compile("TC-[A-Za-z0-9][A-Za-z0-9_-]{0,47}");
  private static final List<String> VERDICTS = List.of("PASS", "FAIL", "BLOCKED", "NOT RUN");

  public static void writeMaster(Path path, Context context, List<CaseRow> rows)
      throws IOException {
    writeMaster(path, context, rows, Map.of());
  }

  public static void writeMaster(
      Path path, Context context, List<CaseRow> rows, Map<String, String> history)
      throws IOException {
    if (rows == null || rows.isEmpty())
      throw new IOException("A master requires at least one scenario.");
    var seen = new HashSet<String>();
    for (CaseRow row : rows) {
      if (row == null || row.id() == null || !ID.matcher(row.id()).matches() || !seen.add(row.id()))
        throw new IOException("The master requires one distinct TC identifier per scenario.");
    }
    try (var doc = new XWPFDocument()) {
      page(doc);
      title(doc, context.storyKey() + "  " + context.storyTitle());
      labeled(doc, "Sprint", context.sprint());
      labeled(doc, "Environment", context.environment());
      labeled(doc, "Story requirements", context.requirement());
      labeled(doc, "Developer", context.developer());
      labeled(doc, "Tester", context.tester());
      var totals = new ArrayList<String>();
      for (String verdict : VERDICTS) {
        long count = rows.stream().filter(c -> verdict.equals(normalStatus(c.status()))).count();
        totals.add(count + " " + verdict.toLowerCase(Locale.ROOT));
      }
      text(doc, String.join("   /   ", totals), 11, INK, true);
      XWPFTable matrix = table(doc, List.of(CASE_ID, "Scenario", "Latest result"), MASTER_WIDTHS);
      for (CaseRow row : rows) {
        String status = normalStatus(row.status());
        if (!VERDICTS.contains(status)) throw new IOException("Unknown case verdict: " + status);
        var cells = nextRow(matrix, MASTER_WIDTHS);
        content(cells.get(0), row.id(), INK, true);
        if (blank(row.reportLink())) content(cells.get(1), row.title(), INK, false);
        else link(first(cells.get(1)), row.title(), row.reportLink());
        content(cells.get(2), status, statusColor(status), true);
      }
      save(path, doc);
    }
  }

  /** Read the actual operator-visible case index, in execution order. */
  public static List<String> readMasterIds(Path path) throws IOException {
    try (InputStream in = Files.newInputStream(path);
        XWPFDocument doc = new XWPFDocument(in)) {
      var indexes =
          doc.getTables().stream()
              .filter(
                  t ->
                      !t.getRows().isEmpty()
                          && t.getRow(0).getCell(0) != null
                          && CASE_ID.equals(t.getRow(0).getCell(0).getText().strip()))
              .toList();
      if (indexes.size() != 1)
        throw new IOException("Master must contain exactly one visible case index.");
      var ids = new ArrayList<String>();
      var seen = new HashSet<String>();
      for (XWPFTableRow row :
          indexes.get(0).getRows().subList(1, indexes.get(0).getNumberOfRows())) {
        String id = row.getCell(0) == null ? "" : row.getCell(0).getText().strip();
        if (!ID.matcher(id).matches() || !seen.add(id))
          throw new IOException("Master contains a blank, invalid, or repeated case ID.");
        ids.add(id);
      }
      if (ids.isEmpty()) throw new IOException("Master has no executable case index.");
      return List.copyOf(ids);
    } catch (RuntimeException invalid) {
      throw new IOException("The saved master could not be read as a Word document.", invalid);
    }
  }

  public static void writeCase(
      Path path, Context context, CaseRow row, BrowserChecks.Outcome result) throws IOException {
    String verdict = normalStatus(result.status());
    if (!VERDICTS.contains(verdict)) throw new IOException("Unknown case verdict: " + verdict);
    try (var doc = new XWPFDocument()) {
      page(doc);
      title(doc, row.id() + "  " + row.title());
      var env = doc.createParagraph();
      env.setSpacingAfter(160);
      style(env.createRun(), "ENV: ", 11, INK, true);
      style(env.createRun(), display(context.environment()), 11, INK, false);
      boolean hasPictures = result.steps().stream().anyMatch(s -> !blank(s.screenshot()));
      int[] widths = hasPictures ? CASE_WIDTHS : MANUAL_WIDTHS;
      var steps = table(doc, List.of("S.no", "Steps", "Screenshots"), widths);
      int index = 0;
      if ("NOT RUN".equals(verdict)) {
        for (String manual : row.steps()) {
          var cells = stepRow(steps, widths, ++index);
          content(cells.get(1), manual, INK, false);
          if (index == row.steps().size() && !blank(row.expected()))
            detail(cells.get(1), "Expected: ", row.expected(), INK);
        }
        if (index == 0 && !blank(row.expected()))
          content(stepRow(steps, widths, 1).get(1), "Expected: " + row.expected(), INK, false);
      } else {
        for (var entry : result.steps()) {
          var cells = stepRow(steps, widths, ++index);
          content(cells.get(1), describe(entry), INK, false);
          if (!"PASS".equals(entry.status())) {
            if ("FAIL".equals(entry.status()) && entry.step() != null)
              detail(cells.get(1), "Expected: ", expectation(entry.step()), INK);
            detail(
                cells.get(1),
                "FAIL".equals(entry.status()) ? "Actual: " : "Blocked: ",
                observed(entry),
                statusColor(entry.status()));
          }
          if (!blank(entry.screenshot()))
            addScreenshot(cells.get(2), path, entry.screenshot(), index);
        }
        // A setup or teardown problem can occur outside an individual recorded browser action.
        if (!"PASS".equals(verdict)
            && (index == 0 || "PASS".equals(result.steps().getLast().status()))) {
          var cells = stepRow(steps, widths, index + 1);
          content(cells.get(1), result.detail(), statusColor(verdict), false);
        }
      }
      var finalResult = text(doc, "RESULT = " + verdict, 13, statusColor(verdict), true);
      finalResult.setSpacingBefore(180);
      save(path, doc);
    }
  }

  static String describe(BrowserChecks.StepResult entry) {
    var s = entry.step();
    if (s == null) return "Inspect the current page.";
    String target = blank(entry.label()) ? target(s.locator()) : entry.label();
    return switch (s.action()) {
      case "OPEN" -> blank(entry.label()) ? "Open the test page." : "Open " + entry.label() + ".";
      case "RELOAD" -> "Refresh the page.";
      case "CLICK" -> "Click " + target + ".";
      case "FILL" -> "Enter the test value in " + target + ".";
      case "SELECT" -> "Choose the configured option in " + target + ".";
      case "PRESS" -> "Press " + s.value() + " on " + target + ".";
      case "DRAG" -> "Drag " + target + " to " + target(s.value()) + ".";
      case "ASSERT_CONTROL" ->
          "Check that the " + s.value() + " labeled " + s.expected() + " is visible.";
      case "ASSERT_VISIBLE" -> "Check that " + target + " is visible.";
      case "ASSERT_DISABLED" -> "Check that " + target + " is disabled.";
      case "ASSERT_COUNT" ->
          "Check the number of matching items for "
              + target
              + ("FAIL".equals(entry.status()) ? "." : ". Expected: " + expectation(s) + ".");
      case "ASSERT_TEXT", "ASSERT_VALUE" ->
          "FAIL".equals(entry.status())
              ? "Check " + target + "."
              : "Check " + target + ". Expected: " + expectation(s) + ".";
      default -> "Check " + target + ".";
    };
  }

  private static final Pattern SIMPLE_SELECTOR =
      Pattern.compile("\\[(?:data-testid|aria-label|name|id)=['\"]([^'\"]+)['\"]\\]");

  private static String target(String selector) {
    if (blank(selector)) return "the control";
    var simple = SIMPLE_SELECTOR.matcher(selector);
    if (simple.matches()) return simple.group(1).replace('-', ' ').replace('_', ' ');
    if (selector.matches("[#.][A-Za-z_][A-Za-z0-9_-]*"))
      return selector.substring(1).replace('-', ' ').replace('_', ' ');
    return selector;
  }

  private static String expectation(BrowserChecks.Step s) {
    return switch (s.action()) {
      case "ASSERT_DISABLED" -> "Disabled";
      case "ASSERT_VISIBLE" -> "Visible";
      default -> s.expected() != null && s.expected().isEmpty() ? "(empty)" : display(s.expected());
    };
  }

  private static String observed(BrowserChecks.StepResult entry) {
    String actual = display(entry.actual());
    if (entry.step() == null || !"FAIL".equals(entry.status())) return actual;
    // Older evidence includes the oracle and raw selector before the observed value.
    String separator = " at " + entry.step().locator() + ". ";
    int at = actual.indexOf(separator);
    if (actual.startsWith("Expected ") && at >= 0)
      actual = actual.substring(at + separator.length());
    for (String prefix : List.of("Visible text: ", "Value: ")) {
      if (actual.startsWith(prefix)) return actual.substring(prefix.length());
    }
    return actual;
  }

  private static void addScreenshot(XWPFTableCell cell, Path path, String reference, int index)
      throws IOException {
    Path local = safeRelative(reference);
    Path run = path.toAbsolutePath().normalize().getParent();
    Path image = run.resolve(local).normalize();
    if (!image.startsWith(run)
        || !Files.isRegularFile(image)
        || !image.toRealPath().startsWith(run.toRealPath()))
      throw new IOException("Missing or inaccessible evidence image for step " + index + ".");
    // Preserve the original PNG in the Word file, with a display size that fits the screenshot
    // cell.
    try (var input = ImageIO.createImageInputStream(image.toFile())) {
      var readers = ImageIO.getImageReaders(input);
      if (!readers.hasNext()) throw new IOException("Invalid screenshot for step " + index + ".");
      var reader = readers.next();
      try {
        reader.setInput(input);
        int width = reader.getWidth(0), height = reader.getHeight(0);
        double scale = Math.min(356d / width, 245d / height);
        try (var in = Files.newInputStream(image)) {
          first(cell)
              .createHyperlinkRun(relativeUri(local))
              .addPicture(
                  in,
                  Document.PICTURE_TYPE_PNG,
                  image.getFileName().toString(),
                  Units.toEMU(width * scale),
                  Units.toEMU(height * scale));
        }
      } finally {
        reader.dispose();
      }
    } catch (InvalidFormatException e) {
      throw new IOException("Could not embed the screenshot for step " + index + ".", e);
    }
  }

  private static void page(XWPFDocument doc) {
    var section = doc.getDocument().getBody().addNewSectPr();
    var size = section.addNewPgSz();
    size.setW(BigInteger.valueOf(12240));
    size.setH(BigInteger.valueOf(15840));
    var margin = section.addNewPgMar();
    margin.setTop(BigInteger.valueOf(864));
    margin.setBottom(BigInteger.valueOf(864));
    margin.setLeft(BigInteger.valueOf(864));
    margin.setRight(BigInteger.valueOf(864));
  }

  private static void title(XWPFDocument doc, String title) {
    var p = text(doc, title, 19, "151C20", true);
    p.setStyle("Title");
    p.setSpacingAfter(180);
  }

  private static XWPFParagraph text(
      XWPFDocument doc, String message, int size, String color, boolean bold) {
    var p = doc.createParagraph();
    p.setSpacingAfter(80);
    style(p.createRun(), message, size, color, bold);
    return p;
  }

  private static void labeled(XWPFDocument doc, String label, String value) {
    var p = doc.createParagraph();
    p.setSpacingAfter(65);
    style(p.createRun(), label + ": ", 11, INK, true);
    style(p.createRun(), display(value), 11, INK, false);
  }

  private static XWPFTable table(XWPFDocument doc, List<String> labels, int[] widths) {
    var table = doc.createTable(1, widths.length);
    table.setWidth(java.util.Arrays.stream(widths).sum());
    var ct = table.getCTTbl();
    ct.getTblPr().addNewTblLayout().setType(STTblLayoutType.FIXED);
    var grid = ct.getTblGrid();
    if (grid == null) grid = ct.addNewTblGrid();
    while (grid.sizeOfGridColArray() > 0) grid.removeGridCol(0);
    for (int w : widths) grid.addNewGridCol().setW(BigInteger.valueOf(w));
    table.setCellMargins(65, 70, 65, 70);
    var header = table.getRow(0);
    header.setRepeatHeader(true);
    for (int i = 0; i < widths.length; i++) {
      var cell = header.getCell(i);
      cell.setWidth(Integer.toString(widths[i]));
      cell.setColor(INK);
      content(cell, labels.get(i), "FFFFFF", true);
    }
    return table;
  }

  private static List<XWPFTableCell> nextRow(XWPFTable table, int[] widths) {
    var row = table.createRow();
    row.setCantSplitRow(true);
    var cells = row.getTableCells();
    for (int i = 0; i < widths.length; i++) cells.get(i).setWidth(Integer.toString(widths[i]));
    return cells;
  }

  private static List<XWPFTableCell> stepRow(XWPFTable table, int[] widths, int index) {
    var cells = nextRow(table, widths);
    content(cells.get(0), Integer.toString(index), INK, true);
    return cells;
  }

  private static XWPFParagraph first(XWPFTableCell cell) {
    var p = cell.getParagraphs().getFirst();
    p.setSpacingAfter(0);
    p.setSpacingBefore(0);
    return p;
  }

  private static void content(XWPFTableCell cell, String text, String color, boolean bold) {
    style(first(cell).createRun(), display(text), 10, color, bold);
  }

  private static void detail(XWPFTableCell cell, String label, String value, String color) {
    var p = cell.addParagraph();
    p.setSpacingBefore(65);
    p.setSpacingAfter(0);
    style(p.createRun(), label, 10, color, true);
    style(p.createRun(), display(value), 10, color, false);
  }

  private static void style(XWPFRun run, String text, int size, String color, boolean bold) {
    run.setFontFamily("Calibri");
    run.setFontSize(size);
    run.setBold(bold);
    run.setColor(color);
    String[] lines = text.replaceAll("[\\p{Cntrl}&&[^\\n\\t]]", "").split("\n", -1);
    for (int i = 0; i < lines.length; i++) {
      if (i > 0) run.addBreak();
      run.setText(lines[i]);
    }
  }

  private static void link(XWPFParagraph p, String label, String reference) throws IOException {
    var run = p.createHyperlinkRun(relativeUri(safeRelative(reference)));
    style(run, label, 10, TEAL, true);
    run.setUnderline(UnderlinePatterns.SINGLE);
  }

  private static String relativeUri(Path path) throws IOException {
    try {
      return new URI(null, null, path.toString().replace('\\', '/'), null).toASCIIString();
    } catch (URISyntaxException e) {
      throw new IOException("Invalid local report link.", e);
    }
  }

  private static Path safeRelative(String reference) throws IOException {
    if (blank(reference)
        || reference.contains(":")
        || reference.startsWith("/")
        || reference.startsWith("\\"))
      throw new IOException("Expected a relative local evidence path.");
    Path p = Path.of(reference.replace('\\', '/')).normalize();
    if (p.isAbsolute() || p.startsWith("..") || p.toString().isEmpty())
      throw new IOException("Evidence links must stay inside the report directory.");
    return p;
  }

  private static void save(Path destination, XWPFDocument document) throws IOException {
    Path file = destination.toAbsolutePath().normalize();
    Files.createDirectories(file.getParent());
    Path temp = Files.createTempFile(file.getParent(), ".aura-report-", ".tmp");
    try {
      try (OutputStream out = Files.newOutputStream(temp)) {
        document.write(out);
      }
      try {
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  private static String statusColor(String status) {
    return switch (normalStatus(status)) {
      case "PASS" -> TEAL;
      case "FAIL" -> "A82E39";
      case "BLOCKED" -> "815500";
      default -> GRAY;
    };
  }

  private static String normalStatus(String status) {
    return blank(status) ? "NOT RUN" : status.strip().toUpperCase(Locale.ROOT);
  }

  private static String display(String value) {
    return value == null ? "" : value;
  }

  private static boolean blank(String s) {
    return s == null || s.isBlank();
  }
}
