package dev.korrapack;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.Activation;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.block.BlockType;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.entity.EntityProperties;
import me.moros.bending.api.platform.entity.LivingEntity;
import me.moros.bending.api.platform.particle.Particle;
import me.moros.bending.api.platform.particle.ParticleBuilder;
import me.moros.bending.api.platform.potion.PotionEffect;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.platform.world.World;
import me.moros.bending.api.registry.Registries;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.temporal.TempLight;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.BendingEffect;
import me.moros.bending.api.util.Tasker;
import me.moros.bending.api.util.material.EarthMaterials;
import me.moros.bending.paper.platform.PlatformAdapter;
import me.moros.math.Vector3d;
import org.bukkit.Bukkit;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.plugin.Plugin;

/**
 * KorraPack 2.3: every bending move has a second mode on right-click (empty hand, aimed at a block or a mob).
 * It's just a second ability on the same slot: costs stamina like the move (movement moves use their cooldown), no extra cooldown.
 * Also: left-clicking a water move that needs a source pulls water to you (see Systems.clickSource).
 */
final class AltModes implements Listener {
  private static final Logger LOG = Logger.getLogger("KorraPack");

  enum Kind {
    CHARGE(1.0), GUARD(0.8), STRIKE(0.8), PULSE(1.2), DASH(1.0), PULL(0.8), HEAL(1.0), RAISE(0.6), SINK(0.8), FREEZE(0.6),
    HEAT(0.4), LIGHT(0.2);

    final double costMult;

    Kind(double costMult) {
      this.costMult = costMult;
    }
  }

  /** Ability key (lowercase) to its second mode. Anything not listed charges. */
  static final Map<String, Kind> MAP = new HashMap<>();
  /** Lavabending moves: strikes burn and knock up. */
  private static final Set<String> LAVA = Set.of("lavadisk", "lavaflux", "lavaflow", "lavasurge");
  /** Bending already uses right-click on these to switch modes (push/pull, heat/cool, self/others...). They keep it. */
  static final Set<String> BENDING_MODES = Set.of("airblast", "airburst", "tornado", "eartharmor", "earthline", "earthshot",
    "heatcontrol", "bloodbending", "healingwaters");

  static {
    // air
    put(Kind.STRIKE, "airblade", "suffocate");
    put(Kind.GUARD, "airsphere");
    put(Kind.PULSE, "airbreath", "airshield", "galeharvest");
    put(Kind.CHARGE, "airpunch", "airswipe");
    put(Kind.DASH, "airscooter", "airspout", "aircushion", "glider");
    put(Kind.PULL, "airsuction");
    // water
    put(Kind.PULL, "waterarms");
    put(Kind.FREEZE, "frostbreath", "icecrawl", "icewall", "phasechange");
    put(Kind.HEAL, "healingrain", "purify");
    put(Kind.STRIKE, "icespike");
    put(Kind.GUARD, "octopusform", "waterring", "surge");
    put(Kind.CHARGE, "torrent", "watermanipulation", "iceblast");
    put(Kind.PULSE, "waterbubble", "tidalwave");
    put(Kind.DASH, "waterspout", "waterwave", "iceslide");
    // earth
    put(Kind.PULSE, "bulwark", "shockwave", "earthquake", "ripple", "tremorsense");
    put(Kind.DASH, "catapult", "earthsurf", "earthspout");
    put(Kind.SINK, "collapse", "earthtunnel", "sinkhole");
    put(Kind.GUARD, "earthdome");
    put(Kind.CHARGE, "earthblast", "lavasurge");
    put(Kind.PULL, "earthglove", "metalcable", "earthgrab", "metalclips", "extraction");
    put(Kind.STRIKE, "earthsmash", "lavadisk", "lavaflux", "lavaflow");
    put(Kind.RAISE, "raiseearth", "earthbridge");
    // fire
    put(Kind.PULSE, "blaze", "fireburst", "fireshield", "inferno");
    put(Kind.STRIKE, "combustion", "firebreath", "lightning");
    put(Kind.CHARGE, "fireblast", "flamerush", "cometstrike", "firemanipulation");
    put(Kind.DASH, "firejet");
    put(Kind.GUARD, "firewall");
    put(Kind.HEAT, "forge");
    put(Kind.PULL, "firewhip");
    put(Kind.HEAL, "hearth");
    put(Kind.LIGHT, "illumination");
  }

  private static void put(Kind kind, String... names) {
    for (String n : names) {
      MAP.put(n, kind);
    }
  }

  static AltModes instance;

  private record Charge(String ability, long until, long firstHit) {
  }

  /** Holding right-click on a block repeats the click; this only stops one press from casting several times. */
  private final Map<UUID, Long> lastCast = new ConcurrentHashMap<>();
  private Plugin bending;
  private final Map<UUID, Charge> charges = new ConcurrentHashMap<>();
  private final Map<UUID, Long> guards = new ConcurrentHashMap<>();
  private final Map<UUID, Element> guardElement = new ConcurrentHashMap<>();
  private final Map<UUID, Long> noFall = new ConcurrentHashMap<>();
  private int ticks;

  static void install() {
    try {
      Plugin bending = Bukkit.getPluginManager().getPlugin("Bending");
      if (bending == null) {
        LOG.warning("Right-click modes: Bending plugin not found, skipping.");
        return;
      }
      instance = new AltModes();
      instance.bending = bending;
      Bukkit.getPluginManager().registerEvents(instance, bending);
      Tasker.sync().repeat(instance::tick, 1);
    } catch (Throwable t) {
      LOG.warning("Right-click modes could not start: " + t);
    }
  }

  static Kind kindOf(AbilityDescription desc) {
    return MAP.getOrDefault(desc.key().value().toLowerCase(java.util.Locale.ROOT), Kind.CHARGE);
  }

  // ======================================================================= input

  @EventHandler(priority = EventPriority.HIGH)
  public void onClickBlock(PlayerInteractEvent event) {
    if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND || event.getClickedBlock() == null) {
      return;
    }
    org.bukkit.entity.Player p = event.getPlayer();
    if (!emptyHand(p)) {
      return;
    }
    org.bukkit.block.Block clicked = event.getClickedBlock();
    if (clicked.getType().isInteractable() && !p.isSneaking()) {
      return; // doors, chests, levers, crafting tables work like normal (sneak to bend at them)
    }
    org.bukkit.block.BlockFace face = event.getBlockFace();
    if (fire(p, null, clicked, face == null ? 0 : face.getModX(), face == null ? 1 : face.getModY(), face == null ? 0 : face.getModZ())) {
      event.setCancelled(true);
    }
  }

  @EventHandler(priority = EventPriority.HIGH)
  public void onClickEntity(PlayerInteractEntityEvent event) {
    if (event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof org.bukkit.entity.LivingEntity target)) {
      return;
    }
    org.bukkit.entity.Player p = event.getPlayer();
    if (!emptyHand(p)) {
      return;
    }
    // villagers, horses, pets and armor stands keep their normal right-click
    boolean fair = target instanceof org.bukkit.entity.Enemy || target instanceof org.bukkit.entity.Player
      || target.getScoreboardTags().contains("frontier_mob") || target.getScoreboardTags().contains("frontier_boss");
    if (!fair) {
      return;
    }
    if (fire(p, target, null, 0, 1, 0)) {
      event.setCancelled(true);
    }
  }

  /** Left-click with a water move that needs a source and none in sight: Systems pulls nearby water next tick. */
  @EventHandler(priority = EventPriority.MONITOR)
  public void onLeftClick(PlayerInteractEvent event) {
    if (event.getAction() != Action.LEFT_CLICK_AIR && event.getAction() != Action.LEFT_CLICK_BLOCK) {
      return;
    }
    if (event.getHand() != null && event.getHand() != EquipmentSlot.HAND) {
      return;
    }
    java.util.UUID id = event.getPlayer().getUniqueId();
    Bukkit.getScheduler().runTask(bending, () -> {
      User user = Registries.BENDERS.get(id);
      if (user != null && Systems.instance != null) {
        Systems.instance.clickSource(user);
      }
    });
  }

  private static boolean emptyHand(org.bukkit.entity.Player p) {
    var hand = p.getInventory().getItemInMainHand();
    return hand == null || hand.getType().isAir();
  }

  /** Runs the selected move's second mode. True if the click was used (even if it failed for stamina). */
  private boolean fire(org.bukkit.entity.Player p, org.bukkit.entity.LivingEntity target, org.bukkit.block.Block clicked,
                       int fx, int fy, int fz) {
    User user = Registries.BENDERS.get(p.getUniqueId());
    if (user == null || !user.canBend()) {
      return false;
    }
    AbilityDescription desc = user.selectedAbility();
    if (desc == null || BENDING_MODES.contains(desc.key().value()) || desc.isActivatedBy(Activation.INTERACT) || desc.isActivatedBy(Activation.INTERACT_BLOCK)
      || desc.isActivatedBy(Activation.INTERACT_ENTITY) || desc.isActivatedBy(Activation.PASSIVE) || !user.canBend(desc)) {
      return false; // moves that already use right-click keep it
    }
    Kind kind = kindOf(desc);
    long now = System.currentTimeMillis();
    Systems sys = Systems.instance;
    boolean movement = Systems.MOVEMENT.contains(desc.key().value());
    Long last = lastCast.get(user.uuid());
    if (last != null && now - last < 300) {
      return true;
    }
    if (user.onCooldown(desc)) {
      return true; // movement cooldown, or locked for stamina like any other move
    }
    if (!movement && sys != null && !sys.spend(user, sys.cost(desc) * Systems.flow(user) * kind.costMult)) {
      return true;
    }
    lastCast.put(user.uuid(), now);
    Element el = element(desc);
    LivingEntity bt = target == null ? null : PlatformAdapter.fromBukkitEntity(target);
    Block block = clicked == null ? null : user.world().blockAt(clicked.getX(), clicked.getY(), clicked.getZ());
    boolean done;
    try {
      done = switch (kind) {
        case CHARGE -> charge(user, desc, el);
        case GUARD -> guard(user, el);
        case STRIKE -> strike(user, desc, el, bt, block, fx, fy, fz);
        case PULSE -> pulse(user, desc, el);
        case DASH -> dash(user, el);
        case PULL -> pull(user, desc, el, bt, block);
        case HEAL -> heal(user, el, p, target);
        case RAISE -> raise(user, block, bt);
        case SINK -> sink(user, block, bt);
        case FREEZE -> freeze(user, desc, bt, block);
        case HEAT -> heat(user, desc, bt, block, clicked);
        case LIGHT -> light(user, block, fx, fy, fz);
      };
    } catch (Throwable t) {
      LOG.warning("Right-click mode " + kind + " failed for " + desc.key().value() + ": " + t);
      done = false;
    }
    if (done && (kind == Kind.CHARGE || kind == Kind.GUARD)) {
      try {
        p.playSound(p.getLocation(), kind == Kind.CHARGE ? "frontier:bend.charge" : "frontier:bend.guard",
          org.bukkit.SoundCategory.PLAYERS, 0.6f, 0.95f + (float) Math.random() * 0.1f);
      } catch (Throwable ignored) {
        // sound is extra
      }
    }
    if (movement && done && sys != null) {
      long cd = Systems.MOVEMENT_COOLDOWN - 500L * Math.min(3, Systems.Books.ench(user.uuid(), "momentum"));
      sys.cooldown(user, desc, cd);
    }
    return true;
  }

  private static Element element(AbilityDescription desc) {
    for (Element e : desc.elements()) {
      return e;
    }
    return Element.AIR;
  }

  // ======================================================================= the modes

  private boolean charge(User user, AbilityDescription desc, Element el) {
    charges.put(user.uuid(), new Charge(desc.key().value(), System.currentTimeMillis() + 8000, 0));
    burst(user, el, user.location().add(0, 1, 0), 20, 0.6);
    sound(user, el, user.location());
    return true;
  }

  private boolean guard(User user, Element el) {
    guards.put(user.uuid(), System.currentTimeMillis() + 2500);
    guardElement.put(user.uuid(), el);
    sound(user, el, user.location());
    return true;
  }

  private boolean strike(User user, AbilityDescription desc, Element el, LivingEntity target, Block block, int fx, int fy, int fz) {
    Vector3d center;
    if (target != null) {
      center = target.location().add(0, 1, 0);
    } else if (block != null) {
      center = block.center().add(fx * 0.6, fy * 0.6, fz * 0.6);
    } else {
      return false;
    }
    World world = user.world();
    boolean lava = LAVA.contains(desc.key().value());
    for (Entity e : world.nearbyEntities(center, 2.5)) {
      if (!(e instanceof LivingEntity le) || e.uuid().equals(user.uuid()) || !fair(e)) {
        continue;
      }
      if (!le.damage(3, user, desc)) {
        continue;
      }
      effect(user, el, lava, le, center, 1.0);
    }
    burst(user, el, center, 24, 0.7);
    if (lava) {
      burst(user, Element.FIRE, center, 12, 0.6);
    }
    if (desc.key().value().equals("lightning")) {
      Particle.ELECTRIC_SPARK.builder(center).count(30).offset(0.6).spawn(world);
      SoundEffect.LIGHTNING.play(world, center);
    } else {
      sound(user, el, center);
    }
    return true;
  }

  private boolean pulse(User user, AbilityDescription desc, Element el) {
    World world = user.world();
    Vector3d me = user.location();
    boolean lava = LAVA.contains(desc.key().value());
    for (Entity e : world.nearbyEntities(me, 5)) {
      if (!(e instanceof LivingEntity le) || e.uuid().equals(user.uuid()) || !fair(e)) {
        continue;
      }
      if (!le.damage(2, user, desc)) {
        continue;
      }
      effect(user, el, lava, le, me, 1.2);
    }
    for (int r = 1; r <= 5; r += 2) {
      for (int i = 0; i < 12; i++) {
        double a = Math.PI * 2 * i / 12;
        burst(user, el, me.add(Math.cos(a) * r, 0.4, Math.sin(a) * r), 1, 0.05);
      }
    }
    sound(user, el, me);
    return true;
  }

  /** What a strike or pulse does on top of its damage. */
  private static void effect(User user, Element el, boolean lava, LivingEntity le, Vector3d from, double power) {
    Vector3d away = le.location().subtract(from).withY(0);
    away = away.lengthSq() < 1e-4 ? user.direction().withY(0) : away.normalize();
    double scale = isBig(le) ? 0.35 : 1.0;
    if (lava || el == Element.FIRE) {
      BendingEffect.FIRE_TICK.apply(user, le);
    }
    switch (el) {
      case AIR -> le.velocity(away.multiply(1.5 * power * scale).withY(0.35 * scale));
      case WATER -> {
        BendingEffect.FROST_TICK.apply(user, le);
        K.potion(le, PotionEffect.SLOWNESS, 60, 1);
        le.velocity(away.multiply(0.6 * power * scale).withY(0.2 * scale));
      }
      case EARTH -> le.velocity(away.multiply(0.5 * power * scale).withY(0.75 * scale));
      case FIRE -> le.velocity(away.multiply(0.8 * power * scale).withY(0.3 * scale));
    }
  }

  /** Monsters and players only: villagers, animals and pets are never caught in a second mode. */
  private static boolean fair(Entity e) {
    org.bukkit.entity.Entity b = PlatformAdapter.toBukkitEntity(e);
    if (b == null) {
      return false;
    }
    return b instanceof org.bukkit.entity.Enemy || b instanceof org.bukkit.entity.Player
      || b.getScoreboardTags().contains("frontier_mob") || b.getScoreboardTags().contains("frontier_boss");
  }

  private static boolean isBig(Entity e) {
    org.bukkit.entity.Entity b = PlatformAdapter.toBukkitEntity(e);
    return b != null && (b.getScoreboardTags().contains("frontier_boss") || b.getScoreboardTags().contains("frontier_keeper"));
  }

  private boolean dash(User user, Element el) {
    Vector3d dir = user.direction();
    Vector3d vel = dir.multiply(1.35);
    if (vel.y() < 0.3) {
      vel = vel.withY(0.3);
    }
    user.velocity(vel);
    user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
    noFall.put(user.uuid(), System.currentTimeMillis() + 3000);
    trails.put(user.uuid(), 10);
    trailElement.put(user.uuid(), el);
    sound(user, el, user.location());
    return true;
  }

  private final Map<UUID, Integer> trails = new ConcurrentHashMap<>();
  private final Map<UUID, Element> trailElement = new ConcurrentHashMap<>();

  private boolean pull(User user, AbilityDescription desc, Element el, LivingEntity target, Block block) {
    Vector3d me = user.location().add(0, 1, 0);
    if (target != null) {
      if (!target.damage(1, user, desc)) {
        return false;
      }
      Vector3d to = me.subtract(target.location());
      double dist = to.length();
      double scale = isBig(target) ? 0.3 : 1.0;
      target.velocity(to.normalize().multiply(Math.min(1.6, 0.4 + dist * 0.25) * scale).withY(0.3 * scale));
      line(user, el, me, target.location().add(0, 1, 0));
    } else if (block != null) {
      Vector3d to = block.center().subtract(user.location());
      double dist = to.length();
      user.velocity(to.normalize().multiply(Math.min(1.8, 0.5 + dist * 0.3)).add(0, 0.35, 0));
      user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
      noFall.put(user.uuid(), System.currentTimeMillis() + 3000);
      line(user, el, me, block.center());
    } else {
      return false;
    }
    sound(user, el, me);
    return true;
  }

  private boolean heal(User user, Element el, org.bukkit.entity.Player self, org.bukkit.entity.LivingEntity target) {
    org.bukkit.entity.Player who = target instanceof org.bukkit.entity.Player tp ? tp : self;
    int level = Systems.Books.level(user.uuid(), el);
    double amount = 3 + 0.4 * level;
    var max = who.getAttribute(org.bukkit.attribute.Attribute.MAX_HEALTH);
    double cap = max == null ? 20 : max.getValue();
    if (!who.isDead()) {
      who.setHealth(Math.min(cap, who.getHealth() + amount));
    }
    who.addPotionEffect(new org.bukkit.potion.PotionEffect(org.bukkit.potion.PotionEffectType.REGENERATION, 80, 0));
    who.removePotionEffect(org.bukkit.potion.PotionEffectType.POISON);
    who.removePotionEffect(org.bukkit.potion.PotionEffectType.WITHER);
    LivingEntity bw = PlatformAdapter.fromBukkitEntity(who);
    Vector3d at = bw.location().add(0, 1, 0);
    Particle.HEART.builder(at.add(0, 0.8, 0)).count(5).offset(0.4).spawn(user.world());
    burst(user, el, at, 12, 0.5);
    sound(user, el, at);
    return true;
  }

  private boolean raise(User user, Block block, LivingEntity target) {
    Block ground = block != null ? block : target == null ? null : target.block().offset(0, -1, 0);
    if (ground == null || !EarthMaterials.isEarthbendable(user, ground) || !user.canBuild(ground)) {
      return false;
    }
    BlockType type = ground.type();
    int height = 0;
    for (int i = 1; i <= 3; i++) {
      Block b = ground.offset(0, i, 0);
      if (!K.isOpen(b) || !user.canBuild(b)) {
        break;
      }
      TempBlock.builder(type).duration(10000).build(b);
      height = i;
    }
    for (Entity e : user.world().nearbyEntities(ground.center().add(0, 1, 0), 1.3)) {
      e.velocity(Vector3d.of(0, 0.45 + 0.2 * height, 0));
    }
    type.asBlockCrumbleParticle(ground.center().add(0, 1, 0)).count(20).offset(0.5).spawn(user.world());
    SoundEffect.EARTH.play(user.world(), ground.center());
    return height > 0;
  }

  private boolean sink(User user, Block block, LivingEntity target) {
    Block center = block != null ? block : target == null ? null : target.block().offset(0, -1, 0);
    if (center == null) {
      return false;
    }
    int opened = 0;
    for (int dx = -1; dx <= 1; dx++) {
      for (int dz = -1; dz <= 1; dz++) {
        for (int dy = 0; dy >= -1; dy--) {
          Block b = center.offset(dx, dy, dz);
          if (EarthMaterials.isEarthbendable(user, b) && user.canBuild(b)) {
            TempBlock.builder(BlockType.AIR).duration(8000).build(b);
            opened++;
          }
        }
      }
    }
    if (opened == 0) {
      return false;
    }
    BlockType.DIRT.asBlockCrumbleParticle(center.center()).count(25).offset(1).spawn(user.world());
    SoundEffect.EARTH.play(user.world(), center.center());
    return true;
  }

  private boolean freeze(User user, AbilityDescription desc, LivingEntity target, Block block) {
    if (target != null) {
      if (!target.damage(1, user, desc)) {
        return false;
      }
      BendingEffect.FROST_TICK.apply(user, target);
      K.potion(target, PotionEffect.SLOWNESS, 60, 2);
      Water.particles(user, BlockType.ICE, target.location().add(0, 1, 0), 10);
      SoundEffect.ICE.play(user.world(), target.location());
      return true;
    }
    if (block == null) {
      return false;
    }
    int frozen = 0;
    for (Block b : user.world().nearbyBlocks(block.center().add(0, 1, 0), 3, b -> b.type() == BlockType.WATER, 30)) {
      if (user.canBuild(b)) {
        TempBlock.builder(BlockType.ICE).duration(12000).build(b);
        frozen++;
      }
    }
    if (frozen == 0) {
      // no water: freeze the monsters around where you clicked instead
      for (Entity e : user.world().nearbyEntities(block.center(), 3)) {
        if (e instanceof LivingEntity le && !e.uuid().equals(user.uuid()) && fair(e) && le.damage(1, user, desc)) {
          BendingEffect.FROST_TICK.apply(user, le);
          K.potion(le, PotionEffect.SLOWNESS, 60, 1);
          frozen++;
        }
      }
    }
    Water.particles(user, BlockType.ICE, block.center().add(0, 1, 0), 12);
    SoundEffect.ICE.play(user.world(), block.center());
    return frozen > 0;
  }

  private boolean heat(User user, AbilityDescription desc, LivingEntity target, Block block, org.bukkit.block.Block clicked) {
    if (target != null) {
      if (!target.damage(1.5, user, desc)) {
        return false;
      }
      BendingEffect.FIRE_TICK.apply(user, target);
      ParticleBuilder.fire(user, target.location().add(0, 1, 0)).count(12).offset(0.4).spawn(user.world());
      SoundEffect.FIRE.play(user.world(), target.location());
      return true;
    }
    if (block == null) {
      return false;
    }
    org.bukkit.World bw = clicked == null ? null : clicked.getWorld();
    int changed = 0;
    if (bw != null) {
      for (Block b : user.world().nearbyBlocks(block.center(), 4)) {
        if (!user.canBuild(b)) {
          continue;
        }
        org.bukkit.block.Block bb = bw.getBlockAt(b.blockX(), b.blockY(), b.blockZ());
        String name = bb.getType().name();
        if (name.equals("FIRE") || name.equals("SOUL_FIRE") || name.equals("SNOW") || name.equals("POWDER_SNOW")) {
          bb.setType(org.bukkit.Material.AIR);
          changed++;
        } else if (name.equals("SNOW_BLOCK") || name.equals("ICE") || name.equals("FROSTED_ICE")) {
          bb.setType(name.equals("SNOW_BLOCK") ? org.bukkit.Material.AIR : org.bukkit.Material.WATER);
          changed++;
        }
      }
    }
    Particle.LARGE_SMOKE.builder(block.center().add(0, 1, 0)).count(15).offset(1.2).spawn(user.world());
    SoundEffect.LAVA_EXTINGUISH.play(user.world(), block.center());
    return changed > 0;
  }

  private boolean light(User user, Block block, int fx, int fy, int fz) {
    if (block == null) {
      return false;
    }
    Block spot = block.offset(fx, fy, fz);
    if (!spot.type().isAir()) {
      return false;
    }
    TempLight.builder(15).duration(60000).build(spot);
    ParticleBuilder.fire(user, spot.center()).count(6).offset(0.2).spawn(user.world());
    SoundEffect.FIRE.play(user.world(), spot.center());
    return true;
  }

  // ======================================================================= hooks for Systems

  /** Damage multiplier for a charged move (read by Systems on every bending hit). */
  double chargeMult(User user, AbilityDescription ability) {
    Charge c = charges.get(user.uuid());
    if (c == null || ability == null) {
      return 1;
    }
    long now = System.currentTimeMillis();
    if (now > c.until() || !c.ability().equals(ability.key().value())) {
      if (now > c.until()) {
        charges.remove(user.uuid());
      }
      return 1;
    }
    if (c.firstHit() == 0) {
      charges.put(user.uuid(), new Charge(c.ability(), c.until(), now));
    } else if (now - c.firstHit() > 1000) {
      charges.remove(user.uuid()); // the charge covers one cast (multi-hit moves get a second to land)
      return 1;
    }
    return 1.75;
  }

  /** Damage multiplier for a guarding target. */
  double guardMult(UUID target) {
    Long until = guards.get(target);
    return until != null && System.currentTimeMillis() < until ? 0.4 : 1;
  }

  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onHurt(EntityDamageEvent event) {
    UUID id = event.getEntity().getUniqueId();
    if (event.getCause() == EntityDamageEvent.DamageCause.FALL) {
      Long until = noFall.get(id);
      if (until != null && System.currentTimeMillis() < until) {
        event.setCancelled(true);
        return;
      }
    }
    double m = guardMult(id);
    if (m < 1) {
      event.setDamage(event.getDamage() * m);
      if (event instanceof EntityDamageByEntityEvent byEntity && byEntity.getDamager() instanceof org.bukkit.entity.LivingEntity attacker) {
        org.bukkit.util.Vector push = attacker.getLocation().toVector().subtract(event.getEntity().getLocation().toVector()).setY(0);
        if (push.lengthSquared() > 1e-4) {
          attacker.setVelocity(push.normalize().multiply(0.8).setY(0.3));
        }
      }
    }
  }

  // ======================================================================= every tick: guards, charges, trails

  private void tick() {
    ticks++;
    long now = System.currentTimeMillis();
    for (Map.Entry<UUID, Long> e : guards.entrySet()) {
      if (now > e.getValue()) {
        guards.remove(e.getKey());
        guardElement.remove(e.getKey());
        continue;
      }
      User user = Registries.BENDERS.get(e.getKey());
      if (user == null) {
        continue;
      }
      Element el = guardElement.getOrDefault(e.getKey(), Element.AIR);
      Vector3d c = user.location().add(0, 1, 0);
      if (ticks % 2 == 0) {
        double a = ticks * 0.6;
        for (int i = 0; i < 4; i++) {
          double t = a + Math.PI / 2 * i;
          burst(user, el, c.add(Math.cos(t) * 1.1, Math.sin(t * 0.5) * 0.6, Math.sin(t) * 1.1), 1, 0.02);
        }
      }
      org.bukkit.entity.Player p = Bukkit.getPlayer(e.getKey());
      if (p != null) {
        for (org.bukkit.entity.Entity near : p.getNearbyEntities(3.5, 3.5, 3.5)) {
          if (near instanceof org.bukkit.entity.Projectile proj && !(proj.getShooter() instanceof org.bukkit.entity.Player shooter
            && shooter.getUniqueId().equals(p.getUniqueId()))) {
            Vector3d at = Vector3d.of(near.getLocation().getX(), near.getLocation().getY(), near.getLocation().getZ());
            burst(user, el, at, 6, 0.2);
            near.remove();
          }
        }
      }
    }
    if (ticks % 4 == 0) {
      for (Map.Entry<UUID, Charge> e : charges.entrySet()) {
        if (now > e.getValue().until()) {
          charges.remove(e.getKey());
          continue;
        }
        User user = Registries.BENDERS.get(e.getKey());
        if (user != null) {
          Element el = Element.FIRE;
          AbilityDescription sel = user.selectedAbility();
          if (sel != null) {
            el = element(sel);
          }
          double a = ticks * 0.3;
          burst(user, el, user.location().add(Math.cos(a) * 0.7, 0.2 + (ticks % 20) * 0.08, Math.sin(a) * 0.7), 2, 0.02);
        }
      }
    }
    for (Map.Entry<UUID, Integer> e : trails.entrySet()) {
      int left = e.getValue() - 1;
      if (left <= 0) {
        trails.remove(e.getKey());
      } else {
        trails.put(e.getKey(), left);
      }
      User user = Registries.BENDERS.get(e.getKey());
      if (user != null) {
        burst(user, trailElement.getOrDefault(e.getKey(), Element.AIR), user.location().add(0, 0.5, 0), 4, 0.2);
      }
    }
    if (ticks % 200 == 0) {
      lastCast.values().removeIf(t -> now > t + 60_000);
      noFall.values().removeIf(t -> now > t);
    }
  }

  // ======================================================================= looks and sounds

  private static void burst(User user, Element el, Vector3d at, int count, double offset) {
    World w = user.world();
    switch (el) {
      case FIRE -> ParticleBuilder.fire(user, at).count(count).offset(offset).spawn(w);
      case AIR -> ParticleBuilder.air(at).count(count).offset(offset).spawn(w);
      case WATER -> Particle.SPLASH.builder(at).count(count * 2).offset(offset).spawn(w);
      case EARTH -> BlockType.DIRT.asBlockCrumbleParticle(at).count(count).offset(offset).spawn(w);
    }
  }

  private static void sound(User user, Element el, Vector3d at) {
    switch (el) {
      case FIRE -> SoundEffect.FIRE.play(user.world(), at);
      case AIR -> SoundEffect.AIR.play(user.world(), at);
      case WATER -> SoundEffect.WATER.play(user.world(), at);
      case EARTH -> SoundEffect.EARTH.play(user.world(), at);
    }
  }

  private static void line(User user, Element el, Vector3d from, Vector3d to) {
    Vector3d d = to.subtract(from);
    double len = d.length();
    if (len < 0.1) {
      return;
    }
    Vector3d step = d.normalize().multiply(0.5);
    Vector3d at = from;
    for (double t = 0; t < len; t += 0.5) {
      burst(user, el, at, 1, 0.02);
      at = at.add(step);
    }
  }
}
