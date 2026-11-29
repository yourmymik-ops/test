package local.aura.qa;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

class ApplicationExplorerTest {
  @Test
  void normalizesAStartPageWithoutChangingItsRoute() throws Exception {
    assertEquals(
        "https://example.test/",
        ApplicationExplorer.validateStart("https://EXAMPLE.test:443").toString());
    assertEquals(
        "http://localhost:9080/app/#/overview",
        ApplicationExplorer.validateStart("http://localhost:9080/app/#/overview").toString());
  }

  @Test
  void rejectsCredentialBearingAndRecordOrActionUrls() {
    for (String input :
        List.of(
            "file:///tmp/private",
            "http://example.test/",
            "https://name:pass@example.test/",
            "https://example.test/overview?ticket=secret",
            "https://example.test/logout",
            "https://example.test/records/91834",
            "https://example.test/#access_token=private",
            "https://example.test/app/deleteRecord",
            "https://example.test/app/%6cogout",
            "https://example.test/../../elsewhere",
            "https://example.test/app/file.pdf",
            "https://example.test/app%2f%2felse"))
      assertThrows(IOException.class, () -> ApplicationExplorer.validateStart(input), input);
  }

  @Test
  void inventoriesVisibleNavigationAndKeepsRecordDataAndMutationsOut() throws Exception {
    String chrome = System.getenv("AURA_CHROMIUM_PATH");
    Assumptions.assumeTrue(
        chrome != null && Files.isExecutable(Path.of(chrome)),
        "Set AURA_CHROMIUM_PATH to run the real browser fixture.");
    var accesses = new CopyOnWriteArrayList<String>();
    var outside = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    outside.createContext(
        "/",
        x -> {
          accesses.add("OUTSIDE");
          x.sendResponseHeaders(200, -1);
          x.close();
        });
    outside.start();
    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    String external = "http://127.0.0.1:" + outside.getAddress().getPort() + "/outside";
    server.createContext(
        "/",
        x -> {
          String p = x.getRequestURI().getPath();
          accesses.add(x.getRequestMethod() + " " + p);
          if (p.equals("/forward")) {
            x.getResponseHeaders().set("Location", external);
            x.sendResponseHeaders(302, -1);
            x.close();
            return;
          }
          String html =
              p.equals("/landing")
                  ? """
<title>Example workspace</title>
<h1>Review dashboard</h1>
<nav><a href="/reports">Review reports</a><a href="/reports">Other route to reports</a></nav>
<button id="discard-btn">Discard changes</button>
          <label><span>Filter requests</span><input id="filter-field" value="secret-account"></label>
<span>real-client-name</span><table><tbody><tr><td><button>Private person</button></td></tr></tbody></table>
<div hidden><button>Hidden button</button></div>
<a href="/logout">Log out</a><a href="/remove/item">Remove item</a>
<a href="/accounts/91834">Confidential account</a><a href="/reports?token=private">private token</a>
          <a href="/people/private-person">Person profile</a>
<a href="/forward">Forward</a><a href="%s">External</a><img src="/delete/record">
<script>fetch('/mutation', {method:'POST'}).catch(()=>{});</script>
"""
                      .formatted(external)
                  : "<title>Reports</title><h1>Review reports</h1><a href='/landing'>Overview</a>";
          byte[] b = html.getBytes(StandardCharsets.UTF_8);
          x.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
          x.sendResponseHeaders(200, b.length);
          x.getResponseBody().write(b);
          x.close();
        });
    server.start();
    try {
      var result =
          ApplicationExplorer.explore(
              "http://127.0.0.1:" + server.getAddress().getPort() + "/landing");
      assertEquals(
          List.of("/landing", "/reports"),
          result.pages().stream().map(ApplicationExplorer.PageFact::path).toList());
      var home = result.pages().getFirst();
      assertEquals("Review dashboard", home.heading());
      assertTrue(
          home.controls().stream()
              .anyMatch(c -> c.label().equals("Filter requests") && !c.selector().isEmpty()));
      assertTrue(home.controls().stream().anyMatch(c -> c.label().equals("Discard changes")));
      assertTrue(home.links().stream().anyMatch(l -> l.label().equals("Review reports")));
      for (String hidden :
          List.of(
              "Hidden button",
              "Private person",
              "secret-account",
              "real-client-name",
              "token=",
              "91834")) assertFalse(result.toString().contains(hidden), hidden);
      assertTrue(result.notes().stream().anyMatch(n -> n.contains("/forward")));
      assertFalse(
          accesses.stream()
              .anyMatch(
                  a ->
                      a.startsWith("POST")
                          || a.matches(".*(logout|remove|delete|91834|mutation|OUTSIDE).*")),
          accesses.toString());
      assertEquals(1, accesses.stream().filter("GET /reports"::equals).count());
    } finally {
      server.stop(0);
      outside.stop(0);
    }
  }
}
