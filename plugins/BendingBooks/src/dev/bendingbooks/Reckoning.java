package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.util.Vector;

/**
 * 1.5.0 The Reckoning. Kill too many monsters too fast and the dead come back for you.
 * - Every kill adds to your grudge. It cools off slowly while you're not killing.
 * - At 100 the dead rise: as many as you killed since the last Reckoning, and more (it grows faster than your kills).
 * - Only monsters you've killed come back, so going further out unlocks nastier revenants.
 * - They never despawn and always know where you are. Teleporters teleport, diggers dig, jumpers leap, the rest camp you.
 * - After the horde, risen bosses come in waves. Some of the horde goes for the safe zone beacon instead.
 */
final class Reckoning implements Listener {
  static final String TAG = "revenant";
  static final String BREACHER = "breacher";

  enum Role { DIG, TELEPORT, JUMP, CAMP }

  enum Phase { COUNTDOWN, HORDE, BOSSES }

  private static final Set<String> TELEPORTERS = Set.of("Frontier_DarkSpirit", "Frontier_SpiritWolf", "Frontier_LostSpirit",
    "Frontier_CombustionAssassin", "Frontier_FrostWraith", "Frontier_AshWraith", "Frontier_KeeperCryptLord", "Frontier_HollowSovereign");
  private static final Set<String> DIGGERS = Set.of("Frontier_Wanderer", "Frontier_EmberImp", "Frontier_Bandit", "Frontier_TideScout",
    "Frontier_MudCrawler", "Frontier_FireSoldier", "Frontier_Earthshaker", "Frontier_AshBrute", "Frontier_Riptide", "Frontier_MagmaBrute",
    "Frontier_IceTitan", "Frontier_TerraColossus", "Frontier_TideLeviathan", "Frontier_KeeperPharaoh", "Frontier_KeeperDrownedKing",
    "Frontier_KeeperWarchief");
  private static final Set<String> JUMPERS = Set.of("Frontier_ThicketSpider", "Frontier_BreezeKid", "Frontier_GustSprite",
    "Frontier_Windcaller", "Frontier_StormDjinn", "Frontier_EmberWisp", "Frontier_SkyEmber", "Frontier_PhoenixTyrant",
    "Frontier_KeeperEmberLord");
  static final Set<String> BOSS_TYPES = Set.of("Frontier_TerraColossus", "Frontier_PhoenixTyrant", "Frontier_TideLeviathan",
    "Frontier_StormDjinn");
  static final Set<String> KEEPER_TYPES = Set.of("Frontier_KeeperPharaoh", "Frontier_KeeperVineQueen", "Frontier_KeeperDrownedKing",
    "Frontier_KeeperCryptLord", "Frontier_KeeperWarchief", "Frontier_KeeperEmberLord");
  private static final Set<String> NEVER = Set.of("Frontier_RaidCommander", "Frontier_HollowSovereign");
  /** Blocks diggers leave alone no matter how soft they are. */
  private static final Set<Material> NO_DIG = Set.of(Material.BEACON, Material.LODESTONE, Material.BEDROCK, Material.BARRIER,
    Material.OBSIDIAN, Material.CRYING_OBSIDIAN, Material.END_PORTAL_FRAME, Material.REINFORCED_DEEPSLATE, Material.SPAWNER,
    Material.RESPAWN_ANCHOR, Material.DRAGON_EGG);

  final Rpg rpg;
  private final double threshold;
  private final double decayPerSecond;
  private final double exponent;
  private final long cooldownMs;
  private final int minSize;
  private final int maxSize;
  private final int aliveCap;
  private final int globalCap;
  private final int maxDeaths;
  private final float maxHardness;
  private final double breacherShare;
  private final double breachDps;

  private final Map<UUID, Hunt> hunts = new LinkedHashMap<>();
  private final Map<UUID, Rev> revs = new HashMap<>();
  private final Map<UUID, Integer> warned = new HashMap<>();
  private final File file;
  private boolean dirty;
  private int ticks;

  static final class Hunt {
    UUID target;
    String name;
    int size;
    int killed;
    int breachers;
    int breacherKills;
    int deaths;
    int chain;
    Phase phase = Phase.COUNTDOWN;
    int countdown;
    int countdownStart;
    final Map<String, Integer> pool = new LinkedHashMap<>();
    final Map<String, Integer> levels = new HashMap<>();
    final List<String> bosses = new ArrayList<>();
    int bossesTotal;
    int bossesKilled;
    final Set<UUID> alive = new HashSet<>();
    long graceUntil;
    boolean paused;
    int failures;
    BossBar bar;
    final Set<UUID> viewers = new HashSet<>();
  }

  static final class Rev {
    final UUID id;
    final Hunt hunt;
    final Role role;
    final boolean breacher;
    final boolean boss;
    Location last;
    int still;
    long nextTp;
    long nextLeap;
    Block digging;
    int digDone;
    int digNeed;

    Rev(UUID id, Hunt hunt, Role role, boolean breacher, boolean boss) {
      this.id = id;
      this.hunt = hunt;
      this.role = role;
      this.breacher = breacher;
      this.boss = boss;
    }
  }

  Reckoning(Rpg rpg) {
    this.rpg = rpg;
    var c = rpg.plugin.getConfig();
    this.threshold = Math.max(10, c.getDouble("reckoning.threshold", 100));
    this.decayPerSecond = c.getDouble("reckoning.cooldown-per-minute", 1.0) / 60.0;
    this.exponent = c.getDouble("reckoning.growth", 0.32);
    this.cooldownMs = c.getLong("reckoning.rest-minutes", 20) * 60_000L;
    this.minSize = c.getInt("reckoning.min-size", 20);
    this.maxSize = c.getInt("reckoning.max-size", 1500);
    this.aliveCap = c.getInt("reckoning.alive-cap", 25);
    this.globalCap = c.getInt("reckoning.global-cap", 80);
    this.maxDeaths = c.getInt("reckoning.max-deaths", 3);
    this.maxHardness = (float) c.getDouble("reckoning.max-dig-hardness", 30);
    this.breacherShare = c.getDouble("reckoning.breacher-share", 0.2);
    this.breachDps = c.getDouble("reckoning.breacher-dps", 3);
    this.file = new File(rpg.plugin.getDataFolder(), "reckonings.yml");
    load();
    Bukkit.getScheduler().runTaskTimer(rpg.plugin, this::tick, 40L, 10L);
  }

  boolean enabled() {
    return rpg.plugin.getConfig().getBoolean("reckoning.enabled", true) && Bukkit.getPluginManager().getPlugin("MythicMobs") != null;
  }

  boolean active(UUID player) {
    return hunts.containsKey(player);
  }

  static boolean isRevenant(Entity e) {
    return e.getScoreboardTags().contains(TAG);
  }

  /** How big a Reckoning this many kills summons: 100 -> 100, 200 -> ~250, 400 -> ~620. */
  int sizeFor(int kills) {
    double k = Math.max(threshold, kills);
    long size = Math.round(k * Math.pow(k / threshold, exponent));
    return (int) Math.max(minSize, Math.min(maxSize, size));
  }

  // ======================================================================= kills feed the grudge

  /** A player killed a monster (called by Rpg for every rewarded kill). */
  void onKill(Player killer, LivingEntity dead, String type, int level) {
    Rpg.Profile pr = rpg.profile(killer.getUniqueId());
    Set<String> tags = dead.getScoreboardTags();
    boolean boss = tags.contains("frontier_boss");
    boolean keeper = tags.contains("frontier_keeper");
    if (!(boss || keeper || tags.contains("frontier_mob"))) {
      return;
    }
    pr.grudge = Math.min(threshold * 10, pr.grudge + (boss ? 10 : keeper ? 5 : 1));
    pr.chainKills++;
    if (type != null) {
      pr.recent.merge(type, 1, Integer::sum);
    }
    pr.dirty = true;
  }

  /** Bestiary: everyone in the squad "unlocks" the monster they helped kill. */
  static void unlock(Rpg.Profile pr, String type, int level) {
    if (type == null) {
      return;
    }
    pr.bestiary.merge(type, 1, Integer::sum);
    pr.bestLevel.merge(type, Math.max(1, level), Math::max);
    pr.dirty = true;
  }

  /** A revenant died. Returns true if it was one. */
  boolean onMobDeath(LivingEntity dead, Player killer) {
    Rev rev = revs.remove(dead.getUniqueId());
    if (rev == null) {
      return false;
    }
    Hunt h = rev.hunt;
    h.alive.remove(rev.id);
    if (rev.boss) {
      h.bossesKilled++;
    } else {
      h.killed++;
      if (rev.breacher) {
        h.breacherKills++;
        if (killer != null) {
          rpg.profile(killer.getUniqueId()).addStat("breachers", 1);
        }
      }
    }
    dead.getWorld().spawnParticle(Particle.SOUL, dead.getLocation().add(0, 1, 0), 12, 0.3, 0.5, 0.3, 0.02);
    dirty = true;
    updateBar(h);
    return true;
  }

  // ======================================================================= the loop

  private void tick() {
    ticks++;
    long now = System.currentTimeMillis();
    for (Rev rev : new ArrayList<>(revs.values())) {
      try {
        ai(rev, now, ticks % 2 == 0);
      } catch (Throwable ignored) {
        // one confused mob never stops the rest
      }
    }
    if (ticks % 2 != 0) {
      return;
    }
    if (enabled()) {
      for (Player p : Bukkit.getOnlinePlayers()) {
        try {
          grudge(p, now);
        } catch (Throwable ignored) {
          // keep going
        }
      }
    }
    for (Hunt h : new ArrayList<>(hunts.values())) {
      try {
        second(h, now);
      } catch (Throwable t) {
        rpg.plugin.getLogger().warning("Reckoning tick failed for " + h.name + ": " + t);
      }
    }
    if (ticks % 10 == 0) {
      orphans();
    }
    if (dirty && ticks % 60 == 0) {
      save();
    }
  }

  private void grudge(Player p, long now) {
    UUID id = p.getUniqueId();
    Rpg.Profile pr = rpg.profile(id);
    if (hunts.containsKey(id)) {
      return;
    }
    if (pr.grudge > 0) {
      pr.grudge = Math.max(0, pr.grudge - decayPerSecond);
      pr.dirty = true;
      if (pr.grudge <= 0 && now > pr.lastReckoning + cooldownMs) {
        resetChain(pr); // they rested long enough: the next Reckoning starts small again
      }
    }
    double pct = pr.grudge / threshold;
    int level = pct >= 0.9 ? 90 : pct >= 0.75 ? 75 : 0;
    int shown = warned.getOrDefault(id, 0);
    if (level > shown) {
      warned.put(id, level);
      if (level == 75) {
        p.sendMessage(Component.text("The dead are restless. Your kills have been noticed... (/reckoning)", NamedTextColor.DARK_PURPLE));
        Sfx.play(p, "reckoning.whisper", org.bukkit.SoundCategory.HOSTILE, 0.6f, 1f);
      } else {
        p.sendMessage(Component.text("You feel watched. Something is gathering in the dark.", NamedTextColor.DARK_PURPLE));
        Sfx.play(p, "reckoning.whisper", org.bukkit.SoundCategory.HOSTILE, 0.75f, 0.85f);
        Sfx.play(p, "reckoning.heartbeat", org.bukkit.SoundCategory.HOSTILE, 0.5f, 1f);
      }
    } else if (level < shown) {
      warned.put(id, level);
    }
    if (pr.grudge >= threshold && now >= pr.lastReckoning + cooldownMs && canStart(p)) {
      start(p, 0, 60);
    }
  }

  private boolean canStart(Player p) {
    if (p.isDead() || p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) {
      return false;
    }
    for (Player m : rpg.parties.nearby(p, 160)) {
      if (hunts.containsKey(m.getUniqueId())) {
        return false; // one Reckoning per squad at a time
      }
    }
    return true;
  }

  private static void resetChain(Rpg.Profile pr) {
    pr.chainKills = 0;
    pr.chainIndex = 0;
    pr.recent.clear();
    pr.dirty = true;
  }

  // ======================================================================= starting

  /** Starts a Reckoning on this player. size 0 = from their kills. */
  Hunt start(Player p, int forcedSize, int countdown) {
    if (hunts.containsKey(p.getUniqueId())) {
      return hunts.get(p.getUniqueId());
    }
    Rpg.Profile pr = rpg.profile(p.getUniqueId());
    Hunt h = new Hunt();
    h.target = p.getUniqueId();
    h.name = p.getName();
    h.size = forcedSize > 0 ? forcedSize : sizeFor(pr.chainKills);
    h.chain = pr.chainIndex;
    h.countdown = countdown;
    h.countdownStart = countdown;
    World.Environment env = p.getWorld().getEnvironment();
    for (Map.Entry<String, Integer> e : pr.bestiary.entrySet()) {
      if (eligible(e.getKey(), env)) {
        h.pool.put(e.getKey(), e.getValue());
      }
    }
    for (Map.Entry<String, Integer> e : pr.recent.entrySet()) {
      if (eligible(e.getKey(), env)) {
        h.pool.merge(e.getKey(), e.getValue() * 3, Integer::sum); // mostly the ones you just killed
      }
    }
    if (h.pool.isEmpty()) {
      String[] fallback = env == World.Environment.NETHER ? Frontier.NETHER_POOL
        : Frontier.POOLS[Math.max(1, Math.min(3, rpg.frontier.ring(p.getLocation())))];
      for (String id : fallback) {
        h.pool.put(id, 1);
      }
    }
    for (String id : h.pool.keySet()) {
      h.levels.put(id, Math.max(rpg.frontier.mobLevel(p.getLocation()), pr.bestLevel.getOrDefault(id, 1)));
    }
    // risen bosses after the horde: the bosses and keepers you've beaten, or champions if you haven't beaten any
    List<String> bossPool = new ArrayList<>();
    for (String id : pr.bestiary.keySet()) {
      if (BOSS_TYPES.contains(id) || KEEPER_TYPES.contains(id)) {
        bossPool.add(id);
        h.levels.put(id, Math.max(rpg.frontier.mobLevel(p.getLocation()), pr.bestLevel.getOrDefault(id, 1)));
      }
    }
    int bossCount = Math.max(1, h.size / 120);
    ThreadLocalRandom r = ThreadLocalRandom.current();
    for (int i = 0; i < bossCount; i++) {
      if (bossPool.isEmpty()) {
        h.bosses.add("champion:" + strongest(h));
      } else {
        h.bosses.add(bossPool.get(r.nextInt(bossPool.size())));
      }
    }
    h.bossesTotal = h.bosses.size();
    pr.chainKills = 0;
    pr.chainIndex++;
    pr.recent.clear();
    pr.grudge = 0;
    pr.dirty = true;
    warned.remove(p.getUniqueId());
    hunts.put(h.target, h);
    h.bar = BossBar.bossBar(Component.text("The dead rise..."), 1f, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS);
    Bukkit.broadcast(Component.text("☠ " + p.getName() + " has angered the dead. A Reckoning of " + h.size + " is rising.",
      NamedTextColor.DARK_PURPLE));
    p.showTitle(Title.title(Component.text("THE RECKONING", NamedTextColor.DARK_RED),
      Component.text(h.size + " of the dead are coming for you. " + countdown + "s to prepare.", NamedTextColor.GRAY),
      Title.Times.times(java.time.Duration.ofMillis(400), java.time.Duration.ofSeconds(4), java.time.Duration.ofMillis(800))));
    Sfx.play(p, "reckoning.toll", org.bukkit.SoundCategory.HOSTILE, 0.8f, 1f);
    p.sendMessage(Component.text("They know where you are. They never give up. Kill them all, then their bosses.", NamedTextColor.RED));
    p.sendMessage(Component.text("Teleporters blink to you, diggers tunnel through walls, jumpers leap, the rest camp outside.",
      NamedTextColor.GRAY));
    dirty = true;
    save();
    return h;
  }

  private static boolean eligible(String id, World.Environment env) {
    if (!id.startsWith("Frontier_") || NEVER.contains(id) || BOSS_TYPES.contains(id) || KEEPER_TYPES.contains(id)) {
      return false;
    }
    return !id.equals("Frontier_MagmaBrute") || env == World.Environment.NETHER; // piglin brutes zombify in the overworld
  }

  private static String strongest(Hunt h) {
    String best = null;
    int bestLevel = -1;
    for (String id : h.pool.keySet()) {
      int l = h.levels.getOrDefault(id, 1);
      if (l > bestLevel) {
        best = id;
        bestLevel = l;
      }
    }
    return best == null ? "Frontier_Bandit" : best;
  }

  // ======================================================================= every second, per hunt

  private void second(Hunt h, long now) {
    Player t = Bukkit.getPlayer(h.target);
    if (t == null) {
      if (!h.paused) {
        pause(h);
      }
      return;
    }
    if (h.paused) {
      h.paused = false;
      h.graceUntil = now + 30_000;
      t.sendMessage(Component.text("The dead remember you. They return in 30 seconds.", NamedTextColor.DARK_PURPLE));
    }
    refreshViewers(h, t);
    switch (h.phase) {
      case COUNTDOWN -> {
        h.countdown--;
        if (h.countdown <= 5 && h.countdown > 0) {
          t.showTitle(Title.title(Component.text(String.valueOf(h.countdown), NamedTextColor.DARK_RED), Component.empty(),
            Title.Times.times(java.time.Duration.ZERO, java.time.Duration.ofMillis(900), java.time.Duration.ofMillis(100))));
          Sfx.play(t, "reckoning.heartbeat", org.bukkit.SoundCategory.HOSTILE, 0.6f, 1f + (5 - h.countdown) * 0.04f);
        }
        if (h.countdown <= 0) {
          h.phase = Phase.HORDE;
          planBreachers(h, t);
          t.showTitle(Title.title(Component.text("THEY'RE HERE", NamedTextColor.DARK_RED), Component.text("Survive.", NamedTextColor.GRAY)));
          Sfx.play(t, "reckoning.toll", org.bukkit.SoundCategory.HOSTILE, 0.9f, 0.8f);
          dirty = true;
        }
      }
      case HORDE -> {
        validate(h);
        int remaining = h.size - h.killed;
        if (remaining <= 0 && h.alive.isEmpty()) {
          if (h.bosses.isEmpty()) {
            finish(h, t);
            return;
          }
          h.phase = Phase.BOSSES;
          t.showTitle(Title.title(Component.text("The horde is broken", NamedTextColor.GOLD),
            Component.text("Now their masters come.", NamedTextColor.DARK_RED)));
          Sfx.play(t, "reckoning.whisper", org.bukkit.SoundCategory.HOSTILE, 0.8f, 0.7f);
          h.graceUntil = now + 8000;
          dirty = true;
        } else if (now >= h.graceUntil && !t.isDead()) {
          int cap = Math.min(aliveCap + 5 * (rpg.parties.nearby(t, 96).size() - 1), globalCap - revs.size() + h.alive.size());
          int toSpawn = Math.min(4, Math.min(remaining - h.alive.size(), cap - h.alive.size()));
          for (int i = 0; i < toSpawn; i++) {
            spawnOne(h, t, null);
          }
        }
      }
      case BOSSES -> {
        validate(h);
        if (h.bosses.isEmpty() && h.alive.isEmpty()) {
          finish(h, t);
          return;
        }
        if (now >= h.graceUntil && !t.isDead() && h.alive.size() < 2 && !h.bosses.isEmpty()) {
          String id = h.bosses.remove(0);
          if (!spawnOne(h, t, id)) {
            h.bosses.add(0, id);
          }
        }
      }
    }
    updateBar(h);
  }

  /** Part of the horde goes for the safe zone beacon, if people are there to defend it (or you are). */
  private void planBreachers(Hunt h, Player t) {
    SafeBeacon b = rpg.beacon;
    if (b == null || !b.standing() || !t.getWorld().equals(b.world())) {
      return;
    }
    boolean targetInside = rpg.frontier.distance(t.getLocation()) <= rpg.frontier.safeRadius();
    boolean defenders = false;
    for (Player p : b.world().getPlayers()) {
      if (p.getLocation().distanceSquared(b.location()) < 128 * 128) {
        defenders = true;
        break;
      }
    }
    if (targetInside || defenders) {
      h.breachers = (int) Math.round(h.size * (targetInside ? breacherShare * 1.25 : breacherShare));
      Bukkit.broadcast(Component.text("⛨ " + h.breachers + " of them are heading for the Haven Beacon. Defend the safe zone!",
        NamedTextColor.RED));
    }
  }

  /** Forgets revenants that vanished without dying (chunk unloads, other plugins). They'll be sent again. */
  private void validate(Hunt h) {
    for (UUID id : new ArrayList<>(h.alive)) {
      Entity e = Bukkit.getEntity(id);
      if (e == null || !e.isValid()) {
        h.alive.remove(id);
        revs.remove(id);
      } else if (e.isDead()) {
        Rev rev = revs.remove(id);
        h.alive.remove(id);
        if (rev != null && rev.boss) {
          h.bossesKilled++;
        } else {
          h.killed++;
        }
      }
    }
  }

  /** Spawns one revenant (bossId null) or one risen boss. */
  private boolean spawnOne(Hunt h, Player t, String bossId) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    boolean boss = bossId != null;
    String id;
    int level;
    boolean champion = false;
    if (boss) {
      champion = bossId.startsWith("champion:");
      id = champion ? bossId.substring(9) : bossId;
      level = h.levels.getOrDefault(id, rpg.frontier.mobLevel(t.getLocation())) + Math.min(5, h.chain) + (champion ? 6 : 0);
    } else {
      id = pick(h, r);
      level = h.levels.getOrDefault(id, 1) + Math.min(5, h.chain);
    }
    boolean breacher = false;
    if (!boss && h.breachers > 0 && rpg.beacon != null && rpg.beacon.standing() && t.getWorld().equals(rpg.beacon.world())) {
      int aliveBreachers = 0;
      for (UUID a : h.alive) {
        Rev rv = revs.get(a);
        if (rv != null && rv.breacher) {
          aliveBreachers++;
        }
      }
      int left = h.breachers - h.breacherKills - aliveBreachers;
      int spawnsLeft = Math.max(1, h.size - h.killed - h.alive.size());
      breacher = left > 0 && r.nextDouble() < (double) left / spawnsLeft;
    }
    Location at = breacher ? spot(rpg.beacon.location(), 24, 32) : spot(t.getLocation(), 20, 40);
    if (at == null) {
      return false;
    }
    LivingEntity e = Mythic.spawn(id, at, Math.max(1, Math.min(30, level)));
    if (e == null) {
      if (++h.failures > 30) {
        rpg.plugin.getLogger().warning("Reckoning: could not spawn " + id + " for " + h.name + ", ending it.");
        end(h);
      }
      return false;
    }
    h.failures = 0;
    prepare(e, h, id, breacher, boss, champion, t);
    at.getWorld().spawnParticle(Particle.SOUL, at.clone().add(0, 1, 0), 20, 0.4, 0.8, 0.4, 0.03);
    at.getWorld().spawnParticle(Particle.LARGE_SMOKE, at.clone().add(0, 0.5, 0), 10, 0.3, 0.3, 0.3, 0.01);
    Sfx.at(at, "revenant.rise", org.bukkit.SoundCategory.HOSTILE, 0.55f, Sfx.vary());
    if (boss) {
      String name = Frontier.plainName(e);
      t.showTitle(Title.title(Component.text(name, NamedTextColor.DARK_PURPLE), Component.text("has risen for you", NamedTextColor.GRAY)));
      Sfx.play(t, "reckoning.toll", org.bukkit.SoundCategory.HOSTILE, 0.6f, 0.7f);
    }
    return true;
  }

  private static String pick(Hunt h, ThreadLocalRandom r) {
    int total = 0;
    for (int w : h.pool.values()) {
      total += Math.max(1, w);
    }
    int roll = r.nextInt(Math.max(1, total));
    for (Map.Entry<String, Integer> e : h.pool.entrySet()) {
      roll -= Math.max(1, e.getValue());
      if (roll < 0) {
        return e.getKey();
      }
    }
    return h.pool.keySet().iterator().next();
  }

  private void prepare(LivingEntity e, Hunt h, String id, boolean breacher, boolean boss, boolean champion, Player t) {
    e.addScoreboardTag(TAG);
    e.addScoreboardTag("reckoning." + h.target);
    if (breacher) {
      e.addScoreboardTag(BREACHER);
    }
    e.setGlowing(true);
    e.setPersistent(true);
    e.setRemoveWhenFarAway(false);
    if (!breacher) {
      AttributeInstance follow = e.getAttribute(Attribute.FOLLOW_RANGE);
      if (follow != null && follow.getBaseValue() < 64) {
        follow.setBaseValue(64);
      }
    }
    if (champion) {
      try {
        AttributeInstance scale = e.getAttribute(Attribute.SCALE);
        if (scale != null) {
          scale.setBaseValue(1.4);
        }
      } catch (Throwable ignored) {
        // older API
      }
    }
    String name = e.getCustomName() == null ? "Revenant" : e.getCustomName();
    Frontier.setBaseName(e, (champion ? "§4§lRisen Champion §r" : breacher ? "§4Breaching " : "§4Risen ") + name);
    if (!breacher && e instanceof Mob m) {
      m.setTarget(t);
    }
    Role role = TELEPORTERS.contains(id) ? Role.TELEPORT : DIGGERS.contains(id) ? Role.DIG : JUMPERS.contains(id) ? Role.JUMP
      : roleByType(e);
    Rev rev = new Rev(e.getUniqueId(), h, role, breacher, boss);
    revs.put(rev.id, rev);
    h.alive.add(rev.id);
    if (rpg.frontier != null) {
      rpg.frontier.updateBar(e);
    }
  }

  private static Role roleByType(LivingEntity e) {
    String type = e.getType().name();
    return switch (type) {
      case "SPIDER", "CAVE_SPIDER", "BREEZE", "BLAZE", "GHAST", "SLIME", "MAGMA_CUBE" -> Role.JUMP;
      case "ZOMBIE", "HUSK", "DROWNED", "RAVAGER", "VINDICATOR", "PIGLIN_BRUTE", "WITHER_SKELETON", "ZOMBIFIED_PIGLIN" -> Role.DIG;
      case "ENDERMAN", "VEX", "WOLF" -> Role.TELEPORT;
      default -> Role.CAMP;
    };
  }

  // ======================================================================= brains

  private void ai(Rev rev, long now, boolean second) {
    Hunt h = rev.hunt;
    if (h.paused) {
      return;
    }
    Entity en = Bukkit.getEntity(rev.id);
    if (!(en instanceof LivingEntity e) || !e.isValid() || e.isDead()) {
      return;
    }
    Location here = e.getLocation();
    if (rev.last != null && rev.last.getWorld().equals(here.getWorld()) && rev.last.distanceSquared(here) < 0.04) {
      rev.still++;
    } else {
      rev.still = 0;
    }
    rev.last = here;
    SafeBeacon beacon = rpg.beacon;
    if (rev.breacher && beacon != null && beacon.standing() && here.getWorld().equals(beacon.world())) {
      breach(rev, e, beacon, second);
      return;
    }
    Player t = Bukkit.getPlayer(h.target);
    if (t == null || t.isDead() || now < h.graceUntil) {
      return;
    }
    double dist = here.getWorld().equals(t.getWorld()) ? here.distance(t.getLocation()) : Double.MAX_VALUE;
    if (dist > 64) {
      relocate(e, t.getLocation(), 20, 32);
      return;
    }
    if (e instanceof Mob m && (m.getTarget() == null || !m.getTarget().getUniqueId().equals(t.getUniqueId()))) {
      m.setTarget(t);
    }
    boolean stuck = rev.still >= 3 && dist > 2.5;
    switch (rev.role) {
      case TELEPORT -> {
        if ((dist > 10 || (dist > 3 && !e.hasLineOfSight(t))) && now >= rev.nextTp) {
          Location s = standNear(t.getLocation(), 2, 5);
          if (s != null) {
            here.getWorld().spawnParticle(Particle.PORTAL, here.clone().add(0, 1, 0), 30, 0.3, 0.6, 0.3, 0.4);
            e.teleport(s);
            s.getWorld().spawnParticle(Particle.REVERSE_PORTAL, s.clone().add(0, 1, 0), 30, 0.3, 0.6, 0.3, 0.05);
            s.getWorld().playSound(s, "entity.enderman.teleport", 1f, 0.7f);
            rev.nextTp = now + 5000 + ThreadLocalRandom.current().nextInt(4000);
          }
        } else if (second && dist > 12) {
          path(e, t);
        }
      }
      case DIG -> {
        if (stuck || rev.digging != null) {
          dig(rev, e, t.getLocation());
        } else if (second && dist > 8) {
          path(e, t);
        }
      }
      case JUMP -> {
        double up = t.getLocation().getY() - here.getY();
        if (e.isOnGround() && now >= rev.nextLeap && dist >= 3 && dist <= 20
          && (stuck || up > 1.2 || ThreadLocalRandom.current().nextDouble() < 0.2)) {
          leap(e, t.getLocation());
          rev.nextLeap = now + 1500 + ThreadLocalRandom.current().nextInt(1500);
        } else if (second && dist > 12) {
          path(e, t);
        }
      }
      case CAMP -> {
        if (dist < 6) {
          moveAway(e, t.getLocation());
        } else if (second && dist > 16) {
          path(e, t);
        }
      }
    }
    // anything stuck for 20 seconds (and not digging) gets moved somewhere it can reach you from
    if (rev.still > 40 && rev.digging == null && dist > 6) {
      relocate(e, t.getLocation(), 8, 16);
      rev.still = 0;
    }
  }

  private void breach(Rev rev, LivingEntity e, SafeBeacon beacon, boolean second) {
    Location bl = beacon.location();
    if (e instanceof Mob m) {
      LivingEntity tg = m.getTarget();
      if (tg != null && tg.isValid() && tg.getWorld().equals(e.getWorld()) && tg.getLocation().distanceSquared(e.getLocation()) < 144) {
        return; // busy fighting a defender
      }
      if (tg != null) {
        m.setTarget(null);
      }
    }
    double d = e.getLocation().distance(bl);
    if (d > 64) {
      relocate(e, bl, 24, 32);
      return;
    }
    if (d <= 4.5) {
      beacon.damage(breachDps / 2.0 * (rev.boss ? 3 : 1));
      try {
        e.swingMainHand();
      } catch (Throwable ignored) {
        // cosmetic
      }
      return;
    }
    if (rev.still >= 3 || rev.digging != null) {
      dig(rev, e, bl);
    } else if (second && e instanceof Mob m) {
      try {
        m.getPathfinder().moveTo(bl, 1.0);
      } catch (Throwable ignored) {
        // vanilla AI only
      }
    }
  }

  private static void path(LivingEntity e, Player t) {
    if (e instanceof Mob m) {
      try {
        m.getPathfinder().moveTo(t, 1.0);
      } catch (Throwable ignored) {
        // vanilla AI only
      }
    }
  }

  private static void moveAway(LivingEntity e, Location from) {
    if (!(e instanceof Mob m)) {
      return;
    }
    Vector away = e.getLocation().toVector().subtract(from.toVector()).setY(0);
    if (away.lengthSquared() < 0.01) {
      return;
    }
    Location to = e.getLocation().clone().add(away.normalize().multiply(6));
    try {
      m.getPathfinder().moveTo(to, 1.1);
    } catch (Throwable ignored) {
      // vanilla AI only
    }
  }

  private static void leap(LivingEntity e, Location goal) {
    Vector v = goal.toVector().subtract(e.getLocation().toVector());
    double horiz = Math.sqrt(v.getX() * v.getX() + v.getZ() * v.getZ());
    if (horiz < 0.01) {
      return;
    }
    double speed = Math.min(1.25, 0.4 + horiz * 0.07);
    double up = Math.min(1.1, 0.42 + Math.max(0, v.getY()) * 0.11);
    e.setVelocity(new Vector(v.getX() / horiz * speed, up, v.getZ() / horiz * speed));
    e.getWorld().playSound(e.getLocation(), "entity.goat.long_jump", 0.8f, 0.8f);
  }

  private void relocate(LivingEntity e, Location center, double min, double max) {
    Location s = spot(center, min, max);
    if (s == null) {
      return;
    }
    e.getWorld().spawnParticle(Particle.LARGE_SMOKE, e.getLocation().add(0, 1, 0), 8, 0.3, 0.5, 0.3, 0.01);
    e.teleport(s);
    s.getWorld().spawnParticle(Particle.SOUL, s.clone().add(0, 1, 0), 12, 0.3, 0.6, 0.3, 0.02);
  }

  // ======================================================================= digging

  private void dig(Rev rev, LivingEntity e, Location goal) {
    if (rev.digging != null) {
      Block b = rev.digging;
      if (b.getType().isAir() || b.isPassable() || !b.getWorld().equals(e.getWorld())
        || b.getLocation().add(0.5, 0.5, 0.5).distanceSquared(e.getLocation()) > 12) {
        rev.digging = null;
        return;
      }
      rev.digDone += 10;
      Location c = b.getLocation().add(0.5, 0.5, 0.5);
      b.getWorld().spawnParticle(Particle.CRIT, c, 6, 0.3, 0.3, 0.3, 0.05);
      b.getWorld().playSound(c, "entity.zombie.attack_wooden_door", 0.6f, 0.7f + ThreadLocalRandom.current().nextFloat() * 0.5f);
      if (rev.digDone >= rev.digNeed) {
        b.breakNaturally();
        b.getWorld().playSound(c, "entity.zombie.break_wooden_door", 0.8f, 0.9f);
        rev.digging = null;
        rev.still = 0;
      }
      return;
    }
    Block next = nextDig(e, goal, rev.breacher);
    if (next != null) {
      rev.digging = next;
      rev.digDone = 0;
      float hard = next.getType().getHardness();
      rev.digNeed = Math.max(10, Math.round(hard * 20 * (rev.boss ? 0.5f : 1f)));
    }
  }

  private Block nextDig(LivingEntity e, Location goal, boolean breacher) {
    Location from = e.getLocation();
    Block feet = from.getBlock();
    double dx = goal.getX() - from.getX();
    double dz = goal.getZ() - from.getZ();
    double dy = goal.getY() - from.getY();
    int sx = 0;
    int sz = 0;
    if (Math.abs(dx) >= Math.abs(dz)) {
      sx = (int) Math.signum(dx);
    } else {
      sz = (int) Math.signum(dz);
    }
    double horiz = Math.sqrt(dx * dx + dz * dz);
    List<Block> order = new ArrayList<>();
    if (dy < -1.5 && horiz < 2.5) {
      order.add(feet.getRelative(0, -1, 0)); // straight down
    } else if (dy > 1.5) {
      order.add(feet.getRelative(0, 2, 0)); // stairs up: head room, then the next step's head room
      order.add(feet.getRelative(sx, 2, sz));
      order.add(feet.getRelative(sx, 1, sz));
    } else if (dy < -1.5) {
      order.add(feet.getRelative(sx, 1, sz)); // stairs down
      order.add(feet.getRelative(sx, 0, sz));
      order.add(feet.getRelative(sx, -1, sz));
    } else {
      order.add(feet.getRelative(sx, 1, sz)); // straight through
      order.add(feet.getRelative(sx, 0, sz));
    }
    if (sx != 0 && Math.abs(dz) > 1) {
      int s2 = (int) Math.signum(dz);
      order.add(feet.getRelative(0, 1, s2));
      order.add(feet.getRelative(0, 0, s2));
    } else if (sz != 0 && Math.abs(dx) > 1) {
      int s2 = (int) Math.signum(dx);
      order.add(feet.getRelative(s2, 1, 0));
      order.add(feet.getRelative(s2, 0, 0));
    }
    for (Block b : order) {
      if (diggable(b, breacher)) {
        return b;
      }
    }
    return null;
  }

  boolean diggable(Block b, boolean breacher) {
    Material m = b.getType();
    if (m.isAir() || b.isPassable() || b.isLiquid() || NO_DIG.contains(m)) {
      return false;
    }
    float hard = m.getHardness();
    if (hard < 0 || hard > maxHardness) {
      return false;
    }
    if (b.getState() instanceof TileState) {
      return false; // chests, furnaces, signs, beacons...
    }
    if ((rpg.wards != null && rpg.wards.isWard(b)) || rpg.shrines.isProtected(b) || rpg.forge.isForge(b)
      || (rpg.beacon != null && rpg.beacon.isProtected(b))) {
      return false;
    }
    // while the beacon stands, only breachers can tear into the safe zone
    return breacher || SafeBeacon.down() || b.getWorld().getEnvironment() != World.Environment.NORMAL
      || rpg.frontier.distance(b.getLocation()) > rpg.frontier.safeRadius();
  }

  // ======================================================================= places to stand

  private static boolean standable(Block feet) {
    Block head = feet.getRelative(0, 1, 0);
    Block below = feet.getRelative(0, -1, 0);
    return feet.isPassable() && !feet.isLiquid() && head.isPassable() && !head.isLiquid() && below.getType().isSolid();
  }

  /** A spot 2-5 blocks from the player at about their height (teleporters). */
  private static Location standNear(Location center, double min, double max) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    World w = center.getWorld();
    int[] dys = {0, 1, -1, 2, -2};
    for (int i = 0; i < 16; i++) {
      double a = r.nextDouble(Math.PI * 2);
      double d = min + r.nextDouble(max - min);
      int x = (int) Math.floor(center.getX() + Math.cos(a) * d);
      int z = (int) Math.floor(center.getZ() + Math.sin(a) * d);
      for (int dy : dys) {
        Block feet = w.getBlockAt(x, center.getBlockY() + dy, z);
        if (standable(feet)) {
          return new Location(w, x + 0.5, feet.getY(), z + 0.5);
        }
      }
    }
    return null;
  }

  /** Somewhere min-max blocks away: same depth if you're underground, otherwise the surface. */
  static Location spot(Location center, double min, double max) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    World w = center.getWorld();
    boolean surfaceWorld = w.getEnvironment() == World.Environment.NORMAL;
    boolean under = !surfaceWorld || center.getBlockY() < w.getHighestBlockYAt(center.getBlockX(), center.getBlockZ()) - 4;
    int[] dys = {0, 1, -1, 2, -2, 3, -3, 4, -4, 6, -6};
    for (int i = 0; i < 20; i++) {
      double a = r.nextDouble(Math.PI * 2);
      double d = min + r.nextDouble(Math.max(0.1, max - min));
      int x = (int) Math.floor(center.getX() + Math.cos(a) * d);
      int z = (int) Math.floor(center.getZ() + Math.sin(a) * d);
      if (under) {
        for (int dy : dys) {
          Block feet = w.getBlockAt(x, center.getBlockY() + dy, z);
          if (standable(feet)) {
            return new Location(w, x + 0.5, feet.getY(), z + 0.5);
          }
        }
      } else {
        int y = w.getHighestBlockYAt(x, z);
        Material top = w.getBlockAt(x, y, z).getType();
        if (top != Material.LAVA && top != Material.FIRE) {
          return new Location(w, x + 0.5, y + 1, z + 0.5);
        }
      }
    }
    if (surfaceWorld) {
      // nowhere at their depth: come from the surface above and dig down
      double a = r.nextDouble(Math.PI * 2);
      int x = (int) Math.floor(center.getX() + Math.cos(a) * min);
      int z = (int) Math.floor(center.getZ() + Math.sin(a) * min);
      return new Location(w, x + 0.5, w.getHighestBlockYAt(x, z) + 1, z + 0.5);
    }
    return null;
  }

  // ======================================================================= pausing, dying, ending

  private void pause(Hunt h) {
    h.paused = true;
    removeAlive(h, false);
    for (UUID v : h.viewers) {
      Player p = Bukkit.getPlayer(v);
      if (p != null && h.bar != null) {
        p.hideBossBar(h.bar);
      }
    }
    h.viewers.clear();
    dirty = true;
    save();
  }

  private void removeAlive(Hunt h, boolean dust) {
    for (UUID id : new ArrayList<>(h.alive)) {
      Entity e = Bukkit.getEntity(id);
      if (e != null) {
        if (dust) {
          e.getWorld().spawnParticle(Particle.SOUL, e.getLocation().add(0, 1, 0), 15, 0.3, 0.6, 0.3, 0.03);
        }
        e.remove();
      }
      revs.remove(id);
    }
    h.alive.clear();
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onQuit(PlayerQuitEvent event) {
    Hunt h = hunts.get(event.getPlayer().getUniqueId());
    if (h != null) {
      pause(h);
    }
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onPlayerDeath(PlayerDeathEvent event) {
    Player p = event.getEntity();
    Hunt h = hunts.get(p.getUniqueId());
    if (h == null || h.phase == Phase.COUNTDOWN) {
      return;
    }
    h.deaths++;
    dirty = true;
    if (h.deaths >= maxDeaths) {
      fail(h, p);
      return;
    }
    h.graceUntil = Long.MAX_VALUE; // they wait until you respawn
    p.sendMessage(Component.text("The dead wait for you. (" + h.deaths + "/" + maxDeaths + " deaths before they claim you)",
      NamedTextColor.DARK_PURPLE));
  }

  @EventHandler
  public void onRespawn(PlayerRespawnEvent event) {
    Hunt h = hunts.get(event.getPlayer().getUniqueId());
    if (h != null && h.graceUntil == Long.MAX_VALUE) {
      h.graceUntil = System.currentTimeMillis() + 20_000;
      Player p = event.getPlayer();
      Bukkit.getScheduler().runTaskLater(rpg.plugin, () -> p.sendMessage(Component.text(
        "20 seconds. Then they find you again.", NamedTextColor.RED)), 20L);
    }
  }

  private void fail(Hunt h, Player p) {
    removeAlive(h, true);
    Sfx.play(p, "reckoning.toll", org.bukkit.SoundCategory.HOSTILE, 0.7f, 0.6f);
    Bukkit.broadcast(Component.text("☠ The dead have claimed " + h.name + ". The Reckoning is over.", NamedTextColor.DARK_PURPLE));
    Rpg.Profile pr = rpg.profile(h.target);
    pr.lastReckoning = System.currentTimeMillis();
    pr.grudge = 0;
    resetChain(pr);
    end(h);
  }

  private void finish(Hunt h, Player t) {
    Rpg.Profile tp = rpg.profile(h.target);
    tp.lastReckoning = System.currentTimeMillis();
    tp.dirty = true;
    Bukkit.broadcast(Component.text("☠ " + h.name + " survived a Reckoning of " + h.size + ".", NamedTextColor.GOLD));
    ThreadLocalRandom r = ThreadLocalRandom.current();
    long coins = 20 + h.size * 2L + h.bossesTotal * 60L;
    int adv = 50 + h.size * 4;
    int shards = 1 + h.size / 100 + h.bossesTotal;
    for (Player p : rpg.parties.nearby(t, 128)) {
      Rpg.Profile pr = rpg.profile(p.getUniqueId());
      pr.addStat("reckonings", 1);
      pr.maxStat("max_reckoning", h.size);
      if (h.deaths == 0) {
        pr.addStat("unbroken", 1);
      }
      rpg.addCoins(p, coins);
      rpg.addAdvXp(p, adv);
      rpg.frontier.grantBendingXp(p, 50 + h.size);
      org.bukkit.inventory.ItemStack s = Items.shard();
      s.setAmount(Math.min(64, shards));
      Quests.give(p, s);
      Quests.give(p, rpg.enchants.book(Math.min(3, 1 + h.size / 150), h.size >= 250 ? 1 : 0));
      if (h.size >= 250 && r.nextDouble() < 0.25) {
        Quests.give(p, Npcs.tome(Npcs.rollTomeRarity(3)));
        Rpg.msg(p, "A Magic Tome rose from the ashes of the dead.", NamedTextColor.DARK_PURPLE);
      }
      p.showTitle(Title.title(Component.text("RECKONING SURVIVED", NamedTextColor.GOLD),
        Component.text(h.size + " returned to the dead" + (h.deaths == 0 ? ". Unbroken." : "."), NamedTextColor.GRAY)));
      Sfx.play(p, "reckoning.calm", org.bukkit.SoundCategory.PLAYERS, 0.8f, 1f);
    }
    end(h);
  }

  private void end(Hunt h) {
    removeAlive(h, true);
    for (UUID v : h.viewers) {
      Player p = Bukkit.getPlayer(v);
      if (p != null && h.bar != null) {
        p.hideBossBar(h.bar);
      }
    }
    h.viewers.clear();
    hunts.remove(h.target);
    dirty = true;
    save();
  }

  /** Revenants nobody is tracking any more (server restart, chunk reloads) crumble. */
  private void orphans() {
    for (Player p : Bukkit.getOnlinePlayers()) {
      for (Entity e : p.getNearbyEntities(64, 32, 64)) {
        if (e.getScoreboardTags().contains(TAG) && !revs.containsKey(e.getUniqueId())) {
          e.getWorld().spawnParticle(Particle.SOUL, e.getLocation().add(0, 1, 0), 8, 0.3, 0.5, 0.3, 0.02);
          e.remove();
        }
      }
    }
  }

  // ======================================================================= the bar

  private void refreshViewers(Hunt h, Player t) {
    Set<UUID> now = new HashSet<>();
    for (Player p : rpg.parties.nearby(t, 128)) {
      now.add(p.getUniqueId());
    }
    for (UUID v : h.viewers) {
      if (!now.contains(v)) {
        Player p = Bukkit.getPlayer(v);
        if (p != null) {
          p.hideBossBar(h.bar);
        }
      }
    }
    for (UUID v : now) {
      Player p = Bukkit.getPlayer(v);
      if (p != null) {
        p.showBossBar(h.bar);
      }
    }
    h.viewers.clear();
    h.viewers.addAll(now);
  }

  private void updateBar(Hunt h) {
    if (h.bar == null) {
      return;
    }
    long now = System.currentTimeMillis();
    switch (h.phase) {
      case COUNTDOWN -> {
        h.bar.name(Component.text("☠ The dead rise in " + Math.max(0, h.countdown) + "s  (" + h.size + " revenants)", NamedTextColor.DARK_PURPLE));
        h.bar.progress(Math.max(0f, Math.min(1f, h.countdown / (float) Math.max(1, h.countdownStart))));
        h.bar.color(BossBar.Color.PURPLE);
      }
      case HORDE -> {
        int remaining = Math.max(0, h.size - h.killed);
        String regroup = now < h.graceUntil && h.graceUntil != Long.MAX_VALUE ? "  (regrouping " + (h.graceUntil - now) / 1000 + "s)" : "";
        h.bar.name(Component.text("☠ The Reckoning: " + remaining + " of " + h.size + " remain" + regroup, NamedTextColor.RED));
        h.bar.progress(Math.max(0f, Math.min(1f, remaining / (float) Math.max(1, h.size))));
        h.bar.color(BossBar.Color.RED);
      }
      case BOSSES -> {
        int left = h.bossesTotal - h.bossesKilled;
        h.bar.name(Component.text("☠ Risen bosses: " + left + " remain", NamedTextColor.DARK_PURPLE));
        h.bar.progress(Math.max(0f, Math.min(1f, left / (float) Math.max(1, h.bossesTotal))));
        h.bar.color(BossBar.Color.PURPLE);
      }
    }
  }

  // ======================================================================= commands

  /** /reckoning: how angry the dead are with you. */
  BasicCommand command() {
    return (source, args) -> {
      if (!(source.getSender() instanceof Player p)) {
        return;
      }
      Hunt h = hunts.get(p.getUniqueId());
      if (h != null) {
        int left = h.phase == Phase.BOSSES ? h.bossesTotal - h.bossesKilled : h.size - h.killed;
        Rpg.msg(p, "The Reckoning hunts you: " + left + (h.phase == Phase.BOSSES ? " risen bosses" : " of " + h.size) + " remain.",
          NamedTextColor.RED);
        return;
      }
      Rpg.Profile pr = rpg.profile(p.getUniqueId());
      double pct = Math.min(1, pr.grudge / threshold);
      String mood = pct < 0.25 ? "calm" : pct < 0.5 ? "stirring" : pct < 0.75 ? "restless" : pct < 0.9 ? "angry" : "furious";
      int filled = (int) Math.round(pct * 20);
      p.sendMessage(Component.text("The dead are " + mood + ": ", NamedTextColor.DARK_PURPLE)
        .append(Component.text("|".repeat(filled), NamedTextColor.LIGHT_PURPLE))
        .append(Component.text("|".repeat(20 - filled), NamedTextColor.DARK_GRAY))
        .append(Component.text(" " + Math.round(pct * 100) + "%", NamedTextColor.GRAY)));
      long rest = pr.lastReckoning + cooldownMs - System.currentTimeMillis();
      if (rest > 0) {
        Rpg.msg(p, "They're regrouping after your last Reckoning: at least " + (rest / 60_000 + 1) + " more minutes.", NamedTextColor.GRAY);
      }
      Rpg.msg(p, "If they rose now, about " + sizeFor(pr.chainKills) + " would come. Rest (stop killing) and they calm down.",
        NamedTextColor.GRAY);
      Rpg.msg(p, "Monster types that can rise against you: " + pr.bestiary.size(), NamedTextColor.GRAY);
    };
  }

  /** Admin: /frontier reckon <player> [size] | stop <player> | grudge <player> [value]. Returns false if not handled. */
  boolean admin(CommandSourceStack source, String[] args) {
    var sender = source.getSender();
    if (args.length >= 2 && args[0].equalsIgnoreCase("reckon")) {
      if (args[1].equalsIgnoreCase("stop") && args.length >= 3) {
        Player p = Bukkit.getPlayerExact(args[2]);
        Hunt h = p == null ? null : hunts.get(p.getUniqueId());
        if (h == null) {
          Rpg.msg(sender, "No Reckoning on that player.", NamedTextColor.GRAY);
        } else {
          end(h);
          Rpg.msg(sender, "Stopped.", NamedTextColor.GREEN);
        }
        return true;
      }
      Player p = Bukkit.getPlayerExact(args[1]);
      if (p == null) {
        Rpg.msg(sender, "Player not online.", NamedTextColor.RED);
        return true;
      }
      int size = 0;
      if (args.length >= 3) {
        try {
          size = Math.max(1, Integer.parseInt(args[2]));
        } catch (NumberFormatException ignored) {
          size = 0;
        }
      }
      start(p, size, 10);
      Rpg.msg(sender, "Reckoning started on " + p.getName() + ".", NamedTextColor.GREEN);
      return true;
    }
    if (args.length >= 2 && args[0].equalsIgnoreCase("grudge")) {
      Player p = Bukkit.getPlayerExact(args[1]);
      if (p == null) {
        Rpg.msg(sender, "Player not online.", NamedTextColor.RED);
        return true;
      }
      Rpg.Profile pr = rpg.profile(p.getUniqueId());
      if (args.length >= 3) {
        try {
          pr.grudge = Math.max(0, Double.parseDouble(args[2]));
          pr.chainKills = Math.max(pr.chainKills, (int) pr.grudge);
          pr.dirty = true;
        } catch (NumberFormatException ignored) {
          // just show it
        }
      }
      Rpg.msg(sender, p.getName() + ": grudge " + Math.round(pr.grudge) + "/" + Math.round(threshold) + ", kills this chain "
        + pr.chainKills + " (next size " + sizeFor(pr.chainKills) + "), chain #" + pr.chainIndex, NamedTextColor.GRAY);
      return true;
    }
    return false;
  }

  // ======================================================================= saving

  void save() {
    YamlConfiguration y = new YamlConfiguration();
    for (Hunt h : hunts.values()) {
      String k = "hunts." + h.target;
      y.set(k + ".name", h.name);
      y.set(k + ".size", h.size);
      y.set(k + ".killed", h.killed);
      y.set(k + ".breachers", h.breachers);
      y.set(k + ".breacher-kills", h.breacherKills);
      y.set(k + ".deaths", h.deaths);
      y.set(k + ".chain", h.chain);
      y.set(k + ".phase", h.phase.name());
      y.set(k + ".countdown", Math.max(10, h.countdown));
      y.set(k + ".pool", h.pool);
      y.set(k + ".levels", h.levels);
      y.set(k + ".bosses", new ArrayList<>(h.bosses));
      y.set(k + ".bosses-total", h.bossesTotal);
      y.set(k + ".bosses-killed", h.bossesKilled);
    }
    try {
      y.save(file);
      dirty = false;
    } catch (IOException e) {
      rpg.plugin.getLogger().warning("Could not save reckonings: " + e);
    }
  }

  private void load() {
    if (!file.isFile()) {
      return;
    }
    YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
    ConfigurationSection sec = y.getConfigurationSection("hunts");
    if (sec == null) {
      return;
    }
    for (String key : sec.getKeys(false)) {
      try {
        ConfigurationSection s = sec.getConfigurationSection(key);
        Hunt h = new Hunt();
        h.target = UUID.fromString(key);
        h.name = s.getString("name", "someone");
        h.size = s.getInt("size");
        h.killed = s.getInt("killed");
        h.breachers = s.getInt("breachers");
        h.breacherKills = s.getInt("breacher-kills");
        h.deaths = s.getInt("deaths");
        h.chain = s.getInt("chain");
        h.phase = Phase.valueOf(s.getString("phase", "HORDE"));
        h.countdown = s.getInt("countdown", 30);
        h.countdownStart = h.countdown;
        ConfigurationSection pool = s.getConfigurationSection("pool");
        if (pool != null) {
          for (String id : pool.getKeys(false)) {
            h.pool.put(id, pool.getInt(id));
          }
        }
        ConfigurationSection levels = s.getConfigurationSection("levels");
        if (levels != null) {
          for (String id : levels.getKeys(false)) {
            h.levels.put(id, levels.getInt(id));
          }
        }
        h.bosses.addAll(s.getStringList("bosses"));
        h.bossesTotal = s.getInt("bosses-total");
        h.bossesKilled = s.getInt("bosses-killed");
        h.paused = true;
        h.bar = BossBar.bossBar(Component.text("The dead rise..."), 1f, BossBar.Color.RED, BossBar.Overlay.PROGRESS);
        if (h.pool.isEmpty()) {
          h.pool.put("Frontier_Bandit", 1);
        }
        hunts.put(h.target, h);
      } catch (Exception e) {
        rpg.plugin.getLogger().warning("Skipping a broken Reckoning entry " + key + ": " + e);
      }
    }
  }
}
