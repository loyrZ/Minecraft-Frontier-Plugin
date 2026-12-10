package dev.bendingbooks;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;

/**
 * Server-wide events:
 * - Spirit Night: full moon nights. Spirits spawn everywhere and coins are worth 1.5x.
 * - Fire Nation Raid: about every 3 hours, raiders hit a gate of the safe zone in 3 waves with a commander.
 * - World Boss: about every 2 hours, announced 10 minutes ahead with coordinates.
 */
final class WorldEvents {
  private static final String[] RAIDERS = {"Frontier_FireSoldier", "Frontier_RogueFirebender", "Frontier_EmberImp"};
  private static final String[] BOSSES = {"Frontier_TerraColossus", "Frontier_PhoenixTyrant", "Frontier_TideLeviathan", "Frontier_StormDjinn"};

  private final Rpg rpg;
  private boolean spirit;
  private long nextRaid;
  private long raidAt;
  private Location raidGate;
  private int raidWave;
  private long nextBoss;
  private long bossAt;
  private Location bossSpot;
  private String bossMob;

  WorldEvents(Rpg rpg) {
    this.rpg = rpg;
    long now = System.currentTimeMillis();
    nextRaid = now + minutes(150 + ThreadLocalRandom.current().nextInt(60));
    nextBoss = now + minutes(100 + ThreadLocalRandom.current().nextInt(40));
  }

  private static long minutes(long m) {
    return m * 60_000L;
  }

  boolean spiritNight() {
    return spirit;
  }

  private static World overworld() {
    for (World w : Bukkit.getWorlds()) {
      if (w.getEnvironment() == World.Environment.NORMAL) {
        return w;
      }
    }
    return null;
  }

  private static void announce(String text, NamedTextColor color) {
    Bukkit.broadcast(Component.text(text, color));
    for (Player p : Bukkit.getOnlinePlayers()) {
      p.playSound(p.getLocation(), "block.bell.use", 0.7f, 0.8f);
    }
  }

  /** Every second. */
  void tick() {
    World w = overworld();
    if (w == null) {
      return;
    }
    long now = System.currentTimeMillis();
    // ---- Spirit Night
    long time = w.getTime();
    boolean full = (w.getFullTime() / 24000L) % 8 == 0;
    boolean night = time >= 13000 && time <= 23000;
    if (full && night != spirit) {
      spirit = night;
      announce(spirit ? "☽ Spirit Night: the spirit world bleeds through. Spirits walk everywhere, even near spawn. Coins are worth 1.5x."
        : "☀ Spirit Night is over.", spirit ? NamedTextColor.DARK_PURPLE : NamedTextColor.GRAY);
    } else if (!full && spirit) {
      spirit = false;
      announce("☀ Spirit Night is over.", NamedTextColor.GRAY);
    }
    List<Player> online = new ArrayList<>(w.getPlayers());
    if (online.isEmpty()) {
      nextRaid = Math.max(nextRaid, now + minutes(30));
      nextBoss = Math.max(nextBoss, now + minutes(20));
      return;
    }
    tickRaid(w, online, now);
    tickBoss(w, now);
  }

  // ======================================================================= raids

  private void tickRaid(World w, List<Player> online, long now) {
    if (raidGate == null && now >= nextRaid) {
      Player target = online.get(ThreadLocalRandom.current().nextInt(online.size()));
      Location spawn = rpg.frontier.center(w);
      double dx = target.getLocation().getX() - spawn.getX();
      double dz = target.getLocation().getZ() - spawn.getZ();
      double scale = rpg.frontier.safeRadius() / Math.max(1, Math.max(Math.abs(dx), Math.abs(dz)));
      int gx = (int) (spawn.getX() + dx * scale);
      int gz = (int) (spawn.getZ() + dz * scale);
      String dir = Math.abs(dx) > Math.abs(dz) ? (dx > 0 ? "east" : "west") : (dz > 0 ? "south" : "north");
      raidGate = new Location(w, gx, w.getHighestBlockYAt(gx, gz) + 1, gz);
      raidAt = now + minutes(5);
      raidWave = 0;
      announce("🔥 Fire Nation raiders are marching on the " + dir + " gate at (" + gx + ", " + gz + ")! They arrive in 5 minutes. Defenders get rewards.",
        NamedTextColor.RED);
      return;
    }
    if (raidGate == null || now < raidAt) {
      return;
    }
    long since = now - raidAt;
    if (raidWave == 0 || (raidWave == 1 && since > 60_000) || (raidWave == 2 && since > 120_000)) {
      raidWave++;
      int count = 6 + raidWave * 3;
      w.getChunkAt(raidGate.getBlockX() >> 4, raidGate.getBlockZ() >> 4);
      for (int i = 0; i < count; i++) {
        rpg.frontier.spawnMythic(RAIDERS[ThreadLocalRandom.current().nextInt(RAIDERS.length)], 4 + raidWave, around(raidGate, 12), "raider");
      }
      if (raidWave == 3) {
        rpg.frontier.spawnMythic("Frontier_RaidCommander", 8, around(raidGate, 6), "raider");
        announce("The raid commander has arrived! Break the raid!", NamedTextColor.RED);
      } else {
        announce("Raid wave " + raidWave + "/3 has hit the gate!", NamedTextColor.GOLD);
      }
    }
    if (since > minutes(15)) {
      announce("The raiders withdraw into the night...", NamedTextColor.GRAY);
      endRaid(now);
    }
  }

  private void endRaid(long now) {
    raidGate = null;
    raidWave = 0;
    nextRaid = now + minutes(160 + ThreadLocalRandom.current().nextInt(40));
  }

  void onCommanderDeath(Location at) {
    announce("The raid is broken! Defenders are rewarded.", NamedTextColor.GOLD);
    for (Player p : at.getWorld().getPlayers()) {
      if (p.getLocation().distanceSquared(at) > 80 * 80) {
        continue;
      }
      Quests.give(p, rpg.enchants.book(2, 1));
      ItemStack shards = Items.shard();
      shards.setAmount(2);
      Quests.give(p, shards);
      rpg.addCoins(p, 150);
      rpg.addAdvXp(p, 400);
      if (ThreadLocalRandom.current().nextDouble() < 0.10) {
        Quests.give(p, Npcs.tome(Npcs.rollTomeRarity(2)));
        Rpg.msg(p, "You found a Magic Tome on the commander!", NamedTextColor.DARK_PURPLE);
      }
    }
    endRaid(System.currentTimeMillis());
  }

  // ======================================================================= world bosses

  private void tickBoss(World w, long now) {
    if (bossSpot == null && now >= nextBoss - minutes(10)) {
      ThreadLocalRandom r = ThreadLocalRandom.current();
      double angle = r.nextDouble(Math.PI * 2);
      double dist = 1100 + r.nextInt(1100);
      Location spawn = rpg.frontier.center(w);
      int x = (int) (spawn.getX() + Math.cos(angle) * dist);
      int z = (int) (spawn.getZ() + Math.sin(angle) * dist);
      bossSpot = new Location(w, x, 0, z);
      bossMob = BOSSES[r.nextInt(BOSSES.length)];
      bossAt = nextBoss;
      announce("☠ A World Boss will rise at (" + x + ", " + z + ") in 10 minutes. Gather a squad!", NamedTextColor.DARK_RED);
      return;
    }
    if (bossSpot == null || now < bossAt) {
      return;
    }
    w.getChunkAt(bossSpot.getBlockX() >> 4, bossSpot.getBlockZ() >> 4);
    bossSpot.setY(w.getHighestBlockYAt(bossSpot.getBlockX(), bossSpot.getBlockZ()) + 1);
    rpg.frontier.spawnMythic(bossMob, 15, bossSpot);
    Location spot = bossSpot.clone();
    Bukkit.getScheduler().runTaskLater(rpg.plugin, () -> {
      for (Entity e : spot.getWorld().getNearbyEntities(spot, 6, 6, 6)) {
        if (e.getScoreboardTags().contains("frontier_boss")) {
          e.addScoreboardTag("world_boss");
          break;
        }
      }
    }, 5L);
    announce("☠ The World Boss has risen at (" + bossSpot.getBlockX() + ", " + bossSpot.getBlockZ() + ")!", NamedTextColor.DARK_RED);
    bossSpot = null;
    nextBoss = now + minutes(110 + ThreadLocalRandom.current().nextInt(20));
  }

  void onWorldBossDeath(Location at) {
    announce("The World Boss has fallen!", NamedTextColor.GOLD);
    for (Player p : at.getWorld().getPlayers()) {
      if (p.getLocation().distanceSquared(at) > 80 * 80) {
        continue;
      }
      Quests.give(p, rpg.enchants.book(3, 2));
      Quests.give(p, Items.core());
      ItemStack shards = Items.shard();
      shards.setAmount(4);
      Quests.give(p, shards);
      rpg.addCoins(p, 300);
      rpg.addAdvXp(p, 800);
      if (ThreadLocalRandom.current().nextDouble() < 0.20) {
        Quests.give(p, Npcs.tome(Npcs.rollTomeRarity(3)));
        Rpg.msg(p, "You found a Magic Tome in the World Boss's remains!", NamedTextColor.DARK_PURPLE);
      }
    }
  }

  private static Location around(Location center, double radius) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    double a = r.nextDouble(Math.PI * 2);
    double d = r.nextDouble(radius);
    int x = (int) (center.getX() + Math.cos(a) * d);
    int z = (int) (center.getZ() + Math.sin(a) * d);
    World w = center.getWorld();
    return new Location(w, x + 0.5, w.getHighestBlockYAt(x, z) + 1, z + 0.5);
  }
}
