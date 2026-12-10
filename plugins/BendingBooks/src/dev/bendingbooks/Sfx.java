package dev.bendingbooks;

import org.bukkit.Location;
import org.bukkit.SoundCategory;
import org.bukkit.entity.Player;

/** 1.6.1: the Frontier's own sounds (resource pack, assets/frontier/sounds). Kept quiet on purpose. */
final class Sfx {
  private Sfx() {
  }

  /** Only this player hears it. */
  static void play(Player p, String key, SoundCategory category, float volume, float pitch) {
    try {
      p.playSound(p.getLocation(), "frontier:" + key, category, volume, pitch);
    } catch (Throwable ignored) {
      // a missing sound must never break gameplay
    }
  }

  /** Everyone nearby hears it, from that spot. */
  static void at(Location at, String key, SoundCategory category, float volume, float pitch) {
    try {
      at.getWorld().playSound(at, "frontier:" + key, category, volume, pitch);
    } catch (Throwable ignored) {
      // a missing sound must never break gameplay
    }
  }

  static float vary() {
    return 0.92f + java.util.concurrent.ThreadLocalRandom.current().nextFloat() * 0.16f;
  }
}
