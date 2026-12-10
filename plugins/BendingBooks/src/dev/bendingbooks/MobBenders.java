package dev.bendingbooks;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import me.moros.bending.api.GameProvider;
import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.Activation;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.ability.preset.Preset;
import me.moros.bending.api.registry.Registries;
import me.moros.bending.api.user.User;
import me.moros.bending.api.user.profile.BenderProfile;
import me.moros.bending.paper.platform.PlatformAdapter;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;

/**
 * Monsters that really bend. A MythicMobs mob with the scoreboard tag bender_fire / bender_air / bender_earth
 * becomes a Bending user and casts real Bending moves at whatever it's targeting.
 * Higher level mobs cast more often.
 */
final class MobBenders {
  private static final Map<Element, String[]> MOVES = new EnumMap<>(Element.class);

  static {
    MOVES.put(Element.FIRE, new String[]{"FireBlast", "FireBlast", "Blaze", "FireWhip"});
    MOVES.put(Element.AIR, new String[]{"AirBlast", "AirSwipe", "AirSwipe", "AirSuction"});
    MOVES.put(Element.EARTH, new String[]{"EarthGrab", "Ripple", "LavaSurge", "Earthquake"});
    MOVES.put(Element.WATER, new String[]{"WaterManipulation", "WaterManipulation", "Surge", "IceBlast"});
  }

  /** Moves that pick a source with sneak first, then fire with a click. */
  private static final java.util.Set<String> SNEAK_FIRST = java.util.Set.of("watermanipulation", "iceblast");

  private static final class Caster {
    final User user;
    final Element element;
    final int level;
    long nextCast;

    Caster(User user, Element element, int level) {
      this.user = user;
      this.element = element;
      this.level = level;
    }
  }

  private final Frontier frontier;
  private final Map<UUID, Caster> casters = new HashMap<>();
  private final java.util.Set<UUID> tried = new java.util.HashSet<>();
  private final Map<Element, List<AbilityDescription>> moves = new EnumMap<>(Element.class);
  private int ticks;

  MobBenders(Frontier frontier) {
    this.frontier = frontier;
  }

  /** Mob level of a bending mob, so its damage can scale. 0 if it isn't one. */
  int levelOf(UUID uuid) {
    Caster c = casters.get(uuid);
    return c == null ? 0 : c.level;
  }

  boolean isCaster(UUID uuid) {
    return casters.containsKey(uuid);
  }

  private List<AbilityDescription> moves(Element element) {
    return moves.computeIfAbsent(element, e -> {
      List<AbilityDescription> list = new ArrayList<>();
      for (String name : MOVES.getOrDefault(e, new String[0])) {
        AbilityDescription desc = Registries.ABILITIES.fromString(name);
        if (desc != null && desc.isActivatedBy(Activation.ATTACK)) {
          list.add(desc);
        }
      }
      return list;
    });
  }

  /** Runs every 10 ticks. */
  void tick() {
    ticks++;
    if (ticks % 2 == 0) {
      discover();
    }
    long now = System.currentTimeMillis();
    casters.values().removeIf(c -> !c.user.valid());
    if (ticks % 120 == 0) {
      tried.removeIf(id -> Bukkit.getEntity(id) == null);
    }
    for (Caster c : casters.values()) {
      if (now < c.nextCast) {
        continue;
      }
      Entity raw = Bukkit.getEntity(c.user.uuid());
      if (!(raw instanceof Mob mob) || mob.isDead()) {
        continue;
      }
      LivingEntity target = mob.getTarget();
      if (!(target instanceof Player) || target.isDead() || !mob.getWorld().equals(target.getWorld())) {
        continue;
      }
      double dist = mob.getLocation().distance(target.getLocation());
      if (dist > 18 || !mob.hasLineOfSight(target)) {
        continue;
      }
      List<AbilityDescription> list = moves(c.element);
      if (list.isEmpty()) {
        continue;
      }
      face(mob, target);
      AbilityDescription desc = list.get(ThreadLocalRandom.current().nextInt(list.size()));
      try {
        if (c.element == Element.WATER) {
          uncorkBottle(c.user);
        }
        if (SNEAK_FIRST.contains(desc.key().value())) {
          c.user.game().activationController().activateAbility(c.user, Activation.SNEAK, desc);
          User u = c.user;
          Bukkit.getScheduler().runTaskLater(DupeGuard.plugin(), () -> {
            if (u.valid()) {
              Entity again = Bukkit.getEntity(u.uuid());
              if (again instanceof Mob m && m.getTarget() != null) {
                face(m, m.getTarget());
              }
              u.game().activationController().activateAbility(u, Activation.ATTACK, desc);
            }
          }, 6L);
        } else {
          c.user.game().activationController().activateAbility(c.user, Activation.ATTACK, desc);
        }
      } catch (Exception ignored) {
      }
      // Level 1 casts every ~4s, level 20 every ~1.5s.
      long gap = Math.max(1500, 4200 - c.level * 140L);
      c.nextCast = now + gap + ThreadLocalRandom.current().nextLong(800);
    }
  }

  /** Finds tagged mobs near players and turns them into benders. */
  private void discover() {
    for (Player p : Bukkit.getOnlinePlayers()) {
      for (Entity e : p.getNearbyEntities(40, 20, 40)) {
        if (!(e instanceof Mob mob) || casters.containsKey(e.getUniqueId()) || !tried.add(e.getUniqueId())) {
          continue;
        }
        Element element = null;
        for (String tag : e.getScoreboardTags()) {
          if (tag.startsWith("bender_")) {
            try {
              element = Element.valueOf(tag.substring(7).toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
            }
          }
        }
        if (element == null) {
          continue;
        }
        register(mob, element);
      }
    }
  }

  private void register(Mob mob, Element element) {
    try {
      BenderProfile profile = BenderProfile.of(mob.getUniqueId(), false, List.of(element), Preset.empty(), List.of());
      User.create(GameProvider.get(), PlatformAdapter.fromBukkitEntity((LivingEntity) mob), profile).ifPresent(user -> {
        Caster c = new Caster(user, element, frontier.mobLevel(mob.getLocation()));
        c.nextCast = System.currentTimeMillis() + 1500;
        casters.put(mob.getUniqueId(), c);
      });
    } catch (Throwable t) {
      // Bending refused this mob; it stays a normal Mythic mob.
    }
  }

  /** Waterbender mobs carry water bottles: pour a little water out in front of them to bend. */
  private static void uncorkBottle(User user) {
    me.moros.math.Vector3d dir = user.direction();
    for (double d = 1.5; d <= 3; d += 0.5) {
      me.moros.bending.api.platform.block.Block b = user.world().blockAt(user.eyeLocation().add(dir.multiply(d)));
      if (b.type().isAir()) {
        me.moros.bending.api.temporal.TempBlock.builder(me.moros.bending.api.platform.block.BlockType.WATER).bendable(true).duration(5000).build(b);
        me.moros.bending.api.platform.particle.Particle.SPLASH.builder(b.center()).count(8).offset(0.3).spawn(user.world());
        return;
      }
    }
  }

  private static void face(Mob mob, LivingEntity target) {
    Location from = mob.getEyeLocation();
    Vector dir = target.getEyeLocation().toVector().subtract(from.toVector());
    if (dir.lengthSquared() < 1e-4) {
      return;
    }
    dir.normalize();
    float yaw = (float) Math.toDegrees(Math.atan2(-dir.getX(), dir.getZ()));
    float pitch = (float) Math.toDegrees(-Math.asin(dir.getY()));
    mob.setRotation(yaw, pitch);
  }
}
