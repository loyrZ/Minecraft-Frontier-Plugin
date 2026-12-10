package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import me.moros.bending.api.GameProvider;
import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.config.attribute.Attribute;
import me.moros.bending.api.config.attribute.Modifier;
import me.moros.bending.api.config.attribute.ModifierOperation;
import me.moros.bending.api.config.attribute.ModifyPolicy;
import me.moros.bending.api.event.BendingDamageEvent;
import me.moros.bending.api.event.ElementChangeEvent;
import me.moros.bending.api.user.User;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.TileState;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.LootContext;
import org.bukkit.loot.LootTable;
import org.bukkit.loot.Lootable;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * 1.2.0 "Frontier":
 * - Safe zone around spawn (square, default -300..300). Further out is harder, in rings.
 * - Leaving the safe zone triggers monster waves.
 * - Outside the safe zone, natural monsters are swapped for MythicMobs mobs whose level grows with distance.
 * - Element levels 1-10 (XP from bending damage and kills). Higher level = longer range, faster, bigger,
 *   longer lasting bending. Damage and stamina scaling are read by KorraPack.
 * - Books: random drops from monsters, guaranteed in chests (each player gets their own loot),
 *   and bosses give a book to every online player.
 */
public final class Frontier implements Listener {
  private static Frontier instance;

  // ---- tuning
  static final int MAX_LEVEL = 10;
  static final String[][] POOLS = {
    {"Frontier_Wanderer", "Frontier_PebbleSlinger", "Frontier_ThicketSpider", "Frontier_EmberImp", "Frontier_BreezeKid"},
    {"Frontier_Bandit", "Frontier_RogueFirebender", "Frontier_TideScout", "Frontier_MudCrawler", "Frontier_GustSprite", "Frontier_FrostWraith"},
    {"Frontier_FireSoldier", "Frontier_Earthshaker", "Frontier_TideWitch", "Frontier_Windcaller", "Frontier_SpiritWolf"},
    {"Frontier_CombustionAssassin", "Frontier_AshBrute", "Frontier_LightningSage", "Frontier_DarkSpirit", "Frontier_IceTitan"}
  };
  static final String[] NETHER_POOL = {"Frontier_AshWraith", "Frontier_EmberWisp", "Frontier_MagmaBrute", "Frontier_SkyEmber"};
  private static final String[] SPIRIT_POOL = {"Frontier_DarkSpirit", "Frontier_SpiritWolf", "Frontier_LostSpirit"};
  private static final String[] WATER_POOL = {"Frontier_Riptide", "Frontier_Riptide", "Frontier_TideScout"};
  private static final String[] BOSSES = {"Frontier_TerraColossus", "Frontier_PhoenixTyrant", "Frontier_TideLeviathan", "Frontier_StormDjinn"};
  private static final double[] REPLACE_CHANCE = {0, 0.40, 0.60, 0.80};
  private static final double[] BOSS_CHANCE = {0, 0.0, 0.006, 0.012};
  private static final double[] BOOK_DROP = {0.03, 0.04, 0.06, 0.08};
  private static final int[] KILL_XP = {6, 15, 30, 50};
  private static final int BOSS_XP = 400;
  private static final long WAVE_COOLDOWN_MS = 5 * 60_000;
  private static final long BOSS_COOLDOWN_MS = 15 * 60_000;

  private final BendingBooksPlugin plugin;
  private final NamespacedKey lootKey;
  private final NamespacedKey seedKey;
  private final File levelFolder;
  private final File chestFolder;
  private final int safe;
  private final int ring2;
  private final int ring3;
  private final int centerX;
  private final int centerZ;

  private final Map<UUID, Map<Element, Integer>> xp = new ConcurrentHashMap<>();
  private final Map<UUID, Integer> lastRing = new HashMap<>();
  private final Map<UUID, Long> lastWave = new HashMap<>();
  private long lastBoss;
  private int barTicks;
  private final MobBenders mobBenders = new MobBenders(this);

  private Frontier(BendingBooksPlugin plugin) {
    this.plugin = plugin;
    this.lootKey = new NamespacedKey(plugin, "loot_table");
    this.seedKey = new NamespacedKey(plugin, "loot_seed");
    this.levelFolder = new File(plugin.getDataFolder(), "levels");
    this.chestFolder = new File(plugin.getDataFolder(), "chests");
    levelFolder.mkdirs();
    chestFolder.mkdirs();
    this.safe = plugin.getConfig().getInt("frontier.safe-radius", 300);
    this.ring2 = plugin.getConfig().getInt("frontier.ring-2", 1000);
    this.ring3 = plugin.getConfig().getInt("frontier.ring-3", 2500);
    this.centerX = plugin.getConfig().getInt("frontier.center-x", 0);
    this.centerZ = plugin.getConfig().getInt("frontier.center-z", 0);
    this.nameKey = new NamespacedKey(plugin, "base_name");
  }

  int safeRadius() {
    return safe;
  }

  /** A mob's name without colors or its health bar. */
  static String plainName(LivingEntity e) {
    Frontier f = instance;
    String base = f == null ? null : e.getPersistentDataContainer().get(f.nameKey, PersistentDataType.STRING);
    if (base == null) {
      base = e.getCustomName();
    }
    if (base == null) {
      return e.getType().name();
    }
    int bar = base.indexOf(" \u00a78[");
    if (bar >= 0) {
      base = base.substring(0, bar);
    }
    return base.replaceAll("\u00a7.", "").trim();
  }

  /** Bending XP to the player's main element (quest rewards). */
  void grantBendingXp(Player p, int amount) {
    addXp(p, amount, false);
  }

  static void install(BendingBooksPlugin plugin) {
    if (!plugin.getConfig().getBoolean("frontier.enabled", true)) {
      return;
    }
    instance = new Frontier(plugin);
    plugin.getServer().getPluginManager().registerEvents(instance, plugin);
    Bukkit.getScheduler().runTask(plugin, instance::hookBending);
    Bukkit.getScheduler().runTaskTimer(plugin, instance::tickZones, 40L, 10L);
    Migration.install(plugin);
    try {
      Rpg.install(plugin, instance);
    } catch (Throwable t) {
      plugin.getLogger().warning("RPG systems could not start: " + t);
      t.printStackTrace();
    }
    plugin.getLogger().info("Frontier: safe zone " + instance.safe + ", rings at " + instance.ring2 + " and " + instance.ring3 + ".");
  }

  private void hookBending() {
    try {
      GameProvider.get().eventBus().subscribe(BendingDamageEvent.class, this::onBendingDamage);
      GameProvider.get().eventBus().subscribe(ElementChangeEvent.class, e ->
        Bukkit.getScheduler().runTask(plugin, () -> applyScaling(e.user())));
    } catch (Exception e) {
      plugin.getLogger().warning("Frontier: could not hook Bending: " + e);
    }
    for (Player p : Bukkit.getOnlinePlayers()) {
      User user = BendingBooksPlugin.user(p);
      if (user != null) {
        applyScaling(user);
      }
    }
  }

  // ======================================================================= zones

  /** Square distance from 0,0 (so the safe zone is -300..300 on both X and Z). */
  int distance(Location loc) {
    int d = (int) Math.max(Math.abs(loc.getX() - centerX), Math.abs(loc.getZ() - centerZ));
    // The nether counts as 8x further, like its coordinates. It's never a safe zone.
    return loc.getWorld().getEnvironment() == World.Environment.NETHER ? Math.max(safe + 1, d * 8) : d;
  }

  /** 0 = safe zone, 1..3 = rings. With the Haven Beacon dark, the safe zone counts as the Outskirts. */
  int ring(Location loc) {
    int d = distance(loc);
    return d <= safe ? (SafeBeacon.down() ? 1 : 0) : d <= ring2 ? 1 : d <= ring3 ? 2 : 3;
  }

  /** Sets the name a mob's health bar is drawn after (1.5.0: "Risen ..."). */
  static void setBaseName(LivingEntity e, String name) {
    Frontier f = instance;
    if (f != null) {
      e.getPersistentDataContainer().set(f.nameKey, PersistentDataType.STRING, name);
    }
    e.setCustomName(name);
  }

  /** The middle of the map (0,0 unless the config says otherwise). */
  Location center(World w) {
    return new Location(w, centerX + 0.5, w.getHighestBlockYAt(centerX, centerZ) + 1, centerZ + 0.5);
  }

  /** Mythic mob level for this spot: 1 at the safe zone edge, +1 every 200 blocks, max 20. */
  int mobLevel(Location loc) {
    return Math.max(1, Math.min(20, 1 + (distance(loc) - safe) / 200));
  }

  /** Highest book tier this spot can give. */
  static int bookTier(int ring) {
    return ring + 1;
  }

  private static final String[] RING_NAMES = {"Safe Zone", "The Outskirts", "The Wilds", "The Deadlands"};
  private static final NamedTextColor[] RING_COLORS = {NamedTextColor.GREEN, NamedTextColor.YELLOW, NamedTextColor.GOLD, NamedTextColor.DARK_RED};

  private void tickZones() {
    try {
      mobBenders.tick();
      if (++barTicks % 4 == 0) {
        barsNearPlayers();
      }
    } catch (Throwable t) {
      // never let bending mobs break the zone loop
    }
    long now = System.currentTimeMillis();
    boolean second = ++atmoTicks % 2 == 0;
    for (Player p : Bukkit.getOnlinePlayers()) {
      World.Environment env = p.getWorld().getEnvironment();
      if (env == World.Environment.NETHER && second) {
        try {
          ambient(p, Math.max(1, ring(p.getLocation())), now);
        } catch (Throwable ignored) {
        }
      }
      if (env != World.Environment.NORMAL) {
        continue;
      }
      int ring = ring(p.getLocation());
      if (second) {
        try {
          ambient(p, ring, now);
          atmosphere(p, ring);
        } catch (Throwable ignored) {
          // visuals and extra spawns must never break the zone loop
        }
      }
      Integer before = lastRing.put(p.getUniqueId(), ring);
      if (before == null || before == ring) {
        continue;
      }
      boolean fallen = SafeBeacon.down() && distance(p.getLocation()) <= safe;
      Sfx.play(p, fallen ? "zone.deadlands" : ring == 0 ? "zone.haven" : ring == 1 ? "zone.outskirts" : ring == 2 ? "zone.wilds" : "zone.deadlands",
        org.bukkit.SoundCategory.AMBIENT, 0.5f, fallen ? 0.8f : 1f);
      if (fallen) {
        title(p, Component.text("The Fallen Haven", NamedTextColor.DARK_RED),
          Component.text("The beacon is dark. Nothing protects you here.", NamedTextColor.GRAY));
      } else {
        title(p, Component.text(RING_NAMES[ring], RING_COLORS[ring]),
          Component.text(ring == 0 ? "Monsters here fall in one hit." : "Monsters out here are level " + mobLevel(p.getLocation()) + "+", NamedTextColor.GRAY));
      }
      if (before == 0 && ring > 0 && !fallen) {
        Long last = lastWave.get(p.getUniqueId());
        if (last == null || now - last > WAVE_COOLDOWN_MS) {
          lastWave.put(p.getUniqueId(), now);
          startWave(p);
        }
      }
    }
  }

  private static void title(Player p, Component title, Component sub) {
    p.showTitle(net.kyori.adventure.title.Title.title(title, sub, net.kyori.adventure.title.Title.Times.times(
      java.time.Duration.ofMillis(250), java.time.Duration.ofSeconds(2), java.time.Duration.ofMillis(500))));
  }

  /** A small wave right away. From adventurer level 5, a second one 12 seconds later if they're still outside. */
  private void startWave(Player p) {
    p.sendMessage(Component.text("The wilds noticed you. Fight your way out!", NamedTextColor.RED));
    spawnWave(p, 3);
    int adv = Rpg.instance == null ? 1 : Rpg.advLevel(Rpg.instance.profile(p.getUniqueId()).advXp);
    if (adv < 5) {
      return;
    }
    Bukkit.getScheduler().runTaskLater(plugin, () -> {
      if (p.isOnline() && ring(p.getLocation()) > 0) {
        p.sendMessage(Component.text("A second wave is coming!", NamedTextColor.RED));
        spawnWave(p, 4);
      }
    }, 240L);
  }

  private void spawnWave(Player p, int count) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    int ring = Math.max(1, ring(p.getLocation()));
    int level = mobLevel(p.getLocation());
    for (int i = 0; i < count; i++) {
      double angle = r.nextDouble(Math.PI * 2);
      double dist = 8 + r.nextDouble(6);
      Location at = p.getLocation().clone().add(Math.cos(angle) * dist, 0, Math.sin(angle) * dist);
      at.setY(at.getWorld().getHighestBlockYAt(at.getBlockX(), at.getBlockZ()) + 1);
      String[] pool = POOLS[ring];
      spawnMythic(pool[r.nextInt(pool.length)], level, at);
    }
  }

  /** Spawns a mob and tags it (raiders, dungeon guards, boss adds are allowed in the safe zone). */
  LivingEntity spawnMythic(String mob, int level, Location at, String tag) {
    LivingEntity e = Mythic.spawn(mob, at, level);
    if (e != null && tag != null) {
      e.addScoreboardTag(tag);
    }
    return e;
  }

  void spawnMythic(String mob, int level, Location at) {
    String cmd = "mm mobs spawn " + mob + ":" + level + " 1 " + at.getWorld().getName() + ","
      + at.getBlockX() + "," + at.getBlockY() + "," + at.getBlockZ();
    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
  }

  /** Spawn reasons that get swapped for custom mobs. Raids, trial chambers, eggs and commands stay vanilla. */
  private static final java.util.Set<CreatureSpawnEvent.SpawnReason> REPLACED = java.util.EnumSet.of(
    CreatureSpawnEvent.SpawnReason.NATURAL, CreatureSpawnEvent.SpawnReason.SPAWNER, CreatureSpawnEvent.SpawnReason.PATROL,
    CreatureSpawnEvent.SpawnReason.REINFORCEMENTS, CreatureSpawnEvent.SpawnReason.JOCKEY, CreatureSpawnEvent.SpawnReason.CHUNK_GEN,
    CreatureSpawnEvent.SpawnReason.MOUNT, CreatureSpawnEvent.SpawnReason.NETHER_PORTAL, CreatureSpawnEvent.SpawnReason.VILLAGE_INVASION,
    CreatureSpawnEvent.SpawnReason.SLIME_SPLIT);
  /** Bosses and mobs the game needs (ender pearls, piglin bartering, hoglin food) stay vanilla. */
  private static final java.util.Set<String> KEEP_VANILLA = java.util.Set.of("ENDER_DRAGON", "WITHER", "ELDER_GUARDIAN", "WARDEN",
    "ENDERMAN", "PIGLIN", "HOGLIN", "SHULKER");
  private static final int[] LOCAL_CAP = {5, 8, 12, 14};

  /** No vanilla monsters: every natural hostile spawn becomes a custom MythicMobs mob (except in The End). */
  @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
  public void onSpawn(CreatureSpawnEvent event) {
    LivingEntity entity = event.getEntity();
    if (!(entity instanceof Enemy) || !REPLACED.contains(event.getSpawnReason()) || KEEP_VANILLA.contains(entity.getType().name())) {
      return;
    }
    Location loc = event.getLocation();
    World.Environment env = loc.getWorld().getEnvironment();
    if (env == World.Environment.THE_END || Bukkit.getPluginManager().getPlugin("MythicMobs") == null) {
      return;
    }
    if (entity.getScoreboardTags().contains("frontier_mob") || entity.getScoreboardTags().contains("frontier_boss")) {
      return;
    }
    event.setCancelled(true);
    if (entity.getType().name().equals("PHANTOM")) {
      return; // phantoms just don't spawn: a ground mob dropped from the sky wouldn't work
    }
    int ring = ring(loc);
    int nearby = 0;
    for (org.bukkit.entity.Entity e : loc.getWorld().getNearbyEntities(loc, 24, 16, 24)) {
      if (e.getScoreboardTags().contains("frontier_mob")) {
        nearby++;
      }
    }
    if (nearby >= LOCAL_CAP[ring]) {
      return;
    }
    ThreadLocalRandom r = ThreadLocalRandom.current();
    long now = System.currentTimeMillis();
    String mob;
    if (env == World.Environment.NORMAL && r.nextDouble() < BOSS_CHANCE[ring] && now - lastBoss > BOSS_COOLDOWN_MS) {
      lastBoss = now;
      mob = BOSSES[r.nextInt(BOSSES.length)];
      for (Player p : loc.getWorld().getPlayers()) {
        if (p.getLocation().distanceSquared(loc) < 150 * 150) {
          p.sendMessage(Component.text("Something huge is stirring nearby...", NamedTextColor.DARK_PURPLE));
        }
      }
    } else {
      boolean spirit = Rpg.instance != null && Rpg.instance.events.spiritNight() && env == World.Environment.NORMAL && r.nextDouble() < 0.5;
      String[] pool = spirit ? SPIRIT_POOL : env == World.Environment.NETHER ? NETHER_POOL
        : loc.getBlock().getType() == org.bukkit.Material.WATER ? WATER_POOL : POOLS[ring];
      mob = pool[r.nextInt(pool.length)];
    }
    int level = mobLevel(loc) + r.nextInt(3);
    Location at = loc.clone();
    Bukkit.getScheduler().runTask(plugin, () -> spawnMythic(mob, level, at));
  }

  // ======================================================================= safe zone: one-hit monsters

  private static final java.util.Set<String> SAFE_EXEMPT = java.util.Set.of(Reckoning.TAG, "raider", "raid_commander", "dungeon_mob",
    "boss_add", "frontier_keeper", "frontier_boss", "world_boss", SpiritWorld.TAG);

  // ======================================================================= health bars

  private final NamespacedKey nameKey;

  /** Name + health bar over every custom mob. */
  void updateBar(LivingEntity e) {
    if (!(e.getScoreboardTags().contains("frontier_mob") || e.getScoreboardTags().contains("frontier_boss")) || e.isDead()) {
      return;
    }
    PersistentDataContainer pdc = e.getPersistentDataContainer();
    String base = pdc.get(nameKey, PersistentDataType.STRING);
    if (base == null) {
      base = e.getCustomName() == null ? "Monster" : e.getCustomName();
      pdc.set(nameKey, PersistentDataType.STRING, base);
    }
    double max = e.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH) == null ? 20 : e.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH).getValue();
    double hp = Math.max(0, e.getHealth());
    int filled = (int) Math.ceil(10 * hp / Math.max(1, max));
    String color = filled > 6 ? "§a" : filled > 3 ? "§e" : "§c";
    StringBuilder bar = new StringBuilder(color);
    for (int i = 0; i < 10; i++) {
      if (i == filled) {
        bar.append("§8");
      }
      bar.append('|');
    }
    e.setCustomName(base + " §8[" + bar + "§8] §f" + (int) Math.ceil(hp) + "§c\u2764");
    e.setCustomNameVisible(true);
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onHurt(org.bukkit.event.entity.EntityDamageEvent event) {
    if (event.getEntity() instanceof LivingEntity e) {
      Bukkit.getScheduler().runTask(plugin, () -> updateBar(e));
    }
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onHeal(org.bukkit.event.entity.EntityRegainHealthEvent event) {
    if (event.getEntity() instanceof LivingEntity e) {
      Bukkit.getScheduler().runTask(plugin, () -> updateBar(e));
    }
  }

  /** New mobs get their bar as soon as a player is near them. */
  private void barsNearPlayers() {
    for (Player p : Bukkit.getOnlinePlayers()) {
      for (org.bukkit.entity.Entity e : p.getNearbyEntities(32, 16, 32)) {
        if (e instanceof LivingEntity le && !(e instanceof Player) && le.getCustomName() != null && !le.getCustomName().contains("\u2764")) {
          updateBar(le);
        }
      }
    }
  }


  // ======================================================================= past the safe zone: more monsters, different air

  private static final int[] AMBIENT_TARGET = {0, 5, 9, 12};
  private final Map<UUID, Long> nextAmbient = new HashMap<>();
  private final Map<UUID, Integer> mood = new HashMap<>();
  private int atmoTicks;

  /** Keeps monsters common out in the wilds, day or night: tops up the area around each player every 3 seconds. */
  private void ambient(Player p, int ring, long now) {
    if (ring == 0 || p.isDead() || Bukkit.getPluginManager().getPlugin("MythicMobs") == null) {
      return;
    }
    Long next = nextAmbient.get(p.getUniqueId());
    if (next != null && now < next) {
      return;
    }
    nextAmbient.put(p.getUniqueId(), now + 3000);
    int count = 0;
    for (org.bukkit.entity.Entity e : p.getNearbyEntities(32, 16, 32)) {
      if (e.getScoreboardTags().contains("frontier_mob")) {
        count++;
      }
    }
    boolean spirit = Rpg.instance != null && Rpg.instance.events.spiritNight();
    int target = AMBIENT_TARGET[Math.min(3, ring)] + (spirit ? 3 : 0);
    ThreadLocalRandom r = ThreadLocalRandom.current();
    for (int i = 0; i < Math.min(2, target - count); i++) {
      Location at = ambientSpot(p);
      if (at == null) {
        continue;
      }
      String[] pool = p.getWorld().getEnvironment() == World.Environment.NETHER ? NETHER_POOL
        : spirit && r.nextDouble() < 0.4 ? SPIRIT_POOL : POOLS[Math.min(3, ring)];
      spawnMythic(pool[r.nextInt(pool.length)], mobLevel(at) + r.nextInt(2), at);
    }
  }

  /** Somewhere 16-28 blocks away a mob can stand: same height as the player (caves), or the surface. */
  private static Location ambientSpot(Player p) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    World w = p.getWorld();
    Location base = p.getLocation();
    for (int tries = 0; tries < 10; tries++) {
      double a = r.nextDouble(Math.PI * 2);
      double d = 16 + r.nextDouble(12);
      int x = (int) Math.floor(base.getX() + Math.cos(a) * d);
      int z = (int) Math.floor(base.getZ() + Math.sin(a) * d);
      for (int dy = -6; dy <= 6; dy++) {
        int y = base.getBlockY() + dy;
        org.bukkit.block.Block feet = w.getBlockAt(x, y, z);
        org.bukkit.block.Block below = w.getBlockAt(x, y - 1, z);
        if (feet.isPassable() && feet.getType() != org.bukkit.Material.WATER && w.getBlockAt(x, y + 1, z).isPassable()
          && !below.isPassable() && below.getType() != org.bukkit.Material.WATER) {
          return new Location(w, x + 0.5, y, z + 0.5);
        }
      }
      if (w.getEnvironment() == World.Environment.NORMAL) {
        int top = w.getHighestBlockYAt(x, z);
        if (Math.abs(top + 1 - base.getY()) <= 24 && w.getBlockAt(x, top, z).getType() != org.bukkit.Material.WATER) {
          return new Location(w, x + 0.5, top + 1, z + 0.5);
        }
      }
    }
    return null;
  }

  /**
   * Each ring feels different. Outskirts: drifting white ash. Wilds: ash and a permanent sunset.
   * Deadlands: endless night, rain, a red haze at the edge of your vision. Only you see your own sky.
   */
  private void atmosphere(Player p, int ring) {
    Integer before = mood.put(p.getUniqueId(), ring);
    if (before == null || before != ring) {
      switch (ring) {
        case 2 -> {
          p.setPlayerTime(12800, false);
          p.resetPlayerWeather();
          haze(p, false);
        }
        case 3 -> {
          p.setPlayerTime(18000, false);
          p.setPlayerWeather(org.bukkit.WeatherType.DOWNFALL);
          haze(p, true);
        }
        default -> {
          p.resetPlayerTime();
          p.resetPlayerWeather();
          haze(p, false);
        }
      }
    }
    Location at = p.getLocation().clone().add(0, 2, 0);
    ThreadLocalRandom r = ThreadLocalRandom.current();
    switch (ring) {
      case 1 -> p.spawnParticle(org.bukkit.Particle.WHITE_ASH, at, 12, 8, 4, 8, 0);
      case 2 -> p.spawnParticle(org.bukkit.Particle.ASH, at, 40, 9, 4, 9, 0);
      case 3 -> {
        p.spawnParticle(org.bukkit.Particle.ASH, at, 60, 10, 5, 10, 0);
        p.spawnParticle(org.bukkit.Particle.SOUL, at, 4, 8, 3, 8, 0.01);
      }
      default -> {
      }
    }
    if (ring > 0 && r.nextInt(40) == 0) {
      String sound = switch (ring) {
        case 1 -> "ambient.cave";
        case 2 -> "ambient.basalt_deltas.mood";
        default -> r.nextBoolean() ? "ambient.soul_sand_valley.mood" : "entity.warden.heartbeat";
      };
      p.playSound(p.getLocation(), sound, 0.6f, 0.8f + r.nextFloat() * 0.3f);
    }
  }

  /** Red vignette using a personal world border that's huge but "close enough" to warn. */
  private static void haze(Player p, boolean on) {
    try {
      if (!on) {
        p.setWorldBorder(null);
        return;
      }
      org.bukkit.WorldBorder b = Bukkit.createWorldBorder();
      b.setCenter(p.getLocation());
      b.setSize(59_999_968);
      b.setWarningDistance(42_000_000);
      p.setWorldBorder(b);
    } catch (Throwable ignored) {
      // older/newer API: skip the red haze, the rest still works
    }
  }

  // ======================================================================= drops + kill xp

  @EventHandler
  public void onDeath(EntityDeathEvent event) {
    LivingEntity dead = event.getEntity();
    if (dead instanceof Player) {
      return;
    }
    if (dead.getType().name().equals("ENDERMAN")) {
      // 1.2.1: every enderman drops exactly one ender pearl.
      event.getDrops().removeIf(i -> i != null && i.getType() == org.bukkit.Material.ENDER_PEARL);
      event.getDrops().add(new ItemStack(org.bukkit.Material.ENDER_PEARL));
    }
    boolean boss = dead.getScoreboardTags().contains("frontier_boss");
    boolean mythic = boss || dead.getScoreboardTags().contains("frontier_mob");
    Player killer = dead.getKiller();
    int ring = ring(dead.getLocation());
    if (boss && !dead.getScoreboardTags().contains("raid_commander") && !dead.getScoreboardTags().contains(Reckoning.TAG)) {
      bossLoot(dead.getLocation(), ring);
    }
    if (Rpg.instance != null) {
      try {
        Rpg.instance.onKill(event, dead, killer, ring);
      } catch (Throwable t) {
        plugin.getLogger().warning("RPG kill rewards failed: " + t);
      }
    }
    if (killer == null || !(dead instanceof Enemy || mythic)) {
      return;
    }
    addXp(killer, boss ? BOSS_XP : mythic ? KILL_XP[ring] : KILL_XP[0], true);
    if (!boss && ThreadLocalRandom.current().nextDouble() < BOOK_DROP[ring]) {
      ItemStack book = DupeGuard.grantBook(killer, bookTier(ring));
      if (book != null) {
        Item item = dead.getWorld().dropItemNaturally(dead.getLocation(), book);
        item.setOwner(killer.getUniqueId());
        killer.sendMessage(Component.text("The monster dropped a bending book!", NamedTextColor.AQUA));
      }
    }
  }

  /** Every online bender gets a book of their own element. Nearby players find it on the ground, the rest get it delivered. */
  private void bossLoot(Location at, int ring) {
    int tier = Math.max(3, bookTier(ring));
    Bukkit.broadcast(Component.text("A boss has fallen! Every bender receives a book.", NamedTextColor.GOLD));
    for (Player p : Bukkit.getOnlinePlayers()) {
      ItemStack book = DupeGuard.grantBook(p, tier);
      if (book == null) {
        continue;
      }
      boolean near = p.getWorld().equals(at.getWorld()) && p.getLocation().distanceSquared(at) < 64 * 64;
      if (near) {
        Item item = at.getWorld().dropItemNaturally(at, book);
        item.setOwner(p.getUniqueId());
      } else {
        for (ItemStack left : p.getInventory().addItem(book).values()) {
          p.getWorld().dropItemNaturally(p.getLocation(), left);
        }
        p.sendMessage(Component.text("A boss book was delivered to your inventory.", NamedTextColor.GOLD));
      }
    }
  }

  // ======================================================================= levels

  private void onBendingDamage(BendingDamageEvent event) {
    User user = event.user();
    AbilityDescription ability = event.ability();
    if (user == null || ability == null || event.target() == null) {
      return;
    }
    int mobLevel = mobBenders.levelOf(user.uuid());
    if (mobLevel > 0) {
      event.damage(event.damage() * (1 + 0.08 * (mobLevel - 1)));
      return;
    }
    if (event.target().uuid().equals(user.uuid()) || Bukkit.getPlayer(event.target().uuid()) != null) {
      return; // no xp from hitting yourself or other players
    }
    Player p = Bukkit.getPlayer(user.uuid());
    if (p == null) {
      return;
    }
    Element element = null;
    for (Element e : ability.elements()) {
      element = e;
      break;
    }
    if (element != null) {
      int amount = (int) Math.ceil(Math.min(20, event.damage()) * 1.5);
      Element el = element;
      Bukkit.getScheduler().runTask(plugin, () -> addXp(p, el, amount));
    }
    org.bukkit.entity.Entity target = Bukkit.getEntity(event.target().uuid());
    if (target instanceof LivingEntity le && oneHit(le)) {
      event.damage(1000); // safe zone monsters fall in one hit
    }
  }

  /** For KorraPack: would this entity die to any hit right now (safe zone monster)? */
  public static boolean oneHitTarget(UUID id) {
    Frontier f = instance;
    org.bukkit.entity.Entity e = Bukkit.getEntity(id);
    return f != null && e instanceof LivingEntity le && f.oneHit(le);
  }

  /** 1.5.6: while the Haven Beacon burns, monsters in the safe zone die in one hit (bending, swords, arrows). */
  boolean oneHit(LivingEntity e) {
    if (SafeBeacon.down() || e instanceof Player || e.getWorld().getEnvironment() != World.Environment.NORMAL
      || !(e instanceof Enemy || e.getScoreboardTags().contains("frontier_mob"))) {
      return false;
    }
    for (String t : e.getScoreboardTags()) {
      if (SAFE_EXEMPT.contains(t)) {
        return false; // revenants, raiders, dungeon guards and bosses fight for real
      }
    }
    return distance(e.getLocation()) <= safe;
  }

  @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
  public void onSafeHit(org.bukkit.event.entity.EntityDamageByEntityEvent event) {
    org.bukkit.entity.Entity attacker = event.getDamager();
    if (attacker instanceof org.bukkit.entity.Projectile proj && proj.getShooter() instanceof org.bukkit.entity.Entity shooter) {
      attacker = shooter;
    }
    if (attacker instanceof Player && event.getEntity() instanceof LivingEntity le && oneHit(le)) {
      event.setDamage(1000);
    }
  }

  private void addXp(Player p, int amount, boolean kill) {
    User user = BendingBooksPlugin.user(p);
    Element element = user == null ? null : BendingBooksPlugin.elementOf(user);
    if (element != null) {
      addXp(p, element, amount);
    }
  }

  /** XP needed to go from level n to n+1. */
  static int needed(int level) {
    return (int) Math.round(100 * Math.pow(level, 1.6));
  }

  static int levelForXp(int total) {
    int level = 1;
    while (level < MAX_LEVEL && total >= needed(level)) {
      total -= needed(level);
      level++;
    }
    return level;
  }

  /** 0..1 progress toward the next level (1 at max level). */
  static double progressForXp(int total) {
    int level = 1;
    while (level < MAX_LEVEL && total >= needed(level)) {
      total -= needed(level);
      level++;
    }
    return level >= MAX_LEVEL ? 1 : total / (double) needed(level);
  }

  private void addXp(Player p, Element element, int amount) {
    if (amount <= 0) {
      return;
    }
    Map<Element, Integer> map = xpOf(p.getUniqueId());
    int before = map.getOrDefault(element, 0);
    int beforeLevel = levelForXp(before);
    if (beforeLevel >= MAX_LEVEL) {
      return;
    }
    int after = before + amount;
    map.put(element, after);
    int afterLevel = levelForXp(after);
    if (afterLevel > beforeLevel) {
      String name = BendingBooksPlugin.elementName(element);
      title(p, Component.text(name + " Level " + afterLevel, NamedTextColor.GOLD),
        Component.text(afterLevel >= MAX_LEVEL ? "Max level!" : "Your bending grows stronger", NamedTextColor.GRAY));
      p.sendMessage(Component.text(name + " is now level " + afterLevel + "!", NamedTextColor.GOLD));
      Sfx.play(p, "ui.levelup", org.bukkit.SoundCategory.PLAYERS, 0.7f, 1.06f);
      User user = BendingBooksPlugin.user(p);
      if (user != null) {
        applyScaling(user);
      }
    }
    saveXp(p.getUniqueId());
  }

  /** Read by KorraPack (reflection): element level 1..10. */
  public static int level(UUID uuid, Element element) {
    Frontier f = instance;
    return f == null ? 1 : levelForXp(f.xpOf(uuid).getOrDefault(element, 0));
  }

  /** Read by KorraPack (reflection): 0..1 toward the next level. */
  public static double progress(UUID uuid, Element element) {
    Frontier f = instance;
    return f == null ? 0 : progressForXp(f.xpOf(uuid).getOrDefault(element, 0));
  }

  /**
   * Level scaling through Bending's own attribute system, so it works on every Bending move:
   * at level 10, +40% range, +30% speed, +30% radius/size, +50% duration, +40% height, +30% strength,
   * -30% charge time. Damage is handled by KorraPack so it also covers KorraPack moves.
   */
  void applyScaling(User user) {
    for (Element element : Element.values()) {
      ModifyPolicy policy = ModifyPolicy.of(element);
      user.attributeModifiers().remove(m -> m.policy().key().equals(policy.key()));
    }
    int reach = Enchants.levelOf(user.uuid(), "reach");
    int swift = Enchants.levelOf(user.uuid(), "swiftcast");
    for (Element element : user.elements()) {
      double f = (level(user.uuid(), element) - 1) / (double) (MAX_LEVEL - 1);
      if (f <= 0 && reach == 0 && swift == 0) {
        continue;
      }
      ModifyPolicy policy = ModifyPolicy.of(element);
      add(user, policy, Attribute.RANGE, (1 + 0.4 * f) * (1 + 0.08 * reach));
      add(user, policy, Attribute.SELECTION, 1 + 0.3 * f);
      add(user, policy, Attribute.SPEED, 1 + 0.3 * f);
      add(user, policy, Attribute.RADIUS, 1 + 0.3 * f);
      add(user, policy, Attribute.DURATION, 1 + 0.5 * f);
      add(user, policy, Attribute.HEIGHT, 1 + 0.4 * f);
      add(user, policy, Attribute.STRENGTH, 1 + 0.3 * f);
      add(user, policy, Attribute.CHARGE_TIME, Math.max(0.3, (1 - 0.3 * f) * (1 - 0.08 * swift)));
    }
  }

  private static void add(User user, ModifyPolicy policy, Attribute attribute, double value) {
    user.attributeModifiers().add(policy, attribute, Modifier.of(ModifierOperation.MULTIPLICATIVE, value));
  }

  @EventHandler
  public void onJoin(PlayerJoinEvent event) {
    Player p = event.getPlayer();
    Bukkit.getScheduler().runTaskLater(plugin, () -> {
      User user = BendingBooksPlugin.user(p);
      if (user != null) {
        applyScaling(user);
      }
    }, 20L);
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    UUID uuid = event.getPlayer().getUniqueId();
    saveXp(uuid);
    xp.remove(uuid);
    lastRing.remove(uuid);
    mood.remove(uuid);
    nextAmbient.remove(uuid);
  }

  private Map<Element, Integer> xpOf(UUID uuid) {
    return xp.computeIfAbsent(uuid, this::loadXp);
  }

  private Map<Element, Integer> loadXp(UUID uuid) {
    Map<Element, Integer> map = new EnumMap<>(Element.class);
    File file = new File(levelFolder, uuid + ".txt");
    if (!file.isFile()) {
      return map;
    }
    try {
      for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
        String[] kv = line.split("=");
        if (kv.length == 2) {
          map.put(Element.valueOf(kv[0].trim()), Integer.parseInt(kv[1].trim()));
        }
      }
    } catch (Exception e) {
      plugin.getLogger().warning("Could not read levels for " + uuid + ": " + e);
    }
    return map;
  }

  private void saveXp(UUID uuid) {
    Map<Element, Integer> map = xp.get(uuid);
    if (map == null) {
      return;
    }
    List<String> lines = new ArrayList<>();
    map.forEach((k, v) -> lines.add(k.name() + "=" + v));
    try {
      Files.write(new File(levelFolder, uuid + ".txt").toPath(), lines, StandardCharsets.UTF_8);
    } catch (IOException e) {
      plugin.getLogger().warning("Could not save levels for " + uuid + ": " + e);
    }
  }

  // ======================================================================= per-player loot chests

  private record ChestHolder(String id, UUID player, Inventory[] inv) implements InventoryHolder {
    @Override
    public Inventory getInventory() {
      return inv[0];
    }
  }

  /**
   * 1.5.8 /frontier resetchests: every loot chest gets fresh loot for everyone. Books left untaken in a chest
   * can be found again (they're no longer counted as given). Returns how many chest records were cleared.
   */
  int resetChests() {
    for (Player p : Bukkit.getOnlinePlayers()) {
      try {
        if (p.getOpenInventory().getTopInventory().getHolder() instanceof ChestHolder) {
          p.closeInventory(); // saves it first, then it gets cleared below
        }
      } catch (Throwable ignored) {
        // keep going
      }
    }
    File[] files = chestFolder.listFiles((d, n) -> n.endsWith(".yml"));
    if (files == null) {
      return 0;
    }
    int cleared = 0;
    for (File file : files) {
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
      org.bukkit.configuration.ConfigurationSection players = yaml.getConfigurationSection("players");
      if (players != null) {
        for (String id : players.getKeys(false)) {
          List<?> items = yaml.getList("players." + id);
          if (items == null) {
            continue;
          }
          for (Object o : items) {
            String key = o instanceof ItemStack stack ? DupeGuard.bookKeyOf(stack) : null;
            if (key != null) {
              try {
                DupeGuard.forgetOffered(UUID.fromString(id), s -> s.equals(key));
              } catch (IllegalArgumentException ignored) {
                // not a player id
              }
            }
          }
        }
      }
      if (file.delete()) {
        cleared++;
      }
    }
    return cleared;
  }

  private static String chestId(Block b) {
    return b.getWorld().getName() + "_" + b.getX() + "_" + b.getY() + "_" + b.getZ();
  }

  @EventHandler(priority = EventPriority.LOW)
  public void onOpen(PlayerInteractEvent event) {
    if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND || event.getClickedBlock() == null) {
      return;
    }
    Player p = event.getPlayer();
    if (p.isSneaking() && !p.getInventory().getItemInMainHand().getType().isAir()) {
      return; // let them place blocks against it
    }
    Block block = event.getClickedBlock();
    BlockState state = block.getState();
    if (!(state instanceof TileState tile)) {
      return;
    }
    PersistentDataContainer pdc = tile.getPersistentDataContainer();
    // First touch of a natural loot chest: remember its loot table and turn it into a per-player chest.
    if (state instanceof Lootable lootable && lootable.getLootTable() != null && !pdc.has(lootKey, PersistentDataType.STRING)) {
      pdc.set(lootKey, PersistentDataType.STRING, lootable.getLootTable().getKey().toString());
      pdc.set(seedKey, PersistentDataType.LONG, lootable.getSeed());
      lootable.setLootTable(null);
      state.update();
      state = block.getState();
      pdc = ((TileState) state).getPersistentDataContainer();
    }
    String table = pdc.get(lootKey, PersistentDataType.STRING);
    if (table == null) {
      return;
    }
    event.setCancelled(true);
    openFor(p, block, table);
  }

  private void openFor(Player p, Block block, String table) {
    String id = chestId(block);
    File file = new File(chestFolder, id + ".yml");
    YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
    String path = "players." + p.getUniqueId();
    Inventory[] holderInv = new Inventory[1];
    ChestHolder holder = new ChestHolder(id, p.getUniqueId(), holderInv);
    Inventory inv = Bukkit.createInventory(holder, 27, "Loot (just for you)");
    holderInv[0] = inv;
    if (yaml.contains(path)) {
      List<?> items = yaml.getList(path);
      if (items != null) {
        for (int i = 0; i < items.size() && i < 27; i++) {
          if (items.get(i) instanceof ItemStack stack) {
            inv.setItem(i, stack);
          }
        }
      }
    } else {
      LootTable loot = Bukkit.getLootTable(NamespacedKey.fromString(table));
      if (loot != null) {
        try {
          LootContext ctx = new LootContext.Builder(block.getLocation()).lootedEntity(p).build();
          loot.fillInventory(inv, new Random(), ctx);
        } catch (Exception e) {
          plugin.getLogger().warning("Frontier: loot table " + table + " failed: " + e);
        }
      }
      ItemStack book = DupeGuard.grantBook(p, bookTier(ring(block.getLocation())));
      if (book != null) {
        inv.addItem(book);
      }
      save(file, yaml, path, inv);
    }
    p.openInventory(inv);
  }

  @EventHandler
  public void onClose(InventoryCloseEvent event) {
    if (event.getInventory().getHolder() instanceof ChestHolder holder) {
      File file = new File(chestFolder, holder.id() + ".yml");
      YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
      save(file, yaml, "players." + holder.player(), event.getInventory());
    }
  }

  private void save(File file, YamlConfiguration yaml, String path, Inventory inv) {
    List<ItemStack> items = new ArrayList<>();
    for (int i = 0; i < inv.getSize(); i++) {
      items.add(inv.getItem(i));
    }
    yaml.set(path, items);
    try {
      yaml.save(file);
    } catch (IOException e) {
      plugin.getLogger().warning("Frontier: could not save chest " + file.getName() + ": " + e);
    }
  }

  @EventHandler(ignoreCancelled = true)
  public void onBreak(BlockBreakEvent event) {
    BlockState state = event.getBlock().getState();
    if (state instanceof TileState tile && tile.getPersistentDataContainer().has(lootKey, PersistentDataType.STRING)) {
      Player p = event.getPlayer();
      if (p.isOp() && p.isSneaking()) {
        return;
      }
      event.setCancelled(true);
      p.sendMessage(Component.text("This loot chest is shared: everyone gets their own loot, so it can't be broken.", NamedTextColor.GRAY));
    }
  }

}
