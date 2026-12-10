package dev.korrapack;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Applies the server owner's preferred Bending settings to plugins/Bending/bending.conf, once.
 * After the values are confirmed in the file, a marker is written so later manual edits are kept.
 */
final class ConfPresets {
  private static final Logger LOG = Logger.getLogger("KorraPack");
  private static final Path CONF = Path.of("plugins", "Bending", "bending.conf");
  private static final Path MARKER = Path.of("plugins", "Bending", "addons", "korrapack-presets-v2.txt");

  private ConfPresets() {
  }

  static void apply() {
    try {
      if (Files.exists(MARKER) || !Files.isRegularFile(CONF)) {
        return;
      }
      Map<String, Map<String, String>> presets = new LinkedHashMap<>();
      Map<String, String> fireJet = new LinkedHashMap<>();
      // Jet chain: every jet flies 3s and has a 5s cooldown after it ends (matches JetBlast / JetBlaze).
      fireJet.put("cooldown", "5000");
      fireJet.put("duration", "3000");
      fireJet.put("jet-blast-cooldown", "5000");
      fireJet.put("jet-blast-duration", "3000");
      presets.put("firejet", fireJet);
      presets.put("earthtunnel", Map.of("persistent", "true"));

      String text = Files.readString(CONF, StandardCharsets.UTF_8);
      String updated = text;
      boolean allPresent = true;
      for (var entry : presets.entrySet()) {
        int[] span = block(updated, entry.getKey());
        if (span == null) {
          allPresent = false;
          continue;
        }
        String body = updated.substring(span[0], span[1]);
        String newBody = body;
        for (var kv : entry.getValue().entrySet()) {
          Pattern p = Pattern.compile("(?m)^(\\s*" + Pattern.quote(kv.getKey()) + "\\s*[=:]\\s*)([^\\s#]+)");
          Matcher m = p.matcher(newBody);
          if (m.find()) {
            if (!m.group(2).equals(kv.getValue())) {
              allPresent = false;
              newBody = newBody.substring(0, m.start(2)) + kv.getValue() + newBody.substring(m.end(2));
            }
          } else {
            allPresent = false;
          }
        }
        updated = updated.substring(0, span[0]) + newBody + updated.substring(span[1]);
      }
      if (allPresent) {
        Files.writeString(MARKER, "KorraPack applied its Bending presets. Delete this file to apply them again.\n");
        LOG.info("KorraPack: Bending presets confirmed (FireJet, EarthTunnel).");
        return;
      }
      if (!updated.equals(text)) {
        Files.writeString(CONF, updated, StandardCharsets.UTF_8);
        LOG.info("KorraPack: applied presets to bending.conf (FireJet 3s flight / 5s cooldown for the jet chain, permanent EarthTunnel). Run /bending reload if they don't show up.");
      }
    } catch (Exception e) {
      LOG.warning("KorraPack: could not apply bending.conf presets: " + e);
    }
  }

  /** Finds the body of "name {" ... "}" (between the braces). */
  private static int[] block(String text, String name) {
    Matcher m = Pattern.compile("(?m)^\\s*\"?" + Pattern.quote(name) + "\"?\\s*[=:]?\\s*\\{").matcher(text);
    if (!m.find()) {
      return null;
    }
    int start = m.end();
    int depth = 1;
    for (int i = start; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c == '{') {
        depth++;
      } else if (c == '}') {
        depth--;
        if (depth == 0) {
          return new int[]{start, i};
        }
      }
    }
    return null;
  }
}
