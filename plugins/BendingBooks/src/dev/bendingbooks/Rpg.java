package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import me.moros.bending.api.GameProvider;
import me.moros.bending.api.event.BendingDamageEvent;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.attribute.AttributeModifier;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * 1.3.0 RPG core: player profiles, coins, adventurer levels (more hearts), kill rewards,
 * boss warnings, solo enrage, and wiring for parties, enchants, quests, NPCs, dungeons, shrines and events.
 */
final class Rpg implements Listener {
  static Rpg instance;

  // ---- adventurer levels: +1 max health (half a heart) per level
  static final int ADV_MAX = 30;
  static final int[] KILL_ADV_XP = {3, 8, 16, 30};
  static final int BOSS_ADV_XP = 300;
  static final int KEEPER_ADV_XP = 150;
  static final int[][] KILL_COINS = {{1, 2}, {2, 5}, {5, 10}, {10, 20}};
  static final double[] ENCHANT_DROP = {0.01, 0.02, 0.03, 0.045};

  final BendingBooksPlugin plugin;
  final Frontier frontier;
  final NamespacedKey coinKey;
  final NamespacedKey healthKey;
  final NamespacedKey pouchKey;
  private final File folder;
  private final Map<UUID, Profile> profiles = new HashMap<>();
  private final Map<UUID, BossBar> rewardBars = new HashMap<>();
  private final Map<UUID, Long> rewardBarUntil = new HashMap<>();
  private final Map<UUID, Long> lastHurt = new HashMap<>();
  private final Map<String, Long> warned = new HashMap<>();

  Parties parties;
  Enchants enchants;
  Quests quests;
  Npcs npcs;
  Dungeons dungeons;
  Shrines shrines;
  WorldEvents events;
  Bosses bosses;
  Bolts bolts;
  Guide guide;
  Forge forge;
  Bounties bounties;
  SpiritWorld spiritWorld;
  // 1.5.0
  SafeBeacon beacon;
  Reckoning reckoning;
  Titles titles;
  Wards wards;
  DeathPenalty death;

  static final class Profile {
    long coins;
    int advXp;
    final List<String> quests = new ArrayList<>();
    final Set<String> shrines = new LinkedHashSet<>();
    final Set<String> bought = new HashSet<>();
    long boughtDay;
    boolean dirty;
    // 1.5.0
    final Map<String, Integer> stats = new HashMap<>();
    final Map<String, Integer> bestiary = new HashMap<>();
    final Map<String, Integer> bestLevel = new HashMap<>();
    final Map<String, Integer> recent = new HashMap<>();
    final Set<String> titlesSeen = new HashSet<>();
    double grudge;
    int chainKills;
    int chainIndex;
    long lastReckoning;
    String title;

    int stat(String key) {
      return stats.getOrDefault(key, 0);
    }

    void addStat(String key, int n) {
      stats.merge(key, n, Integer::sum);
      dirty = true;
    }

    void maxStat(String key, int value) {
      if (value > stat(key)) {
        stats.put(key, value);
        dirty = true;
      }
    }
  }

  private static void readMap(YamlConfiguration y, String path, Map<String, Integer> into) {
    org.bukkit.configuration.ConfigurationSection sec = y.getConfigurationSection(path);
    if (sec != null) {
      for (String k : sec.getKeys(false)) {
        into.put(k, sec.getInt(k));
      }
    }
  }

  private Rpg(BendingBooksPlugin plugin, Frontier frontier) {
    this.plugin = plugin;
    this.frontier = frontier;
    this.coinKey = new NamespacedKey(plugin, "coins");
    this.healthKey = new NamespacedKey(plugin, "adventurer_health");
    this.pouchKey = new NamespacedKey(plugin, "coin_pouch");
    // 1.3.1: NOT "players" (that folder holds BendingBooks' learned abilities)
    this.folder = new File(plugin.getDataFolder(), "rpg");
    folder.mkdirs();
  }

  static void install(BendingBooksPlugin plugin, Frontier frontier) {
    Rpg rpg = new Rpg(plugin, frontier);
    instance = rpg;
    rpg.parties = new Parties(rpg);
    rpg.enchants = new Enchants(rpg);
    rpg.quests = new Quests(rpg);
    rpg.npcs = new Npcs(rpg);
    rpg.dungeons = new Dungeons(rpg);
    rpg.shrines = new Shrines(rpg);
    rpg.events = new WorldEvents(rpg);
    rpg.bosses = new Bosses(rpg);
    Items.init(plugin);
    rpg.bolts = new Bolts(rpg);
    rpg.guide = new Guide(rpg);
    rpg.forge = new Forge(rpg);
    rpg.bounties = new Bounties(rpg);
    rpg.spiritWorld = new SpiritWorld(rpg);
    var pm = plugin.getServer().getPluginManager();
    for (Listener l : new Listener[]{rpg, rpg.enchants, rpg.npcs, rpg.shrines, rpg.quests, rpg.bolts, rpg.forge, rpg.bounties, rpg.spiritWorld}) {
      pm.registerEvents(l, plugin);
    }
    // 1.5.0: the Reckoning, the Haven Beacon, titles, Spirit Wards, softer deaths
    try {
      rpg.beacon = new SafeBeacon(rpg);
      rpg.wards = new Wards(rpg);
      rpg.reckoning = new Reckoning(rpg);
      rpg.titles = new Titles(rpg);
      rpg.death = new DeathPenalty(rpg);
      for (Listener l : new Listener[]{rpg.beacon, rpg.wards, rpg.reckoning, rpg.titles, rpg.death}) {
        pm.registerEvents(l, plugin);
      }
    } catch (Throwable t) {
      plugin.getLogger().warning("1.5.0 systems could not start: " + t);
      t.printStackTrace();
    }
    plugin.getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, event -> {
      Commands c = event.registrar();
      c.register("coins", "Show your coins", List.of("bal", "balance"), rpg.coinsCommand());
      c.register("pay", "Give coins to a player", List.of(), rpg.payCommand());
      c.register("adventure", "Show your adventurer level", List.of("level", "stats"), rpg.statsCommand());
      c.register("party", "Party up with friends", List.of(), rpg.parties.command());
      c.register("p", "Party chat", List.of("pc"), rpg.parties.chatCommand());
      c.register("quests", "Your active quests", List.of("quest"), rpg.quests.command());
      c.register("guide", "What to do next, and how to get any item", List.of("manual"), rpg.guide.command());
      c.register("bounty", "Put a price on someone's head", List.of("bounties"), rpg.bounties.command());
      if (rpg.reckoning != null) {
        c.register("reckoning", "How angry the dead are with you", List.of("grudge"), rpg.reckoning.command());
      }
      if (rpg.titles != null) {
        c.register("titles", "Pick a title to show in chat", List.of("title"), rpg.titles.command());
      }
      c.register("frontier", "Frontier admin: beacon, reckon, grudge", List.of(), rpg.adminCommand());
    });
    Bukkit.getScheduler().runTask(plugin, rpg::hookBending);
    Bukkit.getScheduler().runTaskTimer(plugin, rpg::tickSecond, 20L, 20L);
    Bukkit.getScheduler().runTaskTimer(plugin, rpg::saveAll, 1200L, 1200L);
    for (Player p : Bukkit.getOnlinePlayers()) {
      rpg.applyHealth(p);
    }
  }

  private void hookBending() {
    try {
      GameProvider.get().eventBus().subscribe(BendingDamageEvent.class, this::onBendingDamage);
    } catch (Exception e) {
      plugin.getLogger().warning("RPG: could not hook Bending damage: " + e);
    }
  }

  // ======================================================================= profiles

  Profile profile(UUID uuid) {
    return profiles.computeIfAbsent(uuid, this::load);
  }

  private Profile load(UUID uuid) {
    Profile p = new Profile();
    File file = new File(folder, uuid + ".yml");
    if (!file.isFile()) {
      // 1.3.0 wrote here by mistake; read it if the migration hasn't moved it yet
      File old = new File(new File(plugin.getDataFolder(), "players"), uuid + ".yml");
      if (!old.isFile()) {
        return p;
      }
      file = old;
    }
    YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
    p.coins = y.getLong("coins", 0);
    p.advXp = y.getInt("adventure-xp", 0);
    p.quests.addAll(y.getStringList("quests"));
    p.shrines.addAll(y.getStringList("shrines"));
    p.bought.addAll(y.getStringList("bought"));
    p.boughtDay = y.getLong("bought-day", 0);
    readMap(y, "stats", p.stats);
    readMap(y, "bestiary", p.bestiary);
    readMap(y, "best-level", p.bestLevel);
    readMap(y, "recent", p.recent);
    p.titlesSeen.addAll(y.getStringList("titles-seen"));
    p.grudge = y.getDouble("grudge", 0);
    p.chainKills = y.getInt("chain-kills", 0);
    p.chainIndex = y.getInt("chain-index", 0);
    p.lastReckoning = y.getLong("last-reckoning", 0);
    p.title = y.getString("title");
    return p;
  }

  void save(UUID uuid) {
    Profile p = profiles.get(uuid);
    if (p == null) {
      return;
    }
    YamlConfiguration y = new YamlConfiguration();
    y.set("coins", p.coins);
    y.set("adventure-xp", p.advXp);
    y.set("quests", new ArrayList<>(p.quests));
    y.set("shrines", new ArrayList<>(p.shrines));
    y.set("bought", new ArrayList<>(p.bought));
    y.set("bought-day", p.boughtDay);
    y.set("stats", p.stats);
    y.set("bestiary", p.bestiary);
    y.set("best-level", p.bestLevel);
    y.set("recent", p.recent);
    y.set("titles-seen", new ArrayList<>(p.titlesSeen));
    y.set("grudge", Math.round(p.grudge * 100) / 100.0);
    y.set("chain-kills", p.chainKills);
    y.set("chain-index", p.chainIndex);
    y.set("last-reckoning", p.lastReckoning);
    y.set("title", p.title);
    try {
      y.save(new File(folder, uuid + ".yml"));
      p.dirty = false;
    } catch (IOException e) {
      plugin.getLogger().warning("RPG: could not save " + uuid + ": " + e);
    }
  }

  private void saveAll() {
    for (UUID uuid : new ArrayList<>(profiles.keySet())) {
      if (profiles.get(uuid).dirty) {
        save(uuid);
      }
    }
  }

  void saveEverything() {
    for (UUID uuid : new ArrayList<>(profiles.keySet())) {
      save(uuid);
    }
    if (shrines != null) {
      shrines.saveAll();
    }
  }

  @EventHandler
  public void onJoin(PlayerJoinEvent event) {
    Player p = event.getPlayer();
    profile(p.getUniqueId());
    Bukkit.getScheduler().runTaskLater(plugin, () -> {
      applyHealth(p);
      quests.refreshBar(p);
    }, 10L);
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    UUID uuid = event.getPlayer().getUniqueId();
    save(uuid);
    profiles.remove(uuid);
    rewardBars.remove(uuid);
    parties.onQuit(event.getPlayer());
  }

  /** /frontier: admin tools for 1.5.0. */
  private BasicCommand adminCommand() {
    return new BasicCommand() {
      @Override
      public void execute(io.papermc.paper.command.brigadier.CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        if (!sender.hasPermission("bendingbooks.admin")) {
          msg(sender, "Admins only.", NamedTextColor.RED);
          return;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("resetchests")) {
          int n = frontier.resetChests();
          msg(sender, "Reset " + n + " loot chest" + (n == 1 ? "" : "s") + ". Everyone gets fresh loot from every loot chest.", NamedTextColor.GREEN);
          Bukkit.broadcast(Component.text("All loot chests have been refilled. Everyone gets fresh loot (and maybe a book) from each one.", NamedTextColor.GOLD));
          return;
        }
        if (beacon != null && beacon.admin(source, args)) {
          return;
        }
        if (reckoning != null && reckoning.admin(source, args)) {
          return;
        }
        msg(sender, "/frontier beacon [set|status|heal|fall|remove]  (set: look at a beacon in the safe zone)", NamedTextColor.GRAY);
        msg(sender, "/frontier reckon <player> [size]  |  /frontier reckon stop <player>", NamedTextColor.GRAY);
        msg(sender, "/frontier grudge <player> [value]", NamedTextColor.GRAY);
        msg(sender, "/frontier resetchests  (fresh loot in every loot chest, for everyone)", NamedTextColor.GRAY);
      }

      @Override
      public java.util.Collection<String> suggest(io.papermc.paper.command.brigadier.CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
          return List.of("beacon", "reckon", "grudge", "resetchests");
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("beacon")) {
          return List.of("set", "status", "heal", "fall", "remove");
        }
        List<String> names = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
          names.add(p.getName());
        }
        return names;
      }
    };
  }

  /** Last chance to save when the server stops (quit events come after plugins are disabled). */
  @EventHandler
  public void onDisable(org.bukkit.event.server.PluginDisableEvent event) {
    if (event.getPlugin() != plugin) {
      return;
    }
    saveEverything();
    if (reckoning != null) {
      reckoning.save();
    }
    if (beacon != null) {
      beacon.save();
    }
  }

  // ======================================================================= coins

  long coins(Player p) {
    return profile(p.getUniqueId()).coins;
  }

  void addCoins(Player p, long amount) {
    if (amount <= 0) {
      return;
    }
    Profile pr = profile(p.getUniqueId());
    pr.coins += amount;
    pr.dirty = true;
    Sfx.play(p, "ui.coin", org.bukkit.SoundCategory.PLAYERS, 0.5f, Sfx.vary());
    showReward(p, "+" + amount + " coins");
  }

  boolean spend(Player p, long amount) {
    Profile pr = profile(p.getUniqueId());
    if (pr.coins < amount) {
      return false;
    }
    pr.coins -= amount;
    pr.dirty = true;
    return true;
  }

  /** Coins on the ground: a gold nugget that goes straight into your wallet when picked up. */
  void dropCoins(Location at, long amount, UUID owner) {
    if (amount <= 0) {
      return;
    }
    ItemStack stack = new ItemStack(Material.GOLD_NUGGET);
    ItemMeta meta = stack.getItemMeta();
    meta.setDisplayName("§6" + amount + " coins");
    meta.getPersistentDataContainer().set(coinKey, PersistentDataType.LONG, amount);
    Items.model(meta, "coins");
    stack.setItemMeta(meta);
    Item item = at.getWorld().dropItemNaturally(at, stack);
    if (owner != null) {
      item.setOwner(owner);
    }
  }

  /** Coins spilled on death: no amount on the item, so nobody learns how rich you were. */
  void dropCoinPouch(Location at, long amount) {
    if (amount <= 0) {
      return;
    }
    ItemStack stack = new ItemStack(Material.GOLD_NUGGET);
    ItemMeta meta = stack.getItemMeta();
    meta.setDisplayName("§6Coin Pouch");
    meta.getPersistentDataContainer().set(coinKey, PersistentDataType.LONG, amount);
    meta.getPersistentDataContainer().set(pouchKey, PersistentDataType.BYTE, (byte) 1);
    Items.model(meta, "coins");
    stack.setItemMeta(meta);
    at.getWorld().dropItemNaturally(at, stack);
  }

  private boolean isPouch(ItemStack stack) {
    return stack != null && stack.hasItemMeta() && stack.getItemMeta().getPersistentDataContainer().has(pouchKey, PersistentDataType.BYTE);
  }

  private long coinValue(ItemStack stack) {
    if (stack == null || stack.getType() != Material.GOLD_NUGGET || !stack.hasItemMeta()) {
      return 0;
    }
    Long v = stack.getItemMeta().getPersistentDataContainer().get(coinKey, PersistentDataType.LONG);
    return v == null ? 0 : v * stack.getAmount();
  }

  @EventHandler(ignoreCancelled = true)
  public void onPickup(EntityPickupItemEvent event) {
    if (!(event.getEntity() instanceof Player p)) {
      return;
    }
    long value = coinValue(event.getItem().getItemStack());
    if (value > 0) {
      event.setCancelled(true);
      boolean pouch = isPouch(event.getItem().getItemStack());
      event.getItem().remove();
      if (pouch) {
        addCoinsQuietly(p, value);
      } else {
        addCoins(p, value);
      }
    }
  }

  /** Adds coins without saying how many (coin pouches). */
  void addCoinsQuietly(Player p, long amount) {
    Profile pr = profile(p.getUniqueId());
    pr.coins += amount;
    pr.dirty = true;
    Sfx.play(p, "ui.coin", org.bukkit.SoundCategory.PLAYERS, 0.5f, Sfx.vary());
    showReward(p, "+ a coin pouch");
  }

  /** Coin nuggets that ended up in an inventory (hoppers, chests) can be cashed in with a right-click. */
  @EventHandler
  public void onCashIn(PlayerInteractEvent event) {
    if (event.getHand() != EquipmentSlot.HAND || (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)) {
      return;
    }
    Player p = event.getPlayer();
    ItemStack hand = p.getInventory().getItemInMainHand();
    long value = coinValue(hand);
    if (value > 0) {
      event.setCancelled(true);
      boolean pouch = isPouch(hand);
      p.getInventory().setItemInMainHand(null);
      if (pouch) {
        addCoinsQuietly(p, value);
      } else {
        addCoins(p, value);
      }
    }
  }

  private BasicCommand coinsCommand() {
    return (source, args) -> {
      if (source.getSender() instanceof Player p) {
        p.sendMessage(Component.text("You have " + coins(p) + " coins.", NamedTextColor.GOLD));
      }
    };
  }

  private BasicCommand payCommand() {
    return (source, args) -> {
      if (!(source.getSender() instanceof Player p)) {
        return;
      }
      if (args.length < 2) {
        p.sendMessage(Component.text("Usage: /pay <player> <amount>", NamedTextColor.GRAY));
        return;
      }
      Player to = Bukkit.getPlayerExact(args[0]);
      long amount;
      try {
        amount = Long.parseLong(args[1]);
      } catch (NumberFormatException e) {
        amount = -1;
      }
      if (to == null || to.equals(p) || amount <= 0) {
        p.sendMessage(Component.text("Usage: /pay <online player> <amount>", NamedTextColor.GRAY));
        return;
      }
      if (!spend(p, amount)) {
        p.sendMessage(Component.text("You only have " + coins(p) + " coins.", NamedTextColor.RED));
        return;
      }
      addCoins(to, amount);
      p.sendMessage(Component.text("Sent " + amount + " coins to " + to.getName() + ".", NamedTextColor.GOLD));
      to.sendMessage(Component.text(p.getName() + " sent you " + amount + " coins.", NamedTextColor.GOLD));
    };
  }

  // ======================================================================= adventurer levels

  static int advNeeded(int level) {
    return 50 + 40 * level;
  }

  static int advLevel(int xp) {
    int level = 1;
    while (level < ADV_MAX && xp >= advNeeded(level)) {
      xp -= advNeeded(level);
      level++;
    }
    return level;
  }

  /** XP into the current level. */
  static int advInto(int xp) {
    int level = 1;
    while (level < ADV_MAX && xp >= advNeeded(level)) {
      xp -= advNeeded(level);
      level++;
    }
    return xp;
  }

  void addAdvXp(Player p, int amount) {
    amount = (int) Math.round(amount * (1 + 0.10 * enchants.level(p.getUniqueId(), "wanderer")
      + 0.10 * enchants.level(p.getUniqueId(), "avatars_echo")));
    if (amount <= 0) {
      return;
    }
    Profile pr = profile(p.getUniqueId());
    int before = advLevel(pr.advXp);
    if (before >= ADV_MAX) {
      return;
    }
    pr.advXp += amount;
    pr.dirty = true;
    int after = advLevel(pr.advXp);
    if (after > before) {
      applyHealth(p);
      p.showTitle(net.kyori.adventure.title.Title.title(Component.text("Adventurer Level " + after, NamedTextColor.GREEN),
        Component.text("+" + (after - before) + " max health", NamedTextColor.RED),
        net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(250), java.time.Duration.ofSeconds(2), java.time.Duration.ofMillis(500))));
      Sfx.play(p, "ui.levelup", org.bukkit.SoundCategory.PLAYERS, 0.75f, 1f);
    }
    showReward(p, "+" + amount + " adventure XP");
  }

  int advLevel(Player p) {
    return advLevel(profile(p.getUniqueId()).advXp);
  }

  void applyHealth(Player p) {
    try {
      AttributeInstance inst = p.getAttribute(Attribute.MAX_HEALTH);
      if (inst == null) {
        return;
      }
      inst.removeModifier(healthKey);
      int bonus = advLevel(p) - 1;
      if (bonus > 0) {
        inst.addModifier(new AttributeModifier(healthKey, bonus, AttributeModifier.Operation.ADD_NUMBER));
      }
    } catch (Throwable t) {
      plugin.getLogger().warning("RPG: could not set health for " + p.getName() + ": " + t);
    }
  }

  /** One bar at the top for rewards: level progress plus what you just earned. Fades after 4 seconds. */
  void showReward(Player p, String what) {
    Profile pr = profile(p.getUniqueId());
    int level = advLevel(pr.advXp);
    float progress = level >= ADV_MAX ? 1f : Math.min(1f, advInto(pr.advXp) / (float) advNeeded(level));
    Component name = Component.text("Adventurer Lv " + level + "  ", NamedTextColor.GREEN)
      .append(Component.text(what + "  ", NamedTextColor.YELLOW))
      .append(Component.text(pr.coins + " coins", NamedTextColor.GOLD));
    BossBar bar = rewardBars.get(p.getUniqueId());
    if (bar == null) {
      bar = BossBar.bossBar(name, progress, BossBar.Color.GREEN, BossBar.Overlay.PROGRESS);
      rewardBars.put(p.getUniqueId(), bar);
    } else {
      bar.name(name);
      bar.progress(progress);
    }
    p.showBossBar(bar);
    rewardBarUntil.put(p.getUniqueId(), System.currentTimeMillis() + 4000);
  }

  private BasicCommand statsCommand() {
    return (source, args) -> {
      if (!(source.getSender() instanceof Player p)) {
        return;
      }
      Profile pr = profile(p.getUniqueId());
      int level = advLevel(pr.advXp);
      p.sendMessage(Component.text("Adventurer level " + level + "/" + ADV_MAX
        + (level < ADV_MAX ? "  (" + advInto(pr.advXp) + "/" + advNeeded(level) + " XP)" : "  (max)"), NamedTextColor.GREEN));
      p.sendMessage(Component.text("Bonus health: +" + (level - 1) + "   Coins: " + pr.coins, NamedTextColor.GRAY));
      p.sendMessage(Component.text("Bending enchants: " + enchants.summary(p.getUniqueId()), NamedTextColor.LIGHT_PURPLE));
    };
  }

  // ======================================================================= kills

  /** Called by Frontier for every mob death. */
  void onKill(EntityDeathEvent event, LivingEntity dead, Player killer, int ring) {
    Set<String> tags = dead.getScoreboardTags();
    boolean boss = tags.contains("frontier_boss");
    boolean keeper = tags.contains("frontier_keeper");
    boolean revenant = false;
    if (reckoning != null) {
      try {
        revenant = reckoning.onMobDeath(dead, killer);
      } catch (Throwable t) {
        plugin.getLogger().warning("Reckoning death hook failed: " + t);
      }
    }
    if (keeper && !revenant) {
      dungeons.onKeeperDeath(dead.getLocation(), ring);
    }
    if (boss || keeper) {
      bosses.forget(dead.getUniqueId());
    }
    if (tags.contains("raid_commander")) {
      events.onCommanderDeath(dead.getLocation());
    }
    if (tags.contains("world_boss")) {
      events.onWorldBossDeath(dead.getLocation());
    }
    if (tags.contains(SpiritWorld.TAG)) {
      spiritWorld.onDeath(dead.getLocation());
    }
    if (killer == null || !(dead instanceof org.bukkit.entity.Enemy || tags.contains("frontier_mob") || boss)) {
      return; // no rewards for cows, villagers and pets
    }
    List<Player> squad = parties.nearby(killer, 48);
    String mobName = Frontier.plainName(dead);
    if (mobName.startsWith("Risen ")) {
      mobName = mobName.substring(6); // revenants still count for hunt quests
    } else if (mobName.startsWith("Breaching ")) {
      mobName = mobName.substring(10);
    }
    String mobType = null;
    int mobLevel = 1;
    try {
      mobType = Mythic.typeOf(dead);
      mobLevel = Mythic.levelOf(dead);
      if (mobLevel <= 0) {
        mobLevel = frontier.mobLevel(dead.getLocation());
      }
    } catch (Throwable ignored) {
      // bestiary is best-effort
    }
    for (Player p : squad) {
      Profile pr = profile(p.getUniqueId());
      Reckoning.unlock(pr, mobType, mobLevel);
      if (p.equals(killer)) {
        pr.addStat("kills", 1);
      }
      if (boss) {
        pr.addStat("bosses", 1);
      }
      if (keeper) {
        pr.addStat("keepers", 1);
      }
      if (tags.contains(SpiritWorld.TAG)) {
        pr.addStat("sovereign", 1);
      }
    }
    if (reckoning != null) {
      reckoning.onKill(killer, dead, mobType, mobLevel);
    }
    double spirit = events.spiritNight() ? 1.5 : 1;
    int advXp = boss ? BOSS_ADV_XP : keeper ? KEEPER_ADV_XP : KILL_ADV_XP[ring];
    long coins;
    if (boss) {
      coins = 100 + ThreadLocalRandom.current().nextInt(101);
    } else if (keeper) {
      coins = (40 + ThreadLocalRandom.current().nextInt(41)) * (ring + 1L);
    } else {
      int[] range = KILL_COINS[ring];
      coins = range[0] + ThreadLocalRandom.current().nextInt(range[1] - range[0] + 1);
    }
    for (Player p : squad) {
      addAdvXp(p, advXp);
      long c = Math.round(coins * spirit * (1 + 0.15 * enchants.level(p.getUniqueId(), "fortune")));
      if (p.equals(killer)) {
        dropCoins(dead.getLocation(), c, p.getUniqueId());
      } else {
        addCoins(p, c);
      }
      quests.onKill(p, mobName, boss);
      if (boss) {
        Quests.give(p, enchants.book(Math.max(2, ring), 1));
      }
      ThreadLocalRandom r = ThreadLocalRandom.current();
      int shards = boss ? 2 + r.nextInt(2) : keeper ? 1 + r.nextInt(2) : 0;
      if (shards > 0) {
        ItemStack s = Items.shard();
        s.setAmount(shards);
        Quests.give(p, s);
      }
      if ((boss && r.nextDouble() < 0.30) || (keeper && r.nextDouble() < 0.04)) {
        Quests.give(p, Items.core());
        Rpg.msg(p, "You found a Spirit Core!", NamedTextColor.LIGHT_PURPLE);
      }
    }
    if (!boss && !keeper && ring >= 2 && ThreadLocalRandom.current().nextDouble() < (ring >= 3 ? 0.04 : 0.02)) {
      Item shard = dead.getWorld().dropItemNaturally(dead.getLocation(), Items.shard());
      shard.setOwner(killer.getUniqueId());
    }
    if (!boss && !keeper && ThreadLocalRandom.current().nextDouble() < ENCHANT_DROP[ring]) {
      dead.getWorld().dropItemNaturally(dead.getLocation(), enchants.book(ring, 0));
      killer.sendMessage(Component.text("A bending tome dropped!", NamedTextColor.LIGHT_PURPLE));
    }
    if (boss && ThreadLocalRandom.current().nextDouble() < 0.10) {
      dead.getWorld().dropItemNaturally(dead.getLocation(), Npcs.tome(Npcs.rollTomeRarity(3)));
      Bukkit.broadcast(Component.text("A Magic Tome fell from the boss!", NamedTextColor.DARK_PURPLE));
    }
    if (keeper && ThreadLocalRandom.current().nextDouble() < 0.04 + 0.01 * ring) {
      dead.getWorld().dropItemNaturally(dead.getLocation(), Npcs.tome(Npcs.rollTomeRarity(ring)));
    }
  }

  // ======================================================================= combat: party safety, ward, leech, solo bosses

  private void onBendingDamage(BendingDamageEvent event) {
    if (event.user() == null || event.target() == null) {
      return;
    }
    UUID attacker = event.user().uuid();
    UUID target = event.target().uuid();
    if (parties.same(attacker, target)) {
      if (event instanceof me.moros.bending.api.event.Cancellable c) {
        c.cancelled(true);
      }
      return;
    }
    Player p = Bukkit.getPlayer(attacker);
    Player targetPlayer = Bukkit.getPlayer(target);
    if (p != null && targetPlayer != null && (frontier.ring(p.getLocation()) == 0 || frontier.ring(targetPlayer.getLocation()) == 0)) {
      if (event instanceof me.moros.bending.api.event.Cancellable c) {
        c.cancelled(true); // no PvP in the safe zone
      }
      return;
    }
    if (p != null && event.ability() != null) {
      me.moros.bending.api.ability.element.Element el = null;
      for (me.moros.bending.api.ability.element.Element e : event.ability().elements()) {
        el = e;
        break;
      }
      double mult = Weather.mult(p, el);
      Entity hitEntity = Bukkit.getEntity(target);
      if (hitEntity != null && hitEntity.getScoreboardTags().contains(SpiritWorld.TAG)) {
        mult *= bosses.sovereignMultiplier(target, el);
      }
      if (mult != 1) {
        event.damage(event.damage() * mult);
      }
    }
    if (p != null) {
      int leech = enchants.level(attacker, "spirit_leech");
      if (leech > 0) {
        double heal = event.damage() * 0.03 * leech;
        Bukkit.getScheduler().runTask(plugin, () -> heal(p, heal));
      }
    }
  }

  private static void heal(Player p, double amount) {
    AttributeInstance max = p.getAttribute(Attribute.MAX_HEALTH);
    double cap = max == null ? 20 : max.getValue();
    if (!p.isDead()) {
      p.setHealth(Math.min(cap, p.getHealth() + amount));
    }
  }

  private static Entity source(Entity damager) {
    if (damager instanceof Projectile proj && proj.getShooter() instanceof Entity shooter) {
      return shooter;
    }
    return damager;
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onHit(EntityDamageByEntityEvent event) {
    Entity attacker = source(event.getDamager());
    Entity victim = event.getEntity();
    if (attacker instanceof Player a && victim instanceof Player v && (parties.same(a.getUniqueId(), v.getUniqueId())
      || frontier.ring(a.getLocation()) == 0 || frontier.ring(v.getLocation()) == 0)) {
      event.setCancelled(true); // party members and the safe zone are PvP-free
      return;
    }
    Set<String> victimTags = victim.getScoreboardTags();
    if (attacker instanceof Player a && (victimTags.contains("frontier_boss") || victimTags.contains("frontier_keeper"))) {
      bosses.hitBy(victim.getUniqueId());
      if (!victimTags.contains("frontier_boss") || victimTags.contains(Reckoning.TAG)) {
        return; // keepers have no shield, and risen bosses came for you whether you have a squad or not
      }
      int players = 0;
      for (Entity e : victim.getNearbyEntities(32, 16, 32)) {
        if (e instanceof Player) {
          players++;
        }
      }
      if (players < 2) {
        // Bosses are a 2v1 minimum. Alone, you barely scratch them.
        event.setDamage(event.getDamage() * 0.15);
        if (ThreadLocalRandom.current().nextDouble() < 0.2) {
          a.sendActionBar(Component.text("It shrugs off a lone fighter. Bring at least one more bender.", NamedTextColor.RED));
        }
      }
      return;
    }
    if (!(victim instanceof Player v)) {
      return;
    }
    Set<String> tags = attacker.getScoreboardTags();
    if (!(tags.contains("frontier_mob") || tags.contains("frontier_boss"))) {
      return;
    }
    double mult = 1 - 0.05 * Math.min(8, enchants.level(v.getUniqueId(), "ward"));
    if (tags.contains("frontier_boss") || tags.contains("frontier_keeper")) {
      int players = 0;
      for (Entity e : attacker.getNearbyEntities(32, 16, 32)) {
        if (e instanceof Player) {
          players++;
        }
      }
      if (players <= 1) {
        mult *= tags.contains("frontier_keeper") ? 2.0 : 1.6; // built for squads: alone, they hit much harder
        if (ThreadLocalRandom.current().nextDouble() < 0.15) {
          v.sendActionBar(Component.text("The boss senses you're alone...", NamedTextColor.DARK_RED));
        }
      }
    }
    event.setDamage(event.getDamage() * mult);
  }

  /** Bosses copy the healing of the player closest to them. */
  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onPlayerHeal(org.bukkit.event.entity.EntityRegainHealthEvent event) {
    if (event.getEntity() instanceof Player p) {
      bosses.mirrorHeal(p, event.getAmount());
    }
  }

  @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
  public void onHurt(EntityDamageEvent event) {
    if (event.getEntity() instanceof Player p) {
      lastHurt.put(p.getUniqueId(), System.currentTimeMillis());
    }
  }

  boolean inCombat(Player p) {
    Long t = lastHurt.get(p.getUniqueId());
    return t != null && System.currentTimeMillis() - t < 10_000;
  }

  // ======================================================================= every second

  private void tickSecond() {
    long now = System.currentTimeMillis();
    for (Player p : Bukkit.getOnlinePlayers()) {
      Long until = rewardBarUntil.get(p.getUniqueId());
      if (until != null && now > until) {
        BossBar bar = rewardBars.get(p.getUniqueId());
        if (bar != null) {
          p.hideBossBar(bar);
        }
        rewardBarUntil.remove(p.getUniqueId());
      }
      bossWarnings(p, now);
    }
    try {
      tickBosses();
    } catch (Throwable t) {
      // keep going
    }
    try {
      enchants.tick();
    } catch (Throwable t) {
      // keep going
    }
    try {
      dungeons.tick();
    } catch (Throwable t) {
      // keep going
    }
    try {
      npcs.tick();
    } catch (Throwable t) {
      // keep going
    }
    try {
      events.tick();
    } catch (Throwable t) {
      // keep going
    }
    warned.values().removeIf(t -> now - t > 120_000);
  }

  private void tickBosses() {
    Map<UUID, LivingEntity> found = new HashMap<>();
    for (Player p : Bukkit.getOnlinePlayers()) {
      for (Entity e : p.getNearbyEntities(40, 20, 40)) {
        Set<String> tags = e.getScoreboardTags();
        if (e instanceof LivingEntity le && (tags.contains("frontier_boss") || tags.contains("frontier_keeper"))) {
          found.put(e.getUniqueId(), le);
        }
      }
    }
    for (LivingEntity boss : found.values()) {
      List<Player> near = new ArrayList<>();
      for (Entity e : boss.getNearbyEntities(40, 20, 40)) {
        if (e instanceof Player p) {
          near.add(p);
        }
      }
      bosses.tick(boss, near);
    }
  }

  /** A popup when you get near a boss: they're meant for squads. */
  private void bossWarnings(Player p, long now) {
    for (Entity e : p.getNearbyEntities(40, 20, 40)) {
      Set<String> tags = e.getScoreboardTags();
      if (!(tags.contains("frontier_boss") || tags.contains("frontier_keeper")) || !(e instanceof LivingEntity le)) {
        continue;
      }
      String key = p.getUniqueId() + ":" + e.getUniqueId();
      if (warned.containsKey(key)) {
        continue;
      }
      warned.put(key, now);
      String name = Frontier.plainName(le);
      p.showTitle(net.kyori.adventure.title.Title.title(Component.text("⚠ " + name, NamedTextColor.RED),
        Component.text("Needs a squad of 2+. Alone, your attacks barely land.", NamedTextColor.GRAY),
        net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(200), java.time.Duration.ofSeconds(3), java.time.Duration.ofMillis(600))));
      Sfx.play(p, "reckoning.toll", org.bukkit.SoundCategory.HOSTILE, 0.5f, 1.25f);
    }
  }

  static void msg(CommandSender to, String text, NamedTextColor color) {
    to.sendMessage(Component.text(text, color));
  }
}
