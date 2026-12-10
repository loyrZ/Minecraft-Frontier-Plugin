package dev.bendingbooks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import me.moros.bending.api.GameProvider;
import me.moros.bending.api.ability.Ability;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.collision.geometry.Collider;
import me.moros.bending.api.collision.geometry.Sphere;
import me.moros.bending.api.game.AbilityManager;
import me.moros.math.Vector3d;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityShootBowEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * Skeletons don't shoot arrows anymore. They fire slow spirit bolts (20% of arrow speed) more often.
 * Every bolt has health and can be stopped with bending:
 *   fire burns it away, earth and water block it, air pushes it back the way it came (and it hurts monsters then).
 * Strays fire frost bolts (freeze), bogged fire poison bolts.
 */
final class Bolts implements Listener {
  private static final double SPEED = 0.32; // blocks per tick, a skeleton arrow is about 1.6
  private static final int LIFE = 120;

  enum Kind { BONE, FROST, POISON }

  private static final class Bolt {
    Location pos;
    Vector dir;
    double speed = SPEED;
    double hp = 6;
    int age;
    Kind kind;
    double damage;
    LivingEntity shooter;
    boolean deflected;
  }

  private final Rpg rpg;
  private final List<Bolt> bolts = new ArrayList<>();
  private final Map<UUID, Long> nextShot = new HashMap<>();
  private int ticks;

  Bolts(Rpg rpg) {
    this.rpg = rpg;
    Bukkit.getScheduler().runTaskTimer(rpg.plugin, this::tick, 1L, 1L);
  }

  private static Kind kindOf(Entity e) {
    return switch (e.getType().name()) {
      case "SKELETON" -> Kind.BONE;
      case "STRAY" -> Kind.FROST;
      case "BOGGED" -> Kind.POISON;
      default -> null;
    };
  }

  @EventHandler(ignoreCancelled = true)
  public void onShoot(EntityShootBowEvent event) {
    if (kindOf(event.getEntity()) != null) {
      event.setCancelled(true); // no more arrows
    }
  }

  private void tick() {
    ticks++;
    if (ticks % 10 == 0) {
      shooters();
    }
    if (bolts.isEmpty()) {
      return;
    }
    for (Iterator<Bolt> it = bolts.iterator(); it.hasNext(); ) {
      Bolt b = it.next();
      if (!step(b)) {
        it.remove();
      }
    }
  }

  /** Skeletons near players fire every 1.5 to 2.3 seconds at their target. */
  private void shooters() {
    long now = System.currentTimeMillis();
    Map<UUID, Mob> seen = new HashMap<>();
    for (Player p : Bukkit.getOnlinePlayers()) {
      for (Entity e : p.getNearbyEntities(32, 16, 32)) {
        if (e instanceof Mob m && kindOf(e) != null) {
          seen.put(e.getUniqueId(), m);
        }
      }
    }
    for (Mob m : seen.values()) {
      if (m.isDead() || !(m.getTarget() instanceof Player target) || target.isDead() || !target.getWorld().equals(m.getWorld())) {
        continue;
      }
      if (m.getLocation().distanceSquared(target.getLocation()) > 24 * 24 || !m.hasLineOfSight(target)) {
        continue;
      }
      Long next = nextShot.get(m.getUniqueId());
      if (next != null && now < next) {
        continue;
      }
      nextShot.put(m.getUniqueId(), now + 1500 + ThreadLocalRandom.current().nextInt(800));
      fire(m, target);
    }
    if (ticks % 600 == 0) {
      nextShot.keySet().removeIf(id -> Bukkit.getEntity(id) == null);
    }
  }

  private void fire(Mob m, Player target) {
    Bolt b = new Bolt();
    b.shooter = m;
    b.kind = kindOf(m);
    b.pos = m.getEyeLocation().clone();
    Vector to = target.getEyeLocation().toVector().subtract(b.pos.toVector());
    if (to.lengthSquared() < 0.01) {
      return;
    }
    b.dir = to.normalize();
    b.pos.add(b.dir.getX() * 0.8, b.dir.getY() * 0.8, b.dir.getZ() * 0.8);
    int level = rpg.frontier.mobLevel(m.getLocation());
    b.damage = 3 + 0.4 * level;
    bolts.add(b);
    m.getWorld().playSound(m.getLocation(), "entity.skeleton.shoot", 0.8f, 0.6f);
  }

  /** Moves a bolt one tick. False when it's gone. */
  private boolean step(Bolt b) {
    if (++b.age > LIFE) {
      return false;
    }
    World w = b.pos.getWorld();
    b.pos.add(b.dir.getX() * b.speed, b.dir.getY() * b.speed, b.dir.getZ() * b.speed);
    if (!w.getBlockAt(b.pos.getBlockX(), b.pos.getBlockY(), b.pos.getBlockZ()).isPassable()) {
      w.spawnParticle(Particle.CRIT, b.pos, 6, 0.1, 0.1, 0.1, 0.05);
      return false;
    }
    // looks
    w.spawnParticle(Particle.END_ROD, b.pos, 1, 0, 0, 0, 0);
    Particle trail = switch (b.kind) {
      case FROST -> Particle.SNOWFLAKE;
      case POISON -> Particle.ITEM_SLIME;
      default -> Particle.CRIT;
    };
    w.spawnParticle(trail, b.pos, 2, 0.05, 0.05, 0.05, 0);
    // bending can stop it
    if (!bendingHits(b)) {
      return false;
    }
    // hits
    for (Entity e : w.getNearbyEntities(b.pos, 0.8, 1.2, 0.8)) {
      if (!(e instanceof LivingEntity le) || e.equals(b.shooter) || le.isDead()) {
        continue;
      }
      boolean isPlayer = e instanceof Player;
      if (isPlayer == b.deflected) {
        continue; // normal bolts hit players, deflected bolts hit monsters
      }
      le.damage(b.damage, b.deflected ? null : b.shooter);
      if (isPlayer) {
        switch (b.kind) {
          case FROST -> le.setFreezeTicks(160);
          case POISON -> le.addPotionEffect(new PotionEffect(PotionEffectType.POISON, 60, 0));
          default -> le.setVelocity(b.dir.clone().multiply(0.4).setY(0.15));
        }
      }
      return false;
    }
    return true;
  }

  /** Checks the bolt against every player's active bending. False if the bolt was destroyed. */
  private boolean bendingHits(Bolt b) {
    AbilityManager manager;
    try {
      manager = GameProvider.get().abilityManager(b.pos.getWorld().key());
    } catch (Throwable t) {
      return true;
    }
    Sphere sphere = Sphere.of(Vector3d.of(b.pos.getX(), b.pos.getY(), b.pos.getZ()), 0.6);
    for (Ability a : (Iterable<Ability>) manager.instances()::iterator) {
      Player owner = Bukkit.getPlayer(a.user().uuid());
      if (owner == null) {
        continue;
      }
      boolean touching = false;
      for (Collider c : a.colliders()) {
        if (c.intersects(sphere)) {
          touching = true;
          break;
        }
      }
      if (!touching) {
        continue;
      }
      Element el = null;
      for (Element e : a.description().elements()) {
        el = e;
        break;
      }
      if (el == null) {
        continue;
      }
      World w = b.pos.getWorld();
      switch (el) {
        case FIRE -> {
          b.hp -= 2.5; // burns away in a few ticks
          w.spawnParticle(Particle.FLAME, b.pos, 6, 0.1, 0.1, 0.1, 0.02);
          if (b.hp <= 0) {
            w.playSound(b.pos, "block.fire.extinguish", 0.6f, 1.4f);
            return false;
          }
        }
        case EARTH -> {
          w.spawnParticle(Particle.CRIT, b.pos, 12, 0.2, 0.2, 0.2, 0.1);
          w.playSound(b.pos, "block.stone.hit", 0.8f, 0.8f);
          return false;
        }
        case WATER -> {
          w.spawnParticle(Particle.SPLASH, b.pos, 15, 0.2, 0.2, 0.2, 0.1);
          w.playSound(b.pos, "entity.generic.splash", 0.6f, 1.4f);
          return false;
        }
        case AIR -> {
          if (!b.deflected) {
            Vector away = b.pos.toVector().subtract(owner.getEyeLocation().toVector());
            if (away.lengthSquared() > 0.01) {
              b.dir = away.normalize();
            } else {
              b.dir = b.dir.multiply(-1);
            }
            b.deflected = true;
            b.speed = SPEED * 1.8;
            b.age = 0;
            w.spawnParticle(Particle.CLOUD, b.pos, 8, 0.2, 0.2, 0.2, 0.05);
            owner.sendActionBar(Component.text("Deflected!", NamedTextColor.WHITE));
          }
        }
      }
    }
    return true;
  }
}
