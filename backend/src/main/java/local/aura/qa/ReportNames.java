package local.aura.qa;

import java.text.Normalizer;

final class ReportNames {
  private ReportNames() {}

  static String stem(String key, String title) {
    String name =
        Normalizer.normalize(title == null ? "" : title, Normalizer.Form.NFC)
            .replaceAll("[<>:\"/\\\\|?*\\p{Cc}\\p{Cf}]", " ")
            .replaceAll("\\s+", " ")
            .strip();
    if (name.codePointCount(0, name.length()) > 64)
      name = name.substring(0, name.offsetByCodePoints(0, 64));
    name = name.replaceFirst("[. ]+$", "");
    return name.isEmpty() ? key : key + " - " + name;
  }

  static String document(String stem, String kind) {
    return (stem == null ? "" : stem + " - ") + kind + ".docx";
  }
}
