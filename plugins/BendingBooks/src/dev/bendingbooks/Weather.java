package dev.bendingbooks;

import me.moros.bending.api.ability.element.Element;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

/**
 * Element weather: the world changes how strong each element is.
 * Fire: noon +15%, day +5%, night -10%, rain -20%. Water: night +15%, full moon night +30%, day -5%, rain +10%.
 * Earth: underground +15%. Air: Y 120+ +15%, Y 180+ +25%, underground -10%.
 */
final class Weather {
  private Weather() {
  }

  static double mult(Player p, Element element) {
    if (element == null) {
      return 1;
    }
    World w = p.getWorld();
    if (w.getEnvironment() != World.Environment.NORMAL) {
      return element == Element.FIRE && w.getEnvironment() == World.Environment.NETHER ? 1.1 : 1;
    }
    Location loc = p.getLocation();
    long time = w.getTime();
    boolean night = time >= 13000 && time <= 23000;
    boolean noon = time >= 5000 && time <= 7000;
    boolean fullMoon = (w.getFullTime() / 24000L) % 8 == 0;
    boolean underground = w.getHighestBlockYAt(loc.getBlockX(), loc.getBlockZ()) > loc.getBlockY() + 3;
    boolean rain = w.hasStorm() && !underground;
    double y = loc.getY();
    return switch (element) {
      case FIRE -> (noon ? 1.15 : night ? 0.9 : 1.05) * (rain ? 0.8 : 1);
      case WATER -> (night ? (fullMoon ? 1.3 : 1.15) : 0.95) + (rain ? 0.1 : 0);
      case EARTH -> underground ? 1.15 : 1;
      case AIR -> underground ? 0.9 : y >= 180 ? 1.25 : y >= 120 ? 1.15 : 1;
    };
  }

  /** "Noon: firebending +15%" style text, or empty when neutral. */
  static String describe(Player p, Element element) {
    double m = mult(p, element);
    if (Math.abs(m - 1) < 0.01 || element == null) {
      return "";
    }
    int pct = (int) Math.round((m - 1) * 100);
    return BendingBooksPlugin.elementName(element) + "bending " + (pct > 0 ? "+" : "") + pct + "% from the world around you.";
  }
}
