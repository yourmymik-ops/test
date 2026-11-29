package local.aura.qa;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class KnowledgeAndPushTest {
  @TempDir Path root;
  final ObjectMapper json = new ObjectMapper();

  @Test
  void projectGuidanceIsSharedAndAnAddedActionRecipeIsExecutable() throws Exception {
    Files.copy(Path.of("../config/workflows.example.json"), root.resolve("workflows.json"));
    var planner = new Planner(json, root.resolve("workflows.json"), null);
    var issue =
        new JiraPoller.Issue(
            "APP-123",
            "Request overview",
            "",
            "The request overview heading is visible and reads Request overview.",
            "Sprint 4");
    var shared = "The request overview is visible to the reviewing team.";
    var extra =
        new GuidanceStore.Extra(
            "Reopen this request",
            List.of("Open the overview.", "Reload and read the heading."),
            issue.acceptanceCriteria(),
            List.of("open-overview", "reopen-overview", "verify-overview"));
    var saved =
        planner.guidance.save(
            issue.key(),
            new GuidanceStore.Edit(shared, "Read the heading after reload.", List.of(extra), ""));
    assertEquals(shared, planner.guidance.read("APP-124").projectKnowledge());
    assertEquals("", planner.guidance.read("APP-124").storyKnowledge());
    assertTrue(planner.guidance.read("OTHER-1").projectKnowledge().isEmpty());
    var plan = planner.prepare(issue, "");
    assertTrue(
        plan.cases().stream()
            .anyMatch(c -> c.title().equals(extra.title()) && c.recipe().size() == 4));
    assertTrue(plan.cases().stream().anyMatch(c -> c.category().equals("Project knowledge")));
    assertTrue(planner.stillApproved(issue.key(), plan));
    assertTrue(planner.guidanceMatches(issue.key(), plan));
    assertThrows(
        IllegalStateException.class,
        () -> planner.guidance.save(issue.key(), new GuidanceStore.Edit("", "", List.of(), "")));
    planner.guidance.save(
        issue.key(), new GuidanceStore.Edit(shared, "Updated rule.", List.of(), saved.revision()));
    assertFalse(planner.guidanceMatches(issue.key(), plan));
  }

  @Test
  void gitCatchUpPersistsOnlyAfterDurableDelivery() throws Exception {
    var watch = new PushWatcher.Watch("APP-123", root.toString(), "origin", "uat/APP-123");
    json.writeValue(root.resolve("push-watches.json").toFile(), List.of(watch));
    var tip = new AtomicReference<>("a".repeat(40));
    var deliveries = new ArrayList<String>();
    try (var watcher =
        new PushWatcher(
            root,
            json,
            (key, id) -> {
              deliveries.add(id);
              throw new IOException("story is pending");
            },
            w -> tip.get())) {
      watcher.poll();
      assertTrue(deliveries.isEmpty());
      tip.set("b".repeat(40));
      watcher.poll();
      assertEquals("Retry scheduled", watcher.status().get("state"));
    }
    try (var resumed =
        new PushWatcher(root, json, (key, id) -> deliveries.add(id), w -> tip.get())) {
      resumed.poll();
      resumed.poll();
      assertEquals(2, deliveries.size());
      assertEquals(deliveries.getFirst(), deliveries.getLast());
      tip.set("a".repeat(40));
      resumed.poll();
      assertEquals(3, deliveries.size());
    }
  }
}
