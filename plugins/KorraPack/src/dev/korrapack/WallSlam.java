package dev.korrapack;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Logger;

import me.moros.bending.api.ability.Ability;
import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.collision.geometry.Collider;
import me.moros.bending.api.collision.geometry.Sphere;
import me.moros.bending.api.game.Game;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.entity.LivingEntity;
import me.moros.bending.api.platform.particle.Particle;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.platform.world.World;
import me.moros.bending.api.registry.Registries;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.Tasker;
import me.moros.math.Vector3d;
import net.kyori.adventure.key.Key;

/**
 * KorraPack 2.3.6: anything Air Blast throws into a wall takes damage. The faster it was flying, the harder it hits
 * (about 3 to 6 before level and enchant bonuses). Party and safe zone rules still apply.
 */
final class WallSlam {
  private static final Logger LOG = Logger.getLogger("KorraPack");
  private static final long WATCH_MS = 1500;

  private static final class Hit {
    final User user;
    final AbilityDescription desc;
    final LivingEntity target;
    final long until;
    Vector3d last;
    Vector3d lastStep;

    Hit(User user, AbilityDescription desc, LivingEntity target, long until) {
      this.user = user;
      this.desc = desc;
      this.target = target;
      this.until = until;
      this.last = target.location();
    }
  }

  private final Game game;
  private final Map<UUID, Hit> hits = new HashMap<>();
  private boolean broken;

  WallSlam(Game game) {
    this.game = game;
  }

  void start() {
    Tasker.sync().repeat(this::tick, 1);
  }

  private void tick() {
    if (broken) {
      return;
    }
    try {
      long now = System.currentTimeMillis();
      catchBlasted(now);
      watch(now);
    } catch (Throwable t) {
      broken = true;
      LOG.warning("KorraPack: Air Blast wall slams turned off: " + t);
    }
  }

  /** Everything inside a live Air Blast gets watched for the next 1.5 seconds. */
  private void catchBlasted(long now) {
    Set<Key> worlds = new HashSet<>();
    for (User user : Registries.BENDERS) {
      worlds.add(user.worldKey());
    }
    for (Key world : worlds) {
      for (Ability a : (Iterable<Ability>) game.abilityManager(world).instances()::iterator) {
        if (!a.description().key().value().equals("airblast")) {
          continue;
        }
        User user = a.user();
        for (Collider c : a.colliders()) {
          for (Entity e : user.world().nearbyEntities(c.position(), 2.5)) {
            if (!(e instanceof LivingEntity le) || e.uuid().equals(user.uuid())) {
              continue;
            }
            if (!c.intersects(Sphere.of(e.location().add(0, 0.9, 0), 0.8))) {
              continue;
            }
            Hit old = hits.get(e.uuid());
            if (old == null && Systems.Books.oneHit(e.uuid())) {
              le.damage(1, user, a.description()); // safe zone monster: any hit kills, Air Blast too
              continue;
            }
            if (old == null || old.until < now + WATCH_MS - 200) {
              hits.put(e.uuid(), new Hit(user, a.description(), le, now + WATCH_MS));
            }
          }
        }
      }
    }
  }

  /** A target that was flying fast and suddenly stops against a solid block slammed into a wall. */
  private void watch(long now) {
    Iterator<Map.Entry<UUID, Hit>> it = hits.entrySet().iterator();
    while (it.hasNext()) {
      Hit h = it.next().getValue();
      if (now > h.until || !h.target.valid() || !h.target.world().equals(h.user.world())) {
        it.remove();
        continue;
      }
      Vector3d pos = h.target.location();
      Vector3d step = pos.subtract(h.last).withY(0);
      if (h.lastStep != null) {
        double before = h.lastStep.length();
        if (before > 0.45 && step.length() < 0.15) {
          Vector3d dir = h.lastStep.normalize();
          World w = h.target.world();
          Block low = w.blockAt(pos.add(dir.multiply(0.8)).add(0, 0.2, 0));
          Block high = w.blockAt(pos.add(dir.multiply(0.8)).add(0, 1.2, 0));
          if (low.type().isCollidable() || high.type().isCollidable()) {
            slam(h, before, low.type().isCollidable() ? low : high);
            it.remove();
            continue;
          }
        }
      }
      h.lastStep = step;
      h.last = pos;
    }
  }

  private static void slam(Hit h, double speed, Block wall) {
    double damage = 2 + Math.min(4, speed * 3);
    h.target.damage(damage, h.user, h.desc);
    Vector3d at = h.target.location().add(0, 1, 0);
    World w = h.target.world();
    wall.type().asBlockCrumbleParticle(at).count(20).offset(0.5).spawn(w);
    Particle.CLOUD.builder(at).count(12).offset(0.4).spawn(w);
    SoundEffect.AIR_FAST.play(w, at);
    try {
      org.bukkit.entity.Entity b = me.moros.bending.paper.platform.PlatformAdapter.toBukkitEntity(h.target);
      if (b != null) {
        b.getWorld().playSound(b.getLocation(), "frontier:combat.slam", org.bukkit.SoundCategory.PLAYERS, 0.8f,
          0.9f + (float) Math.random() * 0.2f);
      }
    } catch (Throwable ignored) {
      // sound is extra
    }
  }
}
