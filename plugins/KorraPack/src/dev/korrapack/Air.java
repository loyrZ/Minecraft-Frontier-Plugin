package dev.korrapack;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.Activation;
import me.moros.bending.api.ability.Updatable.UpdateResult;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.entity.EntityProperties;
import me.moros.bending.api.platform.particle.ParticleBuilder;
import me.moros.bending.api.platform.potion.PotionEffect;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.platform.world.WorldUtil;
import me.moros.bending.api.user.User;
import me.moros.math.Vector3d;
import me.moros.math.VectorUtil;

final class Air {
  private Air() {
  }

  static void airParticles(User user, Vector3d at, int count, double offset) {
    ParticleBuilder.air(at).count(count).offset(offset).spawn(user.world());
  }

  /** AirSuction: a gust that pulls whatever it hits toward you. */
  static final class AirSuction extends K.Base {
    private K.Shot shot;

    AirSuction(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      shot = new K.Shot(user, user.eyeLocation(), user.direction(), 20, 1.2, 1.0,
        loc -> airParticles(user, loc, 4, 0.3),
        e -> {
          Vector3d dir = user.location().subtract(e.location());
          K.push(this, e, dir.add(0, 1.2, 0), 1.6);
          return true;
        },
        b -> {
          WorldUtil.tryExtinguishFire(user, b);
          return true;
        });
      SoundEffect.AIR.play(user.world(), user.eyeLocation());
      cooldown(600);
      return true;
    }

    @Override
    public UpdateResult update() {
      return shot.update();
    }
  }

  /** Suffocate: hold sneak while looking at a target to choke the air out of them. */
  static final class Suffocate extends K.Base {
    private Entity target;
    private long start;
    private int ticks;

    Suffocate(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Entity e = K.targetEntity(user, 12);
      if (e == null || !K.living(e)) {
        return false;
      }
      target = e;
      start = System.currentTimeMillis();
      return true;
    }

    @Override
    public UpdateResult update() {
      if (!user.sneaking() || !target.valid() || System.currentTimeMillis() - start > 6000
        || target.location().distanceSq(user.location()) > 15 * 15 || !target.world().equals(user.world())) {
        return UpdateResult.REMOVE;
      }
      ticks++;
      Vector3d head = target instanceof me.moros.bending.api.platform.entity.LivingEntity le ? le.eyeLocation() : target.center();
      for (Vector3d v : VectorUtil.circle(Vector3d.PLUS_I.multiply(0.6), Vector3d.PLUS_J, 6)) {
        airParticles(user, head.add(v).add(0, Math.sin(ticks * 0.3) * 0.2, 0), 1, 0.02);
      }
      target.setProperty(EntityProperties.REMAINING_OXYGEN, 0);
      if (ticks % 10 == 0) {
        target.damage(1.0, user, description());
        K.potion(target, PotionEffect.SLOWNESS, 30, 1);
        K.potion(target, PotionEffect.BLINDNESS, 30, 0);
      }
      return UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      cooldown(6000);
    }
  }

  /** Shared runner for several air streams fired at once. */
  abstract static class MultiShot extends K.Base {
    protected final List<K.Shot> shots = new ArrayList<>();
    protected final Set<UUID> hit = new HashSet<>();

    MultiShot(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public UpdateResult update() {
      killSuppressed();
      shots.removeIf(s -> s.update() == UpdateResult.REMOVE);
      return shots.isEmpty() ? UpdateResult.REMOVE : UpdateResult.CONTINUE;
    }
  }

  /** AirSweep (combo): a wide arc of air that knocks back everything in front of you. */
  static final class AirSweep extends MultiShot {
    AirSweep(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Vector3d dir = user.direction();
      Vector3d origin = user.eyeLocation();
      for (int i = -8; i <= 8; i++) {
        Vector3d d = VectorUtil.rotateAroundAxisY(dir, Math.cos(Math.toRadians(i * 7.5)), Math.sin(Math.toRadians(i * 7.5)));
        shots.add(new K.Shot(user, origin, d, 14, 1.0, 0.8,
          loc -> airParticles(user, loc, 2, 0.15),
          e -> {
            if (hit.add(e.uuid())) {
              e.damage(2, user, description());
              K.push(this, e, e.location().subtract(user.location()).add(0, 0.6, 0), 1.6);
            }
            return false;
          },
          b -> true));
      }
      SoundEffect.AIR_FAST.play(user.world(), origin);
      suppress("AirSwipe", "AirBurst");
      cooldown(6000);
      return true;
    }
  }

  /** AirStream (combo): a controllable stream that carries anything it touches. */
  static final class AirStream extends K.Base {
    private Vector3d head;
    private long start;
    private final Map<UUID, Entity> caught = new HashMap<>();

    AirStream(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      head = user.eyeLocation().add(user.direction().multiply(1.5));
      start = System.currentTimeMillis();
      suppress("AirShield", "AirSuction", "AirBlast");
      cooldown(8000);
      return true;
    }

    @Override
    public UpdateResult update() {
      if (System.currentTimeMillis() - start > 4500 || !user.valid()) {
        return UpdateResult.REMOVE;
      }
      killSuppressed();
      Vector3d goal = K.target(user, 25);
      Vector3d step = goal.subtract(head);
      if (step.lengthSq() > 1) {
        step = step.normalize();
      }
      Vector3d next = head.add(step);
      if (!user.world().blockAt(next).type().isAir() && user.world().blockAt(next).type().isCollidable()) {
        return UpdateResult.REMOVE;
      }
      head = next;
      airParticles(user, head, 6, 0.4);
      for (Entity e : user.world().nearbyEntities(head, 1.6)) {
        if (!e.uuid().equals(user.uuid())) {
          caught.putIfAbsent(e.uuid(), e);
        }
      }
      for (Entity e : caught.values()) {
        if (e.valid() && e.world().equals(user.world())) {
          Vector3d pull = head.subtract(e.center());
          e.applyVelocity(this, pull.lengthSq() < 0.01 ? Vector3d.ZERO : pull.normalize().multiply(Math.min(1.2, pull.length())));
          e.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
        }
      }
      return UpdateResult.CONTINUE;
    }
  }

  /** Twister (combo): a travelling tornado that lifts and spins anything it passes. */
  static final class Twister extends K.Base {
    private Vector3d base;
    private Vector3d dir;
    private long start;
    private int ticks;

    Twister(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      dir = user.direction().withY(0);
      if (dir.lengthSq() < 0.01) {
        return false;
      }
      dir = dir.normalize();
      base = user.location().add(dir.multiply(2));
      start = System.currentTimeMillis();
      suppress("AirShield", "Tornado", "AirBlast");
      cooldown(10000);
      return true;
    }

    @Override
    public UpdateResult update() {
      if (System.currentTimeMillis() - start > 8000) {
        return UpdateResult.REMOVE;
      }
      killSuppressed();
      ticks++;
      Vector3d next = base.add(dir.multiply(0.35));
      Block ground = user.world().blockAt(next);
      if (ground.type().isCollidable()) {
        next = next.add(0, 1, 0);
        if (user.world().blockAt(next).type().isCollidable()) {
          return UpdateResult.REMOVE;
        }
      } else if (!ground.offset(0, -1, 0).type().isCollidable()) {
        next = next.add(0, -1, 0);
      }
      base = next;
      for (int i = 0; i < 6; i++) {
        double h = i * 1.0;
        double r = 0.6 + h * 0.35;
        double a = Math.toRadians(ticks * 25 + i * 60);
        airParticles(user, base.add(Math.cos(a) * r, h, Math.sin(a) * r), 2, 0.1);
      }
      for (Entity e : user.world().nearbyEntities(base.add(0, 3, 0), 3.5)) {
        if (e.uuid().equals(user.uuid())) {
          continue;
        }
        Vector3d toCenter = base.subtract(e.location()).withY(0);
        Vector3d tangent = toCenter.lengthSq() < 0.01 ? dir : toCenter.normalize().cross(Vector3d.PLUS_J);
        e.applyVelocity(this, tangent.multiply(0.5).add(toCenter.multiply(0.15)).withY(0.45));
        e.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
      }
      if (ticks % 6 == 0) {
        SoundEffect.AIR.play(user.world(), base);
      }
      return UpdateResult.CONTINUE;
    }
  }
}
