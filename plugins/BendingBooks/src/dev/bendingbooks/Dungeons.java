package dev.bendingbooks;

import java.util.Collection;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.generator.structure.GeneratedStructure;
import org.bukkit.util.BoundingBox;

/**
 * Vanilla structures are dungeons. Walk into a temple, mineshaft, monument, ancient city, outpost, fortress...
 * and its guardians wake up with a keeper mini-boss. Kill the keeper to clear it: everyone nearby gets a tome,
 * coins and adventure XP. A cleared dungeon wakes up again after 2 hours.
 */
final class Dungeons {
  private static final long COOLDOWN_MS = 2 * 60 * 60_000L;
  private static final long GIVE_UP_MS = 20 * 60_000L;

  /** structure name contains -> keeper mob. First match wins. */
  private static final Map<String, String> KEEPERS = new LinkedHashMap<>();
  private static final Map<String, String> NAMES = new HashMap<>();

  static {
    KEEPERS.put("desert_pyramid", "Frontier_KeeperPharaoh");
    KEEPERS.put("trail_ruins", "Frontier_KeeperPharaoh");
    KEEPERS.put("jungle_pyramid", "Frontier_KeeperVineQueen");
    KEEPERS.put("swamp_hut", "Frontier_KeeperVineQueen");
    KEEPERS.put("monument", "Frontier_KeeperDrownedKing");
    KEEPERS.put("ocean_ruin", "Frontier_KeeperDrownedKing");
    KEEPERS.put("shipwreck", "Frontier_KeeperDrownedKing");
    KEEPERS.put("mineshaft", "Frontier_KeeperCryptLord");
    KEEPERS.put("stronghold", "Frontier_KeeperCryptLord");
    KEEPERS.put("ancient_city", "Frontier_KeeperCryptLord");
    KEEPERS.put("igloo", "Frontier_KeeperCryptLord");
    KEEPERS.put("pillager_outpost", "Frontier_KeeperWarchief");
    KEEPERS.put("mansion", "Frontier_KeeperWarchief");
    KEEPERS.put("fortress", "Frontier_KeeperEmberLord");
    KEEPERS.put("bastion", "Frontier_KeeperEmberLord");
    KEEPERS.put("ruined_portal", "Frontier_KeeperEmberLord");
    NAMES.put("desert_pyramid", "Desert Temple");
    NAMES.put("jungle_pyramid", "Jungle Temple");
    NAMES.put("monument", "Ocean Monument");
    NAMES.put("mansion", "Woodland Mansion");
    NAMES.put("fortress", "Nether Fortress");
    NAMES.put("bastion_remnant", "Bastion");
    NAMES.put("swamp_hut", "Witch Hut");
  }

  private record Active(String id, String name, World world, BoundingBox box, int ring, long started) {
  }

  private final Rpg rpg;
  private final Map<String, Active> active = new HashMap<>();
  private final Map<String, Long> readyAt = new HashMap<>();
  private boolean broken;
  private int ticks;

  Dungeons(Rpg rpg) {
    this.rpg = rpg;
  }

  private static String keyOf(GeneratedStructure gs) {
    Object structure = gs.getStructure();
    try {
      // reflection: Structure changed from class to interface across versions
      Object key = structure.getClass().getMethod("getKey").invoke(structure);
      return ((org.bukkit.NamespacedKey) key).getKey();
    } catch (Throwable t) {
      return String.valueOf(structure).toLowerCase(java.util.Locale.ROOT);
    }
  }

  private static String keeperFor(String key) {
    for (Map.Entry<String, String> e : KEEPERS.entrySet()) {
      if (key.contains(e.getKey())) {
        return e.getValue();
      }
    }
    return null;
  }

  private static String pretty(String key) {
    for (Map.Entry<String, String> e : NAMES.entrySet()) {
      if (key.contains(e.getKey())) {
        return e.getValue();
      }
    }
    StringBuilder sb = new StringBuilder();
    for (String w : key.replace("minecraft:", "").split("_")) {
      if (!w.isEmpty()) {
        sb.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1)).append(' ');
      }
    }
    return sb.toString().trim();
  }

  /** Every second. */
  void tick() {
    if (broken) {
      return;
    }
    long now = System.currentTimeMillis();
    if (++ticks % 30 == 0) {
      for (Iterator<Active> it = active.values().iterator(); it.hasNext(); ) {
        Active a = it.next();
        if (now - a.started() > GIVE_UP_MS) {
          it.remove();
          readyAt.put(a.id(), now + 10 * 60_000L);
        }
      }
    }
    try {
      for (Player p : Bukkit.getOnlinePlayers()) {
        World w = p.getWorld();
        if (w.getEnvironment() == World.Environment.THE_END) {
          continue;
        }
        Location loc = p.getLocation();
        Collection<GeneratedStructure> found = w.getStructures(loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
        for (GeneratedStructure gs : found) {
          BoundingBox box = gs.getBoundingBox();
          if (!box.contains(loc.toVector())) {
            continue;
          }
          String key = keyOf(gs);
          String keeper = keeperFor(key);
          if (keeper == null) {
            continue;
          }
          String id = w.getName() + ":" + key + ":" + (int) box.getMinX() + ":" + (int) box.getMinY() + ":" + (int) box.getMinZ();
          if (active.containsKey(id) || readyAt.getOrDefault(id, 0L) > now) {
            continue;
          }
          awaken(p, id, key, keeper, box);
        }
      }
    } catch (Throwable t) {
      broken = true;
      rpg.plugin.getLogger().warning("Dungeons turned off, this server can't read structures: " + t);
    }
  }

  private void awaken(Player p, String id, String key, String keeper, BoundingBox box) {
    int ring = Math.max(1, rpg.frontier.ring(p.getLocation()));
    String name = pretty(key);
    active.put(id, new Active(id, name, p.getWorld(), box, ring, System.currentTimeMillis()));
    int players = 0;
    for (org.bukkit.entity.Entity e : p.getNearbyEntities(40, 20, 40)) {
      if (e instanceof Player) {
        players++;
      }
    }
    int level = rpg.frontier.mobLevel(p.getLocation()) + 2;
    int guards = 3 + ring * 2 + players * 2;
    String[] pool = p.getWorld().getEnvironment() == World.Environment.NETHER ? Frontier.NETHER_POOL : Frontier.POOLS[Math.min(3, ring)];
    for (int i = 0; i < guards; i++) {
      Location at = spot(p.getLocation(), box, 4, 10);
      rpg.frontier.spawnMythic(pool[ThreadLocalRandom.current().nextInt(pool.length)], level, at, "dungeon_mob");
    }
    rpg.frontier.spawnMythic(keeper, level + 2, spot(p.getLocation(), box, 8, 14), "dungeon_mob");
    for (Player near : p.getWorld().getPlayers()) {
      if (near.getLocation().distanceSquared(p.getLocation()) < 48 * 48) {
        near.showTitle(net.kyori.adventure.title.Title.title(Component.text("Dungeon: " + name, NamedTextColor.DARK_RED),
          Component.text("Its guardians awaken. Bring a squad.", NamedTextColor.GRAY),
          net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(200), java.time.Duration.ofSeconds(3), java.time.Duration.ofMillis(600))));
        Sfx.play(near, "reckoning.whisper", org.bukkit.SoundCategory.HOSTILE, 0.7f, 0.9f);
      }
    }
  }

  /** A standable spot near the player, inside the structure if we can find one. */
  private static Location spot(Location around, BoundingBox box, double min, double max) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    World w = around.getWorld();
    for (int tries = 0; tries < 30; tries++) {
      double angle = r.nextDouble(Math.PI * 2);
      double d = min + r.nextDouble(max - min);
      int x = (int) Math.floor(around.getX() + Math.cos(angle) * d);
      int z = (int) Math.floor(around.getZ() + Math.sin(angle) * d);
      for (int dy = -3; dy <= 3; dy++) {
        int y = around.getBlockY() + dy;
        Block feet = w.getBlockAt(x, y, z);
        if (feet.isPassable() && w.getBlockAt(x, y + 1, z).isPassable() && !w.getBlockAt(x, y - 1, z).isPassable()
          && box.contains(new org.bukkit.util.Vector(x + 0.5, y, z + 0.5))) {
          return new Location(w, x + 0.5, y, z + 0.5);
        }
      }
    }
    return around.clone();
  }

  /** A keeper died somewhere: clear the dungeon it belonged to. */
  void onKeeperDeath(Location at, int ringHere) {
    Active best = null;
    double bestDist = 96 * 96;
    for (Active a : active.values()) {
      if (!a.world().equals(at.getWorld())) {
        continue;
      }
      BoundingBox b = a.box();
      double cx = (b.getMinX() + b.getMaxX()) / 2;
      double cz = (b.getMinZ() + b.getMaxZ()) / 2;
      double d = (cx - at.getX()) * (cx - at.getX()) + (cz - at.getZ()) * (cz - at.getZ());
      if (b.contains(at.toVector()) || d < bestDist) {
        best = a;
        bestDist = b.contains(at.toVector()) ? -1 : d;
      }
    }
    if (best == null) {
      return;
    }
    active.remove(best.id());
    readyAt.put(best.id(), System.currentTimeMillis() + COOLDOWN_MS);
    int ring = best.ring();
    for (Player p : at.getWorld().getPlayers()) {
      if (p.getLocation().distanceSquared(at) > 48 * 48) {
        continue;
      }
      Quests.give(p, rpg.enchants.book(ring, 1));
      rpg.addCoins(p, 30L * (ring + 1));
      rpg.addAdvXp(p, 120 * (ring + 1));
      rpg.quests.onDungeonCleared(p);
      p.showTitle(net.kyori.adventure.title.Title.title(Component.text(best.name() + " cleared!", NamedTextColor.GOLD),
        Component.text("You found a bending tome among the keeper's things", NamedTextColor.YELLOW),
        net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(200), java.time.Duration.ofSeconds(3), java.time.Duration.ofMillis(600))));
      Sfx.play(p, "reckoning.calm", org.bukkit.SoundCategory.PLAYERS, 0.6f, 1.1f);
    }
  }
}
