package local.aura.qa;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApplicationDiscoveryTest {
  @TempDir Path root;
  final ObjectMapper json = new ObjectMapper();
  final String url = "https://qa.example.test/tasks";

  @Test
  void firstExplorationCanResumeWithoutAStoryAndDuplicateClicksDoNotStartTwoBrowsers()
      throws Exception {
    var memory = new ApplicationMemory(root, json);
    memory.begin("APP", url, "TEST");
    var restored = new ApplicationMemory(root, json);
    var opening = new CountDownLatch(1);
    var continueWalk = new CountDownLatch(1);
    var page =
        new ApplicationExplorer.PageFact("/tasks", "Tasks", "Task review", List.of(), List.of());
    try (var jobs =
        new ApplicationDiscovery(
            restored,
            target -> {
              opening.countDown();
              try {
                if (!continueWalk.await(5, TimeUnit.SECONDS))
                  throw new java.io.IOException("Timed out.");
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new java.io.IOException("Interrupted.");
              }
              return new ApplicationExplorer.Discovery(target, List.of(page), List.of());
            })) {
      jobs.resume();
      assertTrue(opening.await(3, TimeUnit.SECONDS));
      assertThrows(IllegalStateException.class, () -> jobs.start("app", url, "TEST"));
      continueWalk.countDown();
      var until = Instant.now().plusSeconds(3);
      while (restored.profile("APP").status().equals("Exploring") && Instant.now().isBefore(until))
        Thread.sleep(15);
      assertEquals(List.of(page), new ApplicationMemory(root, json).profile("APP").pages());
      assertEquals("Ready", restored.profile("APP").status());
    }
  }

  @Test
  void applicationRulesPersistBeforeFirstStoryAndRespectStoryEdits() throws Exception {
    var store = new GuidanceStore(root, json);
    var initial = store.rules("FIN");
    assertTrue(initial.projectKnowledge().isEmpty());
    var saved =
        store.saveRules(
            "FIN",
            new GuidanceStore.ProjectRules("Task owners review the summary.", initial.revision()));
    var firstStory = store.read("FIN-123");
    assertEquals(saved.projectKnowledge(), firstStory.projectKnowledge());
    store.save(
        "FIN-123",
        new GuidanceStore.Edit(
            firstStory.projectKnowledge(),
            "Check the submitted state.",
            List.of(),
            firstStory.revision()));
    store.saveRules(
        "FIN",
        new GuidanceStore.ProjectRules("Task owners verify the saved state.", saved.revision()));
    assertThrows(IllegalStateException.class, () -> store.saveRules("FIN", saved));
    var afterRestart = new GuidanceStore(root, json).read("FIN-123");
    assertEquals("Check the submitted state.", afterRestart.storyKnowledge());
    assertEquals("Task owners verify the saved state.", afterRestart.projectKnowledge());
  }
}
