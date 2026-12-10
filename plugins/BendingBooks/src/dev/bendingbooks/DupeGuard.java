package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Predicate;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.SequenceStep;
import me.moros.bending.api.GameProvider;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.event.ElementChangeEvent;
import me.moros.bending.api.platform.potion.Potion;
import me.moros.bending.api.platform.potion.PotionEffect;
import me.moros.bending.api.user.User;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Added in 1.1.0.
 * - Every loot chest gives a book (guaranteed-book).
 * - A book is never offered twice: remembers every book a player was given, even if they left it in a chest.
 * - Airbenders take no fall damage (air-no-fall-damage).
 * - Stops the starter welcome from showing twice.
 */
public final class DupeGuard implements Listener {
  private static DupeGuard instance;

  private final BendingBooksPlugin plugin;
  private final NamespacedKey bookKey;
  private final File folder;
  private final Map<UUID, Set<String>> offered = new ConcurrentHashMap<>();
  private final Set<UUID> welcomedThisTick = new HashSet<>();

  private DupeGuard(BendingBooksPlugin plugin) {
    this.plugin = plugin;
    this.bookKey = new NamespacedKey(plugin, "ability");
    this.folder = new File(plugin.getDataFolder(), "offered");
    folder.mkdirs();
  }

  /** Called at the start of BendingBooksPlugin.onEnable (patched in). */
  public static void install(BendingBooksPlugin plugin) {
    try {
      // 1.5.8: configs from older versions are missing newer settings (like KorraPack ability tiers): add them, keep everything else
      plugin.getConfig().options().copyDefaults(true);
      plugin.saveConfig();
    } catch (Throwable t) {
      plugin.getLogger().warning("Could not add new default settings to config.yml: " + t);
    }
    instance = new DupeGuard(plugin);
    plugin.getServer().getPluginManager().registerEvents(instance, plugin);
    DupeGuard g = instance;
    Bukkit.getScheduler().runTask(plugin, g::hookEffects);
    plugin.getServer().getPluginManager().registerEvents(new Pages(plugin), plugin);
    try {
      Frontier.install(plugin);
    } catch (Throwable t) {
      plugin.getLogger().warning("Frontier could not start: " + t);
    }
  }

  // ---------------------------------------------------------------- permanent element effects (1.1.1)

  private record Buff(Element element, PotionEffect effect, int amplifier) {
  }

  private static final List<Buff> BUFFS = List.of(
    // 1.6.0: no more Speed for airbenders
    new Buff(Element.AIR, PotionEffect.JUMP_BOOST, 3),
    new Buff(Element.WATER, PotionEffect.DOLPHINS_GRACE, 0)
  );

  private void hookEffects() {
    try {
      GameProvider.get().eventBus().subscribe(ElementChangeEvent.class, this::onElementChange);
    } catch (Exception e) {
      plugin.getLogger().warning("Could not watch element changes: " + e.getMessage());
    }
    Bukkit.getScheduler().runTaskTimer(plugin, this::tickEffects, 20L, 20L);
    for (Player player : Bukkit.getOnlinePlayers()) {
      grantBlueFire(player);
    }
  }

  // ---------------------------------------------------------------- blue fire for everyone (1.1.2)

  private final Map<UUID, PermissionAttachment> blueFire = new ConcurrentHashMap<>();

  @EventHandler(priority = EventPriority.MONITOR)
  public void onJoin(PlayerJoinEvent event) {
    grantBlueFire(event.getPlayer());
  }

  @EventHandler(priority = EventPriority.MONITOR)
  public void onQuit(PlayerQuitEvent event) {
    PermissionAttachment attachment = blueFire.remove(event.getPlayer().getUniqueId());
    if (attachment != null) {
      attachment.remove();
    }
  }

  private void grantBlueFire(Player player) {
    if (!plugin.getConfig().getBoolean("blue-fire-for-everyone", true)) {
      return;
    }
    PermissionAttachment attachment = blueFire.computeIfAbsent(player.getUniqueId(), id -> player.addAttachment(plugin));
    attachment.setPermission("bending.bluefire", true);
    plugin.refresh(player);
  }

  private void tickEffects() {
    if (!plugin.getConfig().getBoolean("permanent-element-effects", true)) {
      return;
    }
    for (Player player : Bukkit.getOnlinePlayers()) {
      User user = BendingBooksPlugin.user(player);
      if (user != null) {
        applyBuffs(user);
      }
    }
  }

  private void applyBuffs(User user) {
    // 1.6.0: take back the endless Speed III airbenders used to get (potions with a timer are left alone)
    Potion speed = user.potion(PotionEffect.SPEED);
    if (speed != null && speed.duration() == -1) {
      user.removePotion(PotionEffect.SPEED);
    }
    for (Buff buff : BUFFS) {
      Potion current = user.potion(buff.effect());
      if (user.hasElement(buff.element())) {
        if (current == null || current.duration() != -1 || current.amplifier() < buff.amplifier()) {
          if (current != null) {
            user.removePotion(buff.effect());
          }
          user.addPotion(Potion.builder(buff.effect()).duration(-1).amplifier(buff.amplifier())
            .ambient(true).particles(false).icon(true).build());
        }
      } else if (current != null && current.duration() == -1) {
        user.removePotion(buff.effect());
      }
    }
  }

  private void onElementChange(ElementChangeEvent event) {
    User user = event.user();
    Set<Element> before = EnumSet.noneOf(Element.class);
    before.addAll(user.elements());
    Bukkit.getScheduler().runTask(plugin, () -> {
      Set<Element> now = EnumSet.noneOf(Element.class);
      now.addAll(user.elements());
      if (before.equals(now)) {
        return;
      }
      if (!before.isEmpty() && plugin.getConfig().getBoolean("clear-effects-on-switch", true)) {
        for (Potion potion : new ArrayList<>(user.activePotions())) {
          user.removePotion(potion.effect());
        }
      }
      if (plugin.getConfig().getBoolean("permanent-element-effects", true)) {
        applyBuffs(user);
      }
    });
  }

  // ---------------------------------------------------------------- loot

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onLoot(LootGenerateEvent event) {
    if (event.isPlugin() || plugin.pool() == null || plugin.progression() == null) {
      return;
    }
    if (!(event.getEntity() instanceof Player player)) {
      return;
    }
    User user = BendingBooksPlugin.user(player);
    Element element = user == null ? null : BendingBooksPlugin.elementOf(user);
    if (element == null) {
      return;
    }
    UUID uuid = player.getUniqueId();
    Set<String> given = offered(uuid);
    Set<String> held = new HashSet<>();
    collect(player.getInventory(), held);
    collect(player.getEnderChest(), held);

    List<ItemStack> loot = event.getLoot();
    boolean hasBook = false;
    Set<String> inThisChest = new HashSet<>();
    for (int i = 0; i < loot.size(); i++) {
      String key = bookKey(loot.get(i));
      if (key == null) {
        continue;
      }
      AbilityDescription desc = byKey(key);
      boolean dupe = desc == null || given.contains(key) || plugin.knows(uuid, desc) || inThisChest.contains(key);
      if (dupe) {
        AbilityDescription replacement = pick(uuid, element, given, held, inThisChest);
        if (replacement == null) {
          loot.remove(i--);
          continue;
        }
        loot.set(i, plugin.createBook(replacement));
        key = replacement.key().asString();
      }
      inThisChest.add(key);
      hasBook = true;
    }
    if (!hasBook && plugin.getConfig().getBoolean("guaranteed-book", true)) {
      AbilityDescription extra = pick(uuid, element, given, held, inThisChest);
      if (extra != null) {
        loot.add(plugin.createBook(extra));
        inThisChest.add(extra.key().asString());
      }
    }
    if (!inThisChest.isEmpty()) {
      given.addAll(inThisChest);
      save(uuid);
    }
  }

  private AbilityDescription pick(UUID uuid, Element element, Set<String> given, Set<String> held, Set<String> chest) {
    return pick(uuid, element, given, held, chest, 99);
  }

  private AbilityDescription pick(UUID uuid, Element element, Set<String> given, Set<String> held, Set<String> chest, int maxTier) {
    int level = Math.min(plugin.level(uuid, element), maxTier);
    boolean needParts = plugin.getConfig().getBoolean("combos-need-parts", true);
    List<AbilityDescription> options = new ArrayList<>();
    for (AbilityDescription desc : plugin.pool().learnable(element)) {
      String key = desc.key().asString();
      if (plugin.knows(uuid, desc) || given.contains(key) || held.contains(key) || chest.contains(key)) {
        continue;
      }
      if (plugin.progression().tierOf(desc) > level) {
        continue;
      }
      if (needParts && !partsKnown(uuid, desc)) {
        continue;
      }
      options.add(desc);
    }
    return options.isEmpty() ? null : options.get(ThreadLocalRandom.current().nextInt(options.size()));
  }

  private boolean partsKnown(UUID uuid, AbilityDescription desc) {
    if (desc instanceof AbilityDescription.Sequence sequence) {
      for (SequenceStep step : sequence.steps()) {
        if (!plugin.knows(uuid, step.ability())) {
          return false;
        }
      }
    }
    return true;
  }

  private void collect(Inventory inventory, Set<String> out) {
    if (inventory == null) {
      return;
    }
    for (ItemStack item : inventory.getContents()) {
      String key = bookKey(item);
      if (key != null) {
        out.add(key);
      }
    }
  }

  private String bookKey(ItemStack item) {
    if (item == null || item.getType() != Material.BOOK || !item.hasItemMeta()) {
      return null;
    }
    ItemMeta meta = item.getItemMeta();
    return meta.getPersistentDataContainer().get(bookKey, PersistentDataType.STRING);
  }

  private static AbilityDescription byKey(String key) {
    for (AbilityDescription desc : me.moros.bending.api.registry.Registries.ABILITIES) {
      if (desc.key().asString().equals(key)) {
        return desc;
      }
    }
    return null;
  }

  // ---------------------------------------------------------------- air fall damage

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onFall(EntityDamageEvent event) {
    if (event.getCause() != EntityDamageEvent.DamageCause.FALL) {
      return;
    }
    if (!(event.getEntity() instanceof Player player)) {
      return;
    }
    if (!plugin.getConfig().getBoolean("air-no-fall-damage", true)) {
      return;
    }
    User user = BendingBooksPlugin.user(player);
    if (user != null && user.hasElement(Element.AIR)) {
      event.setCancelled(true);
    }
  }

  // ---------------------------------------------------------------- hooks patched into the original classes

  /** Start of lambda in onElementChange: only greet once per tick. */
  public static boolean firstThisTick(Player player) {
    DupeGuard g = instance;
    if (g == null || player == null) {
      return true;
    }
    if (!g.welcomedThisTick.add(player.getUniqueId())) {
      return false;
    }
    UUID id = player.getUniqueId();
    Bukkit.getScheduler().runTask(g.plugin, () -> g.welcomedThisTick.remove(id));
    return true;
  }

  /** Start of PlayerData.clear: player reset. */
  /**
   * 1.2.0: a new book for this player's element, at most maxTier, never one they were offered before.
   * Marks it as offered. Returns null when there's nothing new left for them.
   */
  public static ItemStack grantBook(Player player, int maxTier) {
    DupeGuard g = instance;
    if (g == null || g.plugin.pool() == null || g.plugin.progression() == null) {
      return null;
    }
    User user = BendingBooksPlugin.user(player);
    Element element = user == null ? null : BendingBooksPlugin.elementOf(user);
    if (element == null) {
      return null;
    }
    UUID uuid = player.getUniqueId();
    Set<String> given = g.offered(uuid);
    Set<String> held = new HashSet<>();
    g.collect(player.getInventory(), held);
    g.collect(player.getEnderChest(), held);
    AbilityDescription desc = g.pick(uuid, element, given, held, new HashSet<>(), maxTier);
    if (desc == null) {
      return null;
    }
    given.add(desc.key().asString());
    g.save(uuid);
    return g.plugin.createBook(desc);
  }

  /** The ability key of a bending book item ("bending:fireblast"), or null if it isn't one. */
  static String bookKeyOf(ItemStack item) {
    DupeGuard g = instance;
    return g == null ? null : g.bookKey(item);
  }

  static BendingBooksPlugin plugin() {
    return instance == null ? null : instance.plugin;
  }

  public static void clearOffered(UUID uuid) {
    DupeGuard g = instance;
    if (g != null) {
      g.offered(uuid).clear();
      g.save(uuid);
    }
  }

  /** Start of PlayerData.forget: player switched element. */
  public static void forgetOffered(UUID uuid, Predicate<String> filter) {
    DupeGuard g = instance;
    if (g != null && g.offered(uuid).removeIf(filter)) {
      g.save(uuid);
    }
  }

  // ---------------------------------------------------------------- storage

  private Set<String> offered(UUID uuid) {
    return offered.computeIfAbsent(uuid, this::load);
  }

  private Set<String> load(UUID uuid) {
    Set<String> set = ConcurrentHashMap.newKeySet();
    File file = new File(folder, uuid + ".txt");
    if (file.isFile()) {
      try {
        for (String line : Files.readAllLines(file.toPath(), StandardCharsets.UTF_8)) {
          if (!line.isBlank()) {
            set.add(line.trim());
          }
        }
      } catch (IOException e) {
        plugin.getLogger().warning("Could not read " + file.getName() + ": " + e.getMessage());
      }
    }
    return set;
  }

  private void save(UUID uuid) {
    Set<String> set = offered.get(uuid);
    if (set == null) {
      return;
    }
    File file = new File(folder, uuid + ".txt");
    try {
      Files.write(file.toPath(), new ArrayList<>(new LinkedHashSet<>(set)), StandardCharsets.UTF_8);
    } catch (IOException e) {
      plugin.getLogger().warning("Could not save " + file.getName() + ": " + e.getMessage());
    }
  }
}
