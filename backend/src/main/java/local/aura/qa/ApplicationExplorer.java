package local.aura.qa;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.microsoft.playwright.*;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import com.microsoft.playwright.options.WaitUntilState;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * Inventories visible application navigation and labels. Never submits forms or clicks controls.
 */
final class ApplicationExplorer {
  record Control(String role, String label, String selector) {}

  record Link(String label, String path) {}

  record PageFact(
      String path, String title, String heading, List<Control> controls, List<Link> links) {}

  record Discovery(String startUrl, List<PageFact> pages, List<String> notes) {}

  private record Visit(URI url, int depth) {}

  private static final ObjectMapper JSON = new ObjectMapper();
  private static final int MAX_PAGES = 10, MAX_DEPTH = 2, MAX_PENDING = 40;
  private static final Duration TIME_BUDGET = Duration.ofSeconds(45);
  // Avoid command endpoints, sign-in flows, record downloads and value-bearing URLs.
  private static final Pattern ACTION =
      Pattern.compile(
          "(?i)(?:^|[^a-z0-9])(?:logout|logoff|log[ -]?out|sign[ -]?(?:in|out)|sso|oauth2?|"
              + "authorize|callback|reset|delete|remove|destroy|purge|revoke|disable|enable|archive|restore|"
              + "cancel|submit|save|approve|reject|accept|decline|send|publish|create|add|new|"
              + "edit|update|change|toggle|complete|assign|claim|close|execute|trigger|run|retry|"
              + "import|export|download|upload|unsubscribe|activate|deactivate|token|password)"
              + "(?:$|[^a-z0-9])");
  private static final Pattern RECORD =
      Pattern.compile(
          "(?i)(?:^|/)(?:[0-9]+|[a-f0-9]{8}-[a-f0-9-]{24,}|[a-z]+-[0-9]+|[a-z0-9_-]{65,})(?:/|$)");
  private static final Pattern NAMED_RECORD =
      Pattern.compile(
          "(?i)/(?:users?|customers?|clients?|people|contacts?|members?)/(?!(?:list|overview|search|dashboard|directory|settings)(?:/|$))[^/]+");
  private static final Pattern DOCUMENT_EXTENSION =
      Pattern.compile("(?i)\\.(?:html?|aspx?|jsp|php)$");
  private static final Set<String> RESOURCES =
      Set.of("script", "stylesheet", "font", "image", "xhr", "fetch");

  private ApplicationExplorer() {}

  static URI validateStart(String raw) throws IOException {
    if (raw == null || raw.isBlank() || raw.length() > 2000) throw invalidStart();
    try {
      URI u = new URI(raw.strip());
      if (u.getHost() == null || u.getUserInfo() != null || u.getPort() == 0 || u.getPort() > 65535)
        throw invalidStart();
      String host = u.getHost().toLowerCase(Locale.ROOT);
      String scheme = Objects.toString(u.getScheme(), "").toLowerCase(Locale.ROOT);
      boolean local = Set.of("127.0.0.1", "localhost", "[::1]").contains(host);
      if (!("https".equals(scheme) || (local && "http".equals(scheme)))) throw invalidStart();
      if (!eligiblePage(u)) throw invalidStart();
      int port = u.getPort();
      if (port == ("https".equals(scheme) ? 443 : 80)) port = -1;
      return new URI(
          scheme,
          null,
          host,
          port,
          u.getPath().isEmpty() ? "/" : u.getPath(),
          null,
          u.getFragment());
    } catch (URISyntaxException | IllegalArgumentException e) {
      throw invalidStart();
    }
  }

  private static IOException invalidStart() {
    return new IOException(
        "Enter an HTTPS application landing page (or HTTP localhost) without credentials, query"
            + " parameters, record IDs, or an action URL.");
  }

  private static boolean safePath(String path) {
    return path != null
        && path.length() <= 650
        && !path.contains("\\")
        && !path.contains("//")
        && !path.contains("%")
        && !path.contains(";")
        && !path.contains("@")
        && !path.contains("?")
        && !path.contains("#")
        && path.chars().noneMatch(Character::isISOControl)
        && Arrays.stream(path.split("/")).noneMatch(s -> s.equals(".") || s.equals(".."))
        && !actionLike(path);
  }

  private static boolean actionLike(String value) {
    return ACTION.matcher(value.replaceAll("([a-z])([A-Z])", "$1-$2")).find();
  }

  private static boolean eligiblePage(URI u) {
    String path = u.getPath();
    if (u.getRawQuery() != null
        || u.getRawUserInfo() != null
        || !safePath(path)
        || RECORD.matcher(path).find()
        || NAMED_RECORD.matcher(path).find()
        || path.matches(".*[0-9]{5,}.*")) return false;
    String tail = path.substring(path.lastIndexOf('/') + 1);
    if (tail.contains(".") && !DOCUMENT_EXTENSION.matcher(tail).find()) return false;
    String hash = u.getFragment();
    return hash == null
        || (hash.startsWith("/")
            && hash.matches("/[a-zA-Z0-9/_-]{1,200}")
            && safePath(hash)
            && !NAMED_RECORD.matcher(hash).find()
            && !RECORD.matcher(hash).find());
  }

  private static boolean sameOrigin(URI a, URI b) {
    return b != null
        && b.getUserInfo() == null
        && b.getHost() != null
        && a.getHost() != null
        && a.getScheme().equalsIgnoreCase(b.getScheme())
        && a.getHost().equalsIgnoreCase(b.getHost())
        && port(a) == port(b);
  }

  private static int port(URI u) {
    return u.getPort() >= 0 ? u.getPort() : "https".equalsIgnoreCase(u.getScheme()) ? 443 : 80;
  }

  private static String path(URI u) {
    return (u.getRawPath().isEmpty() ? "/" : u.getRawPath())
        + (u.getRawFragment() == null ? "" : "#" + u.getRawFragment());
  }

  static Discovery explore(String url) throws IOException {
    URI start = validateStart(url);
    var driver =
        new Playwright.CreateOptions().setEnv(Map.of("PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD", "1"));
    var launch = new BrowserType.LaunchOptions().setHeadless(true).setTimeout(20_000);
    String executable = System.getenv("AURA_CHROMIUM_PATH");
    if (executable != null && !executable.isBlank()) launch.setExecutablePath(Path.of(executable));
    var options =
        new Browser.NewContextOptions()
            .setViewportSize(1280, 800)
            .setAcceptDownloads(false)
            .setServiceWorkers(ServiceWorkerPolicy.BLOCK);
    String session = System.getenv("AURA_BROWSER_STATE_PATH");
    if (session != null && !session.isBlank()) {
      Path f = Path.of(session);
      if (!Files.isRegularFile(f) || !Files.isReadable(f))
        throw new IOException("The configured browser session file is unavailable.");
      options.setStorageStatePath(f);
    }
    try (Playwright pw = Playwright.create(driver);
        Browser browser = pw.chromium().launch(launch);
        BrowserContext ctx = browser.newContext(options)) {
      return visitPages(ctx, start);
    } catch (PlaywrightException e) {
      throw new IOException(
          "Could not explore the application with the local browser. Check browser installation and"
              + " access to the application.");
    }
  }

  private static Discovery visitPages(BrowserContext ctx, URI start) throws IOException {
    var queue = new ArrayDeque<Visit>();
    var seen = new LinkedHashSet<String>();
    var pages = new ArrayList<PageFact>();
    var notes = new LinkedHashSet<String>();
    queue.add(new Visit(start, 0));
    seen.add(path(start));
    URI[] expected = {start};
    AtomicInteger requests = new AtomicInteger();
    ctx.routeWebSocket("**/*", socket -> socket.close());
    ctx.route("**/*", route -> readOnlyRequest(route, expected[0], requests));
    long deadline = System.nanoTime() + TIME_BUDGET.toNanos();
    int attempts = 0;
    while (!queue.isEmpty() && attempts < MAX_PAGES && System.nanoTime() < deadline) {
      if (Thread.currentThread().isInterrupted())
        throw new IOException("Application exploration was interrupted.");
      Visit visit = queue.removeFirst();
      expected[0] = visit.url();
      requests.set(0);
      attempts++;
      try (Page page = ctx.newPage()) {
        var response =
            page.navigate(
                visit.url().toASCIIString(),
                new Page.NavigateOptions()
                    .setWaitUntil(WaitUntilState.DOMCONTENTLOADED)
                    .setTimeout(8_000));
        if (response == null || !response.ok()) throw new IllegalStateException();
        String mime = response.headers().getOrDefault("content-type", "").toLowerCase(Locale.ROOT);
        if (!mime.contains("text/html") && !mime.contains("application/xhtml+xml"))
          throw new IllegalStateException();
        // Allow client-rendered navigation to settle without waiting for indefinitely polling
        // pages.
        try {
          page.waitForLoadState(
              com.microsoft.playwright.options.LoadState.NETWORKIDLE,
              new Page.WaitForLoadStateOptions().setTimeout(1_200));
        } catch (TimeoutError ignored) {
        }
        var fact = observe(page, start);
        if (fact == null || !path(visit.url()).equals(fact.path()))
          throw new IllegalStateException();
        pages.add(fact);
        for (var link : fact.links()) {
          if (seen.contains(link.path())) continue;
          if (visit.depth() == MAX_DEPTH || seen.size() >= MAX_PENDING) {
            notes.add(
                "Additional linked pages were outside this exploration's depth or page limit.");
            continue;
          }
          seen.add(link.path());
          queue.addLast(new Visit(start.resolve(link.path()), visit.depth() + 1));
        }
      } catch (RuntimeException unavailable) {
        if (attempts == 1)
          throw new IOException(
              "The starting page could not be inspected. Check the final signed-in page URL, the"
                  + " configured browser session, and access to the site.");
        notes.add("A linked page could not be inspected: " + path(visit.url()));
      }
    }
    if (!queue.isEmpty()) notes.add("The exploration reached its page or time limit.");
    return new Discovery(start.toASCIIString(), List.copyOf(pages), List.copyOf(notes));
  }

  static void readOnlyRequest(Route route, URI expected, AtomicInteger requests) {
    var request = route.request();
    try {
      URI uri = URI.create(request.url());
      boolean document = request.isNavigationRequest();
      boolean allowed =
          sameOrigin(expected, uri)
              && Set.of("GET", "HEAD").contains(request.method())
              && requests.incrementAndGet() <= 180
              && safePath(uri.getPath());
      if (document) {
        allowed &=
            uri.getRawQuery() == null
                && Objects.equals(expected.getRawPath(), uri.getRawPath())
                && "document".equals(request.resourceType())
                && request.frame().parentFrame() == null;
      } else {
        allowed &= RESOURCES.contains(request.resourceType());
        // Query-bearing data API calls can encode commands or secrets. Permit plain versioned
        // static assets.
        String q = uri.getRawQuery();
        if (q != null)
          allowed &=
              Set.of("script", "stylesheet", "font", "image").contains(request.resourceType())
                  && q.matches("(?i)(v|ver|version|hash)=[a-z0-9._-]{1,64}");
      }
      if (!allowed) {
        route.abort();
        return;
      }
      // A routed browser request could otherwise follow a redirect before the next route callback.
      var r = route.fetch(new Route.FetchOptions().setMaxRedirects(0).setTimeout(5_500));
      try {
        if (r.status() >= 300 && r.status() < 400 && r.headers().containsKey("location"))
          route.abort();
        else route.fulfill(new Route.FulfillOptions().setResponse(r));
      } finally {
        r.dispose();
      }
    } catch (RuntimeException unavailable) {
      try {
        route.abort();
      } catch (PlaywrightException closed) {
      }
    }
  }

  /**
   * Samples visible structural labels on the current page; no field values, table rows or body
   * text.
   */
  static PageFact observe(Page page, URI start) {
    try {
      URI current = URI.create(page.url());
      if (!sameOrigin(start, current) || !eligiblePage(current)) return null;
      var data = JSON.valueToTree(page.evaluate(SNAPSHOT));
      if (data.path("login").asBoolean()) return null;
      var controls = new ArrayList<Control>();
      for (var c : data.path("controls")) {
        String label = label(c.path("label").asText());
        if (!label.isBlank())
          controls.add(new Control(c.path("role").asText(), label, c.path("selector").asText("")));
      }
      var links = new LinkedHashMap<String, Link>();
      for (var l : data.path("links")) {
        String label = label(l.path("label").asText());
        if (label.isBlank() || actionLike(label)) continue;
        try {
          URI dest = URI.create(l.path("url").asText());
          if (sameOrigin(start, dest) && eligiblePage(dest) && !path(dest).equals(path(current)))
            links.putIfAbsent(path(dest), new Link(label, path(dest)));
        } catch (IllegalArgumentException invalid) {
        }
        if (links.size() == 30) break;
      }
      return new PageFact(
          path(current),
          label(data.path("title").asText()),
          label(data.path("heading").asText()),
          List.copyOf(controls),
          List.copyOf(links.values()));
    } catch (RuntimeException unavailable) {
      return null;
    }
  }

  private static String label(String str) {
    String s = str.strip().replaceAll("\\s+", " ");
    if (s.length() > 100
        || s.contains("@")
        || s.matches(".*[0-9]{4,}.*")
        || s.matches(
            "(?i).*(?:https?://|bearer |session=|token=|password=|welcome[, ]|logged in as).*"))
      return "";
    return s;
  }

  private static final String SNAPSHOT =
      """
() => {
  const visible = el => !el.closest('[hidden],[inert],[aria-hidden="true"],[data-aura-mask],tbody,[role="row"],[contenteditable="true"]') &&
    el.getClientRects().length>0 && getComputedStyle(el).visibility==='visible';
  const label = el => {
    const ids=(el.getAttribute('aria-labelledby')||'').split(/\\s+/).filter(Boolean);
    return (el.getAttribute('aria-label') || ids.map(i=>document.getElementById(i)?.textContent||'').join(' ').trim() ||
          (el.labels?.[0] && (() => {
            const copy=el.labels[0].cloneNode(true);
            copy.querySelectorAll('input,select,textarea,output,[hidden],[data-aura-mask]').forEach(n=>n.remove());
            return copy.textContent.trim();
          })()) ||
      (el.matches('button,a,h1,[role=button],[role=tab]') ? el.innerText : '') || el.getAttribute('title') || '').trim();
  };
  const selector = el => {
    if(el.matches('h1') && document.querySelectorAll('h1').length===1) return 'h1';
    for(const a of ['data-testid','data-test','id','name']){
      const v=el.getAttribute(a);
      if(!v || !/^[A-Za-z][\\w-]{0,60}$/.test(v) || /\\d{4,}/.test(v))continue;
      const s=el.localName+'['+a+'="'+v+'"]';
      if(document.querySelectorAll(s).length===1)return s;
    }
    return '';
  };
  const controls=[], links=[], signatures=new Set();
  const heading=Array.from(document.querySelectorAll('h1')).find(visible);
  for(const el of Array.from(document.querySelectorAll('h1,button,input,select,textarea,[role=button],[role=tab],[role=combobox]')).slice(0,600)) {
    if(controls.length>=45)break;
    if(!visible(el) || el.matches('input[type=password],input[type=hidden],input[type=file]'))continue;
    const name=label(el); if(!name || name.length>100)continue;
    const role=el.getAttribute('role') || ({h1:'heading',button:'button',select:'combobox',textarea:'textbox'}[el.localName]) ||
      ({checkbox:'checkbox',radio:'radio',submit:'button',button:'button'}[el.type]) || 'textbox';
    const s=selector(el), sig=[role,name,s].join('|');if(signatures.has(sig))continue;
    signatures.add(sig);controls.push({label:name,role,selector:s});
  }
  for(const a of Array.from(document.querySelectorAll('a[href]')).slice(0,600)) {
    if(links.length>=120)break;
    if(!visible(a) || a.hasAttribute('download') || a.hasAttribute('onclick') || a.hasAttribute('data-method') ||
      a.hasAttribute('data-turbo-method') || a.hasAttribute('ping') || a.matches('[role=button], [rel~=nofollow i]'))continue;
    const href=a.getAttribute('href')||'';
    if(href.startsWith('#') && !href.startsWith('#/'))continue;
    const name=label(a);
    if(name && name.length<=100)links.push({label:name,url:a.href});
  }
  return { title:document.title.slice(0,101),heading:heading?label(heading):'',controls,links,
    login:Array.from(document.querySelectorAll('input[type=password]')).some(visible) };
}
""";
}
