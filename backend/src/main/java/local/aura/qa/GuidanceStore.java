package local.aura.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** The combined revision protects edits to either scope, including edits from another story tab. */
final class GuidanceStore {
  record Extra(String title, List<String> steps, String expected, List<String> actionIds) {
    Extra {
      actionIds = actionIds == null ? List.of() : List.copyOf(actionIds);
    }
  }

  record Edit(
      String projectKnowledge, String storyKnowledge, List<Extra> scenarios, String revision) {}

  record StoryNotes(String text, List<Extra> scenarios) {}

  record ProjectRules(String projectKnowledge, String revision) {}

  static class Data {
    public Map<String, String> projects = new TreeMap<>();
    public Map<String, StoryNotes> stories = new TreeMap<>();
  }

  private final Path file;
  private final ObjectMapper json;

  GuidanceStore(Path folder, ObjectMapper json) {
    this.file = folder.resolve("knowledge.json");
    this.json = json;
  }

  private Data data() throws IOException {
    return Files.exists(file) ? json.readValue(file.toFile(), Data.class) : new Data();
  }

  private static String project(String key) {
    if (key == null || !key.matches("[A-Z][A-Z0-9_]*-[1-9][0-9]*"))
      throw new IllegalArgumentException("Choose a valid story first.");
    return key.substring(0, key.indexOf('-'));
  }

  private Path markdown(String project) {
    return file.getParent().resolve("application-memory").resolve(ApplicationMemory.key(project) + ".md");
  }

  private String sharedRules(Data data, String project) throws IOException {
    Path path = markdown(project);
    return Files.exists(path) ? Files.readString(path).strip() : data.projects.getOrDefault(project, "");
  }

  void ensureMarkdown(String project) throws IOException {
    Path path = markdown(project);
    Files.createDirectories(path.getParent());
    if (!Files.exists(path)) {
      try {
        Files.writeString(path, data().projects.getOrDefault(project, ""), StandardOpenOption.CREATE_NEW);
      } catch (FileAlreadyExistsException ignored) {
        // Another setup request created the file.
      }
    }
  }

  private void updateMarkdown(Data data, String project, String text) throws IOException {
    if (text.equals(sharedRules(data, project))) return;
    Path path = markdown(project);
    Files.createDirectories(path.getParent());
    Path tmp = Files.createTempFile(path.getParent(), ".rules-", ".tmp");
    try {
      Files.writeString(tmp, text);
      try {
        Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException ignored) {
        Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  private Edit read(Data d, String key) throws IOException {
    String shared = sharedRules(d, project(key));
    var notes = d.stories.getOrDefault(key, new StoryNotes("", List.of()));
    String rev = "";
    if (!shared.isEmpty() || !notes.text().isEmpty() || !notes.scenarios().isEmpty()) {
      rev = digest(json.writeValueAsBytes(List.of(shared, notes)));
    }
    Path comments = file.getParent().resolve("application-memory").resolve(project(key))
        .resolve("jira-comments").resolve(key + ".txt");
    if (Files.exists(comments)) rev = digest(json.writeValueAsBytes(List.of(rev, Files.readString(comments))));
    return new Edit(shared, notes.text(), notes.scenarios(), rev);
  }

  Edit read(String key) throws IOException {
    return read(data(), key);
  }

  ProjectRules rules(String project) throws IOException {
    return rules(data(), ApplicationMemory.key(project));
  }

  private ProjectRules rules(Data data, String project) throws IOException {
    String text = sharedRules(data, project);
    // The project-only editor must not conflict with an unrelated story-only edit.
    return new ProjectRules(text, text.isEmpty() ? "" : digest(json.writeValueAsBytes(text)));
  }

  synchronized ProjectRules saveRules(String project, ProjectRules edit) throws IOException {
    project = ApplicationMemory.key(project);
    var data = data();
    if (edit == null || !Objects.equals(rules(data, project).revision(), edit.revision()))
      throw new IllegalStateException(
          "Application rules changed in another window. Reload before saving.");
    String text = clean(edit.projectKnowledge(), 40000);
    updateMarkdown(data, project, text);
    return rules(data, project);
  }

  private static String digest(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException impossible) {
      throw new IllegalStateException(impossible);
    }
  }

  Map<String, String> revisions(Collection<String> keys) throws IOException {
    Data snapshot = data();
    var revisions = new HashMap<String, String>();
    for (String key : keys) revisions.put(key, read(snapshot, key).revision());
    return revisions;
  }

  synchronized Edit save(String key, Edit input) throws IOException {
    var d = data();
    if (input == null || !Objects.equals(read(d, key).revision(), input.revision()))
      throw new IllegalStateException(
          "Knowledge changed in another window. Reload it before saving.");
    String shared = clean(input.projectKnowledge(), 40000);
    String local = clean(input.storyKnowledge(), 24000);
    if (input.scenarios() == null || input.scenarios().size() > 100)
      throw new IllegalArgumentException("Provide up to 100 added scenarios.");
    var extras = new ArrayList<Extra>();
    var names = new HashSet<String>();
    for (var item : input.scenarios()) {
      if (item == null
          || item.steps() == null
          || item.steps().isEmpty()
          || item.steps().size() > 100)
        throw new IllegalArgumentException("Each scenario needs between 1 and 100 steps.");
      String title = required(item.title(), 250), expected = required(item.expected(), 4000);
      if (!names.add(title.toLowerCase(Locale.ROOT)))
        throw new IllegalArgumentException("Use a distinct name for each added scenario.");
      if (item.actionIds().size() > 100
          || item.actionIds().stream()
              .anyMatch(id -> id == null || id.isBlank() || id.length() > 160))
        throw new IllegalArgumentException("Check the selected action IDs.");
      extras.add(
          new Extra(
              title,
              item.steps().stream().map(s -> required(s, 2000)).toList(),
              expected,
              item.actionIds()));
    }
    updateMarkdown(d, project(key), shared);
    if (local.isEmpty() && extras.isEmpty()) d.stories.remove(key);
    else d.stories.put(key, new StoryNotes(local, extras));
    persist(d);
    return read(d, key);
  }

  private void persist(Data d) throws IOException {
    Path tmp = Files.createTempFile(file.getParent(), ".knowledge-", ".tmp");
    try {
      json.writerWithDefaultPrettyPrinter().writeValue(tmp.toFile(), d);
      try {
        Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(tmp);
    }
  }

  private static String clean(String s, int max) {
    String text = Objects.toString(s, "").strip();
    if (text.length() > max)
      throw new IllegalArgumentException("Text exceeds the field limit of " + max + " characters.");
    return text;
  }

  private static String required(String s, int max) {
    String text = clean(s, max);
    if (text.isEmpty())
      throw new IllegalArgumentException(
          "Fill in the scenario title, every step and the expected result.");
    return text;
  }
}
