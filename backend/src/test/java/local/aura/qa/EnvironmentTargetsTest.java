package local.aura.qa;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class EnvironmentTargetsTest {
  @TempDir Path root;
  @Test void existingMarkdownAndFailClosed() throws Exception {
    var t=new EnvironmentTargets(root);
    Files.createDirectories(root.resolve("application-memory"));
    Files.writeString(root.resolve("application-memory/APP.md"),"TEST URL: https://test.example.com/events\nBETA URL: https://beta.example.com/events\n");
    assertEquals("https://beta.example.com",t.betaOrigin("APP","https://test.example.com"));
    assertThrows(Exception.class,()->t.betaOrigin("APP","https://wrong.example.com"));
    assertThrows(Exception.class,()->t.betaOrigin("OTHER","https://test.example.com"));
  }
  HttpServer site(String label) throws Exception {
    var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
    server.createContext("/review",x->{var bytes=("<html><h1>Review</h1><button id='approve'>"+label+"</button></html>").getBytes();
      x.getResponseHeaders().set("Content-Type","text/html");x.sendResponseHeaders(200,bytes.length);try(var out=x.getResponseBody()){out.write(bytes);}});
    server.start();return server;
  }
  static String origin(HttpServer server){return "http://127.0.0.1:"+server.getAddress().getPort();}
  static void idle(Engine e)throws Exception {for(int i=0;i<1800;i++){synchronized(e){if(e.store.state.queue.isEmpty())return;}Thread.sleep(50);}fail("Run timeout");}
  @Test void jiraBetaReusesTestCasesAndRetryKeepsTestEvidence() throws Exception {
    Assumptions.assumeTrue(System.getenv("AURA_CHROMIUM_PATH")!=null);
    var test=site("Approve");var beta=site("Decline");
    try(var e=new Engine(root,new ObjectMapper(),origin(test),null)){
      var m=e.applicationMemory();
      String url=origin(test)+"/review";
      m.finish("APP",m.begin("APP",url,"TEST"),ApplicationExplorer.explore(url).pages(),"");
      e.targets.save("APP",EnvironmentTargets.validate(url,origin(beta)+"/review"));
      var issue=new JiraPoller.Issue("APP-17","Review approvals","","The Approve button is visible on the Review page.","Sprint 7");
      e.start();e.accept(new JiraPoller.Transition("board/17/1/Ready to Test","Ready to Test","2026-01-01T00:00:00Z",issue));idle(e);
      e.request("APP-17","run",null,"",UUID.randomUUID().toString());idle(e);
      var s=e.store.state.stories.get("APP-17");var first=s.latest();var id=first.results.entrySet().stream().filter(x->"PASS".equals(x.getValue().status())).findFirst().orElseThrow().getKey();
      e.accept(new JiraPoller.Transition("board/17/2/Ready for Beta","Ready for Beta","2026-01-02T00:00:00Z",issue));idle(e);
      assertEquals("BETA",s.latest().environment);assertEquals("FAIL",s.latest().results.get(id).status());
      assertEquals(first.version,s.latest().version);
      e.request("APP-17","retry-beta",id,"",UUID.randomUUID().toString());idle(e);
      assertEquals(Set.of(id),s.latest().results.keySet());assertEquals("BETA",s.latest().environment);
      assertEquals("PASS",first.results.get(id).status());
      var story = new ObjectMapper().valueToTree(e.dashboard(Map.of())).path("stories")
          .findParents("runs").stream().filter(node -> "APP-17".equals(node.path("key").asText())).findFirst().orElseThrow();
      for (var run : story.path("runs")) {
        for (var item : run.path("cases")) {
          if (!id.equals(item.path("id").asText())) continue;
          boolean failed = "FAIL".equals(item.path("status").asText());
          assertEquals(failed, !item.path("suggestion").asText().isBlank());
          assertEquals(failed, !item.path("architectReview").asText().isBlank());
        }
      }
    }finally{test.stop(0);beta.stop(0);}
  }
}
