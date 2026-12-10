package dev.bendingbooks;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.plugin.Plugin;

/**
 * 1.5.0: MythicMobs without a compile-time dependency. Spawns a mob and hands back the entity,
 * and tells which MythicMobs mob a dead entity was. Falls back to the console command and name matching.
 */
final class Mythic {
  private static boolean tried;
  private static Object manager;
  private static Method spawnMob;
  private static Method activeMob;
  private static Method getEntity;
  private static Method getBukkitEntity;
  private static Method getMobType;
  private static Method getLevel;

  /** Display name (no colors) to MythicMobs id, for mobs spawned before 1.5.0 tagged them. */
  static final Map<String, String> BY_NAME = new ConcurrentHashMap<>();

  static {
    String[][] names = {
      {"Lost Wanderer", "Frontier_Wanderer"}, {"Pebble Slinger", "Frontier_PebbleSlinger"}, {"Thicket Spider", "Frontier_ThicketSpider"},
      {"Ember Imp", "Frontier_EmberImp"}, {"Gust Urchin", "Frontier_BreezeKid"}, {"Road Bandit", "Frontier_Bandit"},
      {"Rogue Firebender", "Frontier_RogueFirebender"}, {"Tide Scout", "Frontier_TideScout"}, {"Mud Crawler", "Frontier_MudCrawler"},
      {"Gust Sprite", "Frontier_GustSprite"}, {"Frost Wraith", "Frontier_FrostWraith"}, {"Fire Nation Soldier", "Frontier_FireSoldier"},
      {"Earthshaker", "Frontier_Earthshaker"}, {"Tide Witch", "Frontier_TideWitch"}, {"Windcaller", "Frontier_Windcaller"},
      {"Spirit Wolf", "Frontier_SpiritWolf"}, {"Combustion Assassin", "Frontier_CombustionAssassin"}, {"Ash Brute", "Frontier_AshBrute"},
      {"Lightning Sage", "Frontier_LightningSage"}, {"Dark Spirit", "Frontier_DarkSpirit"}, {"Ice Titan", "Frontier_IceTitan"},
      {"Riptide Lurker", "Frontier_Riptide"}, {"Ash Wraith", "Frontier_AshWraith"}, {"Ember Wisp", "Frontier_EmberWisp"},
      {"Magma Brute", "Frontier_MagmaBrute"}, {"Sky Ember", "Frontier_SkyEmber"}, {"Terra Colossus", "Frontier_TerraColossus"},
      {"Phoenix Tyrant", "Frontier_PhoenixTyrant"}, {"Tide Leviathan", "Frontier_TideLeviathan"}, {"Storm Djinn", "Frontier_StormDjinn"},
      {"Lost Spirit", "Frontier_LostSpirit"}, {"Sand Pharaoh", "Frontier_KeeperPharaoh"}, {"Vine Queen", "Frontier_KeeperVineQueen"},
      {"Drowned King", "Frontier_KeeperDrownedKing"}, {"Crypt Lord", "Frontier_KeeperCryptLord"}, {"Bandit Warchief", "Frontier_KeeperWarchief"},
      {"Ember Lord", "Frontier_KeeperEmberLord"}, {"Fire Nation Commander", "Frontier_RaidCommander"}, {"The Hollow Sovereign", "Frontier_HollowSovereign"}
    };
    for (String[] n : names) {
      BY_NAME.put(n[0].toLowerCase(), n[1]);
    }
  }

  private Mythic() {
  }

  private static boolean init() {
    if (tried) {
      return manager != null;
    }
    tried = true;
    try {
      Plugin mm = Bukkit.getPluginManager().getPlugin("MythicMobs");
      if (mm == null) {
        return false;
      }
      Class<?> main = mm.getClass().getClassLoader().loadClass("io.lumine.mythic.bukkit.MythicBukkit");
      Object inst = main.getMethod("inst").invoke(null);
      Object mgr = inst.getClass().getMethod("getMobManager").invoke(inst);
      spawnMob = mgr.getClass().getMethod("spawnMob", String.class, Location.class, double.class);
      activeMob = mgr.getClass().getMethod("getActiveMob", java.util.UUID.class);
      ClassLoader cl = mm.getClass().getClassLoader();
      Class<?> am = cl.loadClass("io.lumine.mythic.core.mobs.ActiveMob");
      getEntity = am.getMethod("getEntity");
      getMobType = am.getMethod("getMobType");
      getLevel = am.getMethod("getLevel");
      getBukkitEntity = cl.loadClass("io.lumine.mythic.api.adapters.AbstractEntity").getMethod("getBukkitEntity");
      manager = mgr;
    } catch (Throwable t) {
      manager = null;
      DupeGuard.plugin().getLogger().warning("MythicMobs API not reachable, using commands instead: " + t);
    }
    return manager != null;
  }

  /** Spawns a MythicMobs mob and returns it, or null if that failed. */
  static LivingEntity spawn(String id, Location at, int level) {
    if (init()) {
      try {
        Object active = spawnMob.invoke(manager, id, at, (double) level);
        if (active != null) {
          Object abs = getEntity.invoke(active);
          Object bukkit = getBukkitEntity.invoke(abs);
          if (bukkit instanceof LivingEntity le) {
            return le;
          }
        }
      } catch (Throwable t) {
        // fall through to the command
      }
    }
    String cmd = "mm mobs spawn " + id + ":" + level + " 1 " + at.getWorld().getName() + ","
      + at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ();
    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
    LivingEntity best = null;
    for (Entity e : at.getWorld().getNearbyEntities(at, 2.5, 3, 2.5)) {
      if (e instanceof LivingEntity le && !(e instanceof org.bukkit.entity.Player) && e.getTicksLived() < 5
        && !e.getScoreboardTags().contains(Reckoning.TAG)) {
        best = le;
      }
    }
    return best;
  }

  /** Which MythicMobs mob this is ("Frontier_Bandit"), or null for vanilla mobs. */
  static String typeOf(Entity e) {
    for (String tag : e.getScoreboardTags()) {
      if (tag.startsWith("mm.")) {
        return tag.substring(3);
      }
    }
    if (init()) {
      try {
        Object opt = activeMob.invoke(manager, e.getUniqueId());
        if (opt instanceof Optional<?> o && o.isPresent()) {
          Object active = o.get();
          return (String) getMobType.invoke(active);
        }
      } catch (Throwable ignored) {
        // name fallback below
      }
    }
    if (e instanceof LivingEntity le) {
      String name = Frontier.plainName(le);
      if (name.startsWith("Risen ")) {
        name = name.substring(6);
      }
      return BY_NAME.get(name.toLowerCase());
    }
    return null;
  }

  /** The mob's MythicMobs level, or 0 if unknown. */
  static int levelOf(Entity e) {
    if (init()) {
      try {
        Object opt = activeMob.invoke(manager, e.getUniqueId());
        if (opt instanceof Optional<?> o && o.isPresent()) {
          Object active = o.get();
          return (int) Math.round((double) getLevel.invoke(active));
        }
      } catch (Throwable ignored) {
        // unknown
      }
    }
    return 0;
  }
}
