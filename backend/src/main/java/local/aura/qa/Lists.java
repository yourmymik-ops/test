package local.aura.qa;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class Lists {
  private Lists() {}

  static <T> T last(List<T> values) {
    return values.get(values.size() - 1);
  }

  static <T> List<T> newestFirst(List<T> values) {
    var copy = new ArrayList<>(values);
    Collections.reverse(copy);
    return copy;
  }
}
