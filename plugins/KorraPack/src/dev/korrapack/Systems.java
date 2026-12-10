package dev.korrapack;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.event.AbilityActivationEvent;
import me.moros.bending.api.event.BendingDamageEvent;
import me.moros.bending.api.event.Cancellable;
import me.moros.bending.api.event.CooldownChangeEvent;
import me.moros.bending.api.event.EventBus;
import me.moros.bending.api.game.Game;
import me.moros.bending.api.platform.item.Item;
import me.moros.bending.api.platform.item.ItemSnapshot;
import me.moros.bending.api.platform.item.PlayerInventory;
import me.moros.bending.api.platform.particle.Particle;
import me.moros.bending.api.registry.Registries;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.Tasker;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Server-wide bending rules:
 * - Movement moves: 5 second cooldown. Everything else: no cooldown, but costs stamina.
 * - Stamina meter (action bar). Bigger and faster with mastery.
 * - Damage scales with BendingBooks mastery (Novice 1x, Adept 1.25x, Expert 1.5x, Master 2x).
 * - Sozin's Comet: every Saturday 8-10pm Pacific, fire damage x3.
 * - Hotbar slot 9 flips between two pages of binds for slots 1-8.
 * - Holding a blaze rod (MagicAbilities wand) turns bending off.
 * - FireJet burns with orange flames on top of the blue.
 */
final class Systems {
  private static final Logger LOG = Logger.getLogger("KorraPack");

  static final Set<String> MOVEMENT = Set.of(
    "airspout", "airscooter", "airwheel", "airblast", "glider",
    "waterspout", "waterwave", "iceslide",
    "catapult", "earthsurf", "earthtunnel", "earthspout",
    "firejet", "jetblast", "jetblaze"
  );
  static final long MOVEMENT_COOLDOWN = 5000;

  // ---- stamina tuning
  static final double BASE_MAX = 120;
  static final double MAX_PER_LEVEL = 12;
  static final double REGEN_PER_SEC = 20;
  static final long REGEN_DELAY_MS = 750;
  static final double[] TIER_COST = {0, 5, 10, 16, 26};
  /** Bending hits on monsters do this much more than on players (PvP stays as it was). */
  static final double PVE_MULT = 1.75;

  private static final ZoneId COMET_ZONE = ZoneId.of("America/Los_Angeles");

  static Systems instance;

  private final Game game;
  private final Map<UUID, Stamina> stamina = new ConcurrentHashMap<>();
  private boolean allowCooldown;
  private boolean comet;
  private int ticks;

  Systems(Game game) {
    this.game = game;
    instance = this;
  }

  void start() {
    EventBus bus = game.eventBus();
    bus.subscribe(CooldownChangeEvent.Add.class, this::onCooldown);
    bus.subscribe(AbilityActivationEvent.class, this::onActivate);
    bus.subscribe(BendingDamageEvent.class, this::onDamage);
    Tasker.sync().repeat(this::tick, 1);
  }

  // ======================================================================= cooldowns

  private void onCooldown(CooldownChangeEvent.Add event) {
    if (allowCooldown || !(event instanceof Cancellable c)) {
      return;
    }
    String name = event.ability().key().value();
    if (!MOVEMENT.contains(name)) {
      c.cancelled(true);
    } else {
      // Momentum enchant: -0.5s per level, up to -1.5s
      long want = MOVEMENT_COOLDOWN - 500L * Math.min(3, Books.ench(event.user().uuid(), "momentum"));
      if (event.duration() != want) {
        c.cancelled(true);
        forceCooldown(event.user(), event.ability(), want);
      }
    }
  }

  /** Puts a move on cooldown past the no-cooldown rule (right-click modes of movement moves). */
  void cooldown(User user, AbilityDescription desc, long ms) {
    forceCooldown(user, desc, ms);
  }

  private void forceCooldown(User user, AbilityDescription desc, long ms) {
    allowCooldown = true;
    try {
      user.addCooldown(desc, ms);
    } finally {
      allowCooldown = false;
    }
  }

  // ======================================================================= stamina

  static final class Stamina {
    double value = -1;
    double max = BASE_MAX;
    long lastSpend;
    int shownTicks;
  }

  Stamina stamina(User user) {
    Stamina s = stamina.computeIfAbsent(user.uuid(), k -> new Stamina());
    if (s.value < 0) {
      s.value = s.max;
    }
    return s;
  }

  /** Tries to spend stamina for passives. Returns false (and spends nothing) if not enough. */
  boolean spend(User user, double amount) {
    Stamina s = stamina(user);
    if (s.value < amount) {
      return false;
    }
    s.value -= amount;
    s.lastSpend = System.currentTimeMillis();
    s.shownTicks = 40;
    return true;
  }

  /** Flow enchant: -7% stamina cost and drain per level (max -42%). */
  static double flow(User user) {
    return 1 - 0.07 * Math.min(6, Books.ench(user.uuid(), "flow"));
  }

  double cost(AbilityDescription desc) {
    int tier = Books.tier(desc);
    return TIER_COST[Math.max(1, Math.min(4, tier))];
  }

  private void onActivate(AbilityActivationEvent event) {
    AbilityDescription desc = event.ability();
    if (desc == null || MOVEMENT.contains(desc.key().value())) {
      return;
    }
    User user = event.user();
    if (Bukkit.getPlayer(user.uuid()) == null) {
      return; // bending mobs don't use stamina
    }
    Stamina s = stamina(user);
    s.value = Math.max(0, s.value - cost(desc) * flow(user));
    s.lastSpend = System.currentTimeMillis();
    s.shownTicks = 40;
  }

  private void tickStamina(User user) {
    Stamina s = stamina(user);
    int level = Books.highestLevel(user);
    s.max = BASE_MAX + MAX_PER_LEVEL * (level - 1) + 15 * Books.ench(user.uuid(), "endurance");
    double regen = REGEN_PER_SEC * (1 + 0.05 * (level - 1)) * (1 + 0.12 * Books.ench(user.uuid(), "second_wind")) / 20.0;
    if (System.currentTimeMillis() - s.lastSpend > REGEN_DELAY_MS && s.value < s.max) {
      s.value = Math.min(s.max, s.value + regen);
      s.shownTicks = Math.max(s.shownTicks, 20);
    }
    s.value = Math.min(s.value, s.max);
    // Lock moves you can't afford by putting them on a short cooldown until you can.
    if (ticks % 2 == 0) {
      for (int slot = 1; slot <= 9; slot++) {
        AbilityDescription desc = user.boundAbility(slot);
        if (desc == null || MOVEMENT.contains(desc.key().value()) || user.onCooldown(desc)) {
          continue;
        }
        double need = cost(desc) * flow(user) - s.value;
        if (need > 0) {
          long ms = (long) (need / (regen * 20) * 1000) + REGEN_DELAY_MS;
          forceCooldown(user, desc, Math.max(250, ms));
        }
      }
    }
    if (s.shownTicks > 0) {
      s.shownTicks--;
      if (ticks % 4 == 0) {
        showBar(user, s);
      }
    }
  }

  private static String cap(String s) {
    return s.charAt(0) + s.substring(1).toLowerCase(java.util.Locale.ROOT);
  }

  private void showBar(User user, Stamina s) {
    int bars = (int) Math.round(20 * s.value / s.max);
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < 20; i++) {
      sb.append(i < bars ? '|' : '.');
    }
    NamedTextColor color = s.value < s.max * 0.25 ? NamedTextColor.RED : NamedTextColor.YELLOW;
    Element main = first(user.elements());
    String lvl = main == null ? "" : cap(main.name()) + " Lv" + Books.level(user.uuid(), main)
      + (Books.level(user.uuid(), main) >= 10 ? " MAX  " : " (" + (int) (Books.progress(user.uuid(), main) * 100) + "%)  ");
    String label = lvl + (comet ? "Stamina [Comet x3] " : "Stamina ");
    user.sendActionBar(Component.text(label + sb + "  " + (int) s.value + "/" + (int) s.max, color));
  }

  // ======================================================================= damage: mastery + comet

  private void onDamage(BendingDamageEvent event) {
    User user = event.user();
    AbilityDescription ability = event.ability();
    if (user == null || ability == null) {
      return;
    }
    double mult = 1;
    Element element = first(ability.elements());
    if (element != null) {
      int level = Books.level(user.uuid(), element);
      mult *= 1 + 0.1 * (level - 1); // level 10 = 1.9x
      String ench = switch (element) {
        case FIRE -> "blazing";
        case WATER -> "tidal";
        case EARTH -> "seismic";
        case AIR -> "gale";
      };
      mult *= 1 + 0.08 * Books.ench(user.uuid(), ench) + 0.10 * Books.ench(user.uuid(), "avatars_echo");
      if (comet && element == Element.FIRE) {
        mult *= 3;
      }
    }
    if (event.target() != null && Bukkit.getPlayer(event.target().uuid()) == null && Bukkit.getPlayer(user.uuid()) != null) {
      mult *= PVE_MULT; // players bending monsters
    }
    AltModes alt = AltModes.instance;
    if (alt != null) {
      mult *= alt.chargeMult(user, ability); // right-click charge (guard is applied on the Bukkit damage event)
    }
    if (mult != 1) {
      event.damage(event.damage() * mult);
    }
  }

  private static Element first(Iterable<Element> elements) {
    for (Element e : elements) {
      return e;
    }
    return null;
  }

  boolean cometActive() {
    return comet;
  }

  private void tickComet() {
    ZonedDateTime now = ZonedDateTime.now(COMET_ZONE);
    boolean active = now.getDayOfWeek() == DayOfWeek.SATURDAY && now.getHour() >= 20 && now.getHour() < 22;
    if (active != comet) {
      comet = active;
      Component msg = active
        ? Component.text("☄ Sozin's Comet has arrived! Firebending is 3x stronger until 10pm.", NamedTextColor.RED)
        : Component.text("☄ Sozin's Comet has passed. Firebending is back to normal.", NamedTextColor.GOLD);
      Registries.BENDERS.players().forEach(u -> u.sendMessage(msg));
      LOG.info(active ? "Sozin's Comet started." : "Sozin's Comet ended.");
    }
  }

  // ======================================================================= holding drains stamina

  /** Stamina per second while an ability is active, by book tier. */
  static final double[] TIER_DRAIN = {0, 2, 3, 5, 7};

  private void tickDrain(User user) {
    double perTick = 0;
    List<me.moros.bending.api.ability.Ability> active = new ArrayList<>();
    for (me.moros.bending.api.ability.Ability a : (Iterable<me.moros.bending.api.ability.Ability>) K.manager(user).userInstances(user)::iterator) {
      AbilityDescription d = a.description();
      if (MOVEMENT.contains(d.key().value()) || d.isActivatedBy(me.moros.bending.api.ability.Activation.PASSIVE)) {
        continue;
      }
      active.add(a);
      perTick += TIER_DRAIN[Math.max(1, Math.min(4, Books.tier(d)))] / 20.0 * flow(user);
    }
    if (active.isEmpty()) {
      return;
    }
    Stamina s = stamina(user);
    s.value -= perTick;
    s.lastSpend = System.currentTimeMillis();
    s.shownTicks = Math.max(s.shownTicks, 10);
    if (s.value <= 0) {
      s.value = 0;
      K.manager(user).destroyUserInstances(user, a -> active.contains(a));
      user.sendActionBar(Component.text("Out of stamina!", NamedTextColor.RED));
      s.shownTicks = 0;
    }
  }

  // ======================================================================= water sources

  /** Bending water moves that pick a source with sneak, and how far they reach. */
  static final Map<String, Double> SNEAK_SOURCES = Map.of("watermanipulation", 12.0, "icecrawl", 12.0, "icewall", 12.0);
  /** Bending water moves that pick a source with left click, and how far they reach. */
  static final Map<String, Double> CLICK_SOURCES = Map.of("torrent", 16.0, "octopusform", 16.0, "waterring", 16.0);

  private final Map<UUID, Boolean> wasSneaking = new ConcurrentHashMap<>();

  /** Sneak pressed with a sneak-sourced water move. */
  private void tickBottles(User user) {
    boolean sneaking = user.sneaking();
    Boolean before = wasSneaking.put(user.uuid(), sneaking);
    if (!sneaking || Boolean.TRUE.equals(before)) {
      return;
    }
    AbilityDescription selected = user.selectedAbility();
    if (selected != null && SNEAK_SOURCES.containsKey(selected.key().value())) {
      source(user, selected, SNEAK_SOURCES.get(selected.key().value()), me.moros.bending.api.ability.Activation.SNEAK);
    }
  }

  /** Left click (from AltModes, a tick later) with a click-sourced water move. */
  void clickSource(User user) {
    AbilityDescription selected = user.selectedAbility();
    if (selected != null && CLICK_SOURCES.containsKey(selected.key().value())) {
      source(user, selected, CLICK_SOURCES.get(selected.key().value()), me.moros.bending.api.ability.Activation.ATTACK);
    }
  }

  /**
   * No need to look at the water: if there's bendable water within the move's range, it flows to you and the move starts.
   * No water in range: a water bottle is poured instead. Neither: "No water nearby".
   */
  private void source(User user, AbilityDescription selected, double range, me.moros.bending.api.ability.Activation how) {
    if (!user.hasElement(Element.WATER) || !user.canBend(selected) || holdingWand(user)) {
      return;
    }
    if (!K.manager(user).userInstances(user).noneMatch(a -> a.description().equals(selected))) {
      return; // the move already started (real source in sight, or it's the second click)
    }
    if (user.inWater() || user.find(range, me.moros.bending.api.util.material.WaterMaterials::isWaterOrIceBendable) != null) {
      return; // water in sight: Bending handles it
    }
    String key = selected.key().value();
    boolean ground = key.equals("icecrawl") || key.equals("icewall");
    me.moros.bending.api.platform.block.Block src = Water.pull(user, range, ground);
    if (src == null) {
      src = Bottles.conjure(user, ground);
    }
    if (src == null) {
      Water.noWater(user);
      return;
    }
    if (selected.isActivatedBy(how)) {
      user.game().activationController().activateAbility(user, how, selected);
      if (key.equals("watermanipulation") && how == me.moros.bending.api.ability.Activation.SNEAK) {
        // pulled water doesn't wait to be thrown: next tick it fires straight at what you're aiming at
        Plugin bending = Bukkit.getPluginManager().getPlugin("Bending");
        if (bending != null) {
          Bukkit.getScheduler().runTask(bending, () -> {
            if (user.valid() && selected.equals(user.selectedAbility())) {
              user.game().activationController().activateAbility(user, me.moros.bending.api.ability.Activation.ATTACK, selected);
            }
          });
        }
      }
    }
  }

  // ======================================================================= wand + firejet visuals

  static boolean holdingWand(User user) {
    if (!(user.inventory() instanceof PlayerInventory)) {
      return false;
    }
    ItemSnapshot item = user.inventory().itemInMainHand();
    return item != null && !item.isEmpty() && item.type() == Item.BLAZE_ROD;
  }

  private void tickWand(User user) {
    if (!holdingWand(user)) {
      return;
    }
    AbilityDescription selected = user.selectedAbility();
    if (selected != null && !user.onCooldown(selected)) {
      forceCooldown(user, selected, 300);
    }
  }

  private void tickFireJet(User user) {
    if (!user.hasElement(Element.FIRE)) {
      return;
    }
    boolean jetting = K.manager(user).userInstances(user)
      .anyMatch(a -> "firejet".equals(a.description().key().value()));
    if (jetting) {
      Particle.FLAME.builder(user.location()).count(5).offset(0.3).spawn(user.world());
    }
  }

  // ======================================================================= main tick

  private void tick() {
    ticks++;
    try {
      if (ticks % 20 == 0) {
        tickComet();
      }
      Registries.BENDERS.players().forEach(user -> {
        try {
          tickStamina(user);
          tickDrain(user);
          tickBottles(user);
          tickWand(user);
          tickFireJet(user);
        } catch (Exception e) {
          if (ticks % 600 == 0) {
            LOG.warning("KorraPack tick error for " + user.uuid() + ": " + e);
          }
        }
      });
    } catch (Exception e) {
      if (ticks % 600 == 0) {
        LOG.warning("KorraPack tick error: " + e);
      }
    }
  }

  // ======================================================================= BendingBooks link (reflection)

  /** Reads mastery levels and book tiers from BendingBooks. Falls back to Novice / tier 2 if it's missing. */
  static final class Books {
    private static Object plugin;
    private static Method level;
    private static Method progress;
    private static Method progression;
    private static Method tierOf;
    private static boolean failed;
    private static final Map<String, int[]> levelCache = new HashMap<>();

    private static boolean link() {
      if (plugin != null) {
        return true;
      }
      if (failed) {
        return false;
      }
      try {
        Plugin p = Bukkit.getPluginManager().getPlugin("BendingBooks");
        if (p == null) {
          return false;
        }
        // 2.1: element levels 1-10 live in BendingBooks' Frontier.
        Class<?> frontier = p.getClass().getClassLoader().loadClass("dev.bendingbooks.Frontier");
        level = frontier.getMethod("level", UUID.class, Element.class);
        progress = frontier.getMethod("progress", UUID.class, Element.class);
        progression = p.getClass().getDeclaredMethod("progression");
        progression.setAccessible(true);
        plugin = p;
        return true;
      } catch (Throwable t) {
        failed = true;
        LOG.warning("KorraPack: couldn't link BendingBooks (mastery and costs use defaults): " + t);
        return false;
      }
    }

    static int level(UUID uuid, Element element) {
      if (!link()) {
        return 1;
      }
      String key = uuid + ":" + element.name();
      int now = (int) (System.currentTimeMillis() / 1000);
      int[] cached = levelCache.get(key);
      if (cached != null && cached[1] == now) {
        return cached[0];
      }
      int value = 1;
      try {
        value = Math.max(1, (int) level.invoke(null, uuid, element));
      } catch (Throwable ignored) {
      }
      levelCache.put(key, new int[]{value, now});
      return value;
    }

    static double progress(UUID uuid, Element element) {
      if (!link()) {
        return 0;
      }
      try {
        return (double) progress.invoke(null, uuid, element);
      } catch (Throwable t) {
        return 0;
      }
    }

    private static Method oneHitMethod;
    private static boolean oneHitFailed;

    /** BendingBooks 1.5.7: safe zone monsters die to any hit, even ones that do no damage (Air Blast). */
    static boolean oneHit(UUID entity) {
      if (oneHitFailed || !link()) {
        return false;
      }
      try {
        if (oneHitMethod == null) {
          oneHitMethod = plugin.getClass().getClassLoader().loadClass("dev.bendingbooks.Frontier").getMethod("oneHitTarget", UUID.class);
        }
        return (boolean) oneHitMethod.invoke(null, entity);
      } catch (Throwable t) {
        oneHitFailed = true;
        return false;
      }
    }

    private static Method enchMethod;
    private static boolean enchFailed;
    private static final Map<String, int[]> enchCache = new ConcurrentHashMap<>();

    /** Total level of a bending enchant the player is wearing/holding (BendingBooks 1.3). */
    static int ench(UUID uuid, String id) {
      String key = uuid + ":" + id;
      int now = (int) (System.currentTimeMillis() / 1000);
      int[] cached = enchCache.get(key);
      if (cached != null && cached[1] == now) {
        return cached[0];
      }
      int value = 0;
      if (!enchFailed && link()) {
        try {
          if (enchMethod == null) {
            enchMethod = plugin.getClass().getClassLoader().loadClass("dev.bendingbooks.Enchants").getMethod("levelOf", UUID.class, String.class);
          }
          value = (int) enchMethod.invoke(null, uuid, id);
        } catch (Throwable t) {
          enchFailed = true;
        }
      }
      enchCache.put(key, new int[]{value, now});
      return value;
    }

    static int highestLevel(User user) {
      int best = 1;
      for (Element e : user.elements()) {
        best = Math.max(best, level(user.uuid(), e));
      }
      return best;
    }

    static int tier(AbilityDescription desc) {
      if (!link()) {
        return 2;
      }
      try {
        Object prog = progression.invoke(plugin);
        if (prog == null) {
          return 2;
        }
        if (tierOf == null) {
          tierOf = prog.getClass().getDeclaredMethod("tierOf", AbilityDescription.class);
          tierOf.setAccessible(true);
        }
        return (int) tierOf.invoke(prog, desc);
      } catch (Throwable t) {
        return 2;
      }
    }
  }
}
