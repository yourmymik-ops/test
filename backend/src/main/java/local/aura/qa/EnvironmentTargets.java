package local.aura.qa;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.util.regex.*;

/** Per-project landing pages. Scenario paths are relative to their environment's origin. */
final class EnvironmentTargets {
  private final Path root;
  EnvironmentTargets(Path root) { this.root = root; }
  private Path path(String key) {
    return root.resolve("application-memory").resolve(ApplicationMemory.key(key)).resolve("Application.md");
  }
  record Pair(String test, String beta) {}
  private static final Pattern LINE = Pattern.compile("(?im)^\\s*(?:[-*] )?(TEST|BETA)[ _-]+URL\\s*:\\s*(https?://\\S+)\\s*$");
  Pair read(String key) throws IOException {
    Path file = path(key);
    if (!Files.exists(file)) file = root.resolve("application-memory").resolve(ApplicationMemory.key(key)+".md");
    String test="", beta="";
    if (Files.exists(file)) {
      var m=LINE.matcher(Files.readString(file));
      while(m.find()) { if(m.group(1).equalsIgnoreCase("TEST")) test=m.group(2); else beta=m.group(2); }
    }
    return new Pair(test,beta);
  }
  static String origin(URI url) { return url.getScheme()+"://"+url.getRawAuthority(); }
  static Pair validate(String test,String beta) throws IOException {
    var a=ApplicationExplorer.validateStart(test);
    if(beta==null || beta.isBlank()) return new Pair(a.toString(),"");
    var b=ApplicationExplorer.validateStart(beta.trim());
    if(origin(a).equalsIgnoreCase(origin(b)) || !a.getPath().equals(b.getPath()) || !java.util.Objects.equals(a.getFragment(),b.getFragment()))
      throw new IllegalArgumentException("Use separate TEST and BETA origins with matching application landing paths.");
    return new Pair(a.toString(),b.toString());
  }
  void save(String key,Pair pair) throws IOException {
    var file=path(key); Files.createDirectories(file.getParent());
    String old=Files.exists(file)?Files.readString(file):"";
    String body=LINE.matcher(old).replaceAll("").strip();
    var tmp=Files.createTempFile(file.getParent(),".targets-",".tmp");
    try {
      Files.writeString(tmp,(body.isEmpty()?"":body+"\n\n")+"TEST URL: "+pair.test()+"\n"+(pair.beta().isEmpty()?"":"BETA URL: "+pair.beta()+"\n"));
      try { Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
      catch(AtomicMoveNotSupportedException e){Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING);}
    } finally {Files.deleteIfExists(tmp);}
  }
  String betaOrigin(String project,String planOrigin) throws IOException {
    var p=read(project);
    if(p.test().isBlank()||p.beta().isBlank())throw new IOException("Set the TEST and BETA URLs in Application setup before running Beta.");
    validate(p.test(),p.beta());
    if(!URI.create(origin(URI.create(p.test()))).equals(URI.create(planOrigin))) throw new IOException("The saved plan belongs to a different TEST origin. Check application setup and recreate the plan.");
    return origin(URI.create(p.beta()));
  }
}
