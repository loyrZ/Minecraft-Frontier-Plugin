package dev.korrapack;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.Activation;
import me.moros.bending.api.ability.Updatable.UpdateResult;
import me.moros.bending.api.config.BendingProperties;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.entity.EntityProperties;
import me.moros.bending.api.platform.particle.Particle;
import me.moros.bending.api.platform.particle.ParticleBuilder;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.temporal.TempLight;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.BendingEffect;
import me.moros.bending.api.util.material.MaterialUtil;
import me.moros.math.Vector3d;

final class Fire {
  private Fire() {
  }

  static void fire(User user, Vector3d at, int count, double offset) {
    ParticleBuilder.fire(user, at).count(count).offset(offset).spawn(user.world());
  }

  /** FireManipulation: hold sneak to steer a stream of fire with your gaze. */
  static final class FireManipulation extends K.Base {
    private Vector3d head;
    private long start;
    private final Map<UUID, Long> lastHit = new HashMap<>();

    FireManipulation(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (K.first(user, FireManipulation.class).isPresent()) {
        return false;
      }
      head = user.eyeLocation().add(user.direction().multiply(2));
      start = System.currentTimeMillis();
      return true;
    }

    @Override
    public UpdateResult update() {
      long now = System.currentTimeMillis();
      if (!user.sneaking() || now - start > 6000) {
        return UpdateResult.REMOVE;
      }
      Vector3d goal = K.target(user, 15);
      Vector3d step = goal.subtract(head);
      if (step.lengthSq() > 0.64) {
        step = step.normalize().multiply(0.8);
      }
      Vector3d next = head.add(step);
      if (!user.world().blockAt(next).type().isCollidable()) {
        head = next;
      }
      fire(user, head, 8, 0.3);
      Vector3d trail = head.subtract(user.eyeLocation());
      for (double d = 1.5; d < trail.length(); d += 1.5) {
        fire(user, user.eyeLocation().add(trail.normalize().multiply(d)), 1, 0.1);
      }
      if (now % 4 == 0) {
        SoundEffect.FIRE.play(user.world(), head);
      }
      for (Entity e : user.world().nearbyEntities(head, 1.4)) {
        if (K.living(e) && !e.uuid().equals(user.uuid())) {
          Long last = lastHit.get(e.uuid());
          if (last == null || now - last > 500) {
            lastHit.put(e.uuid(), now);
            e.damage(1, user, description());
            BendingEffect.FIRE_TICK.apply(user, e);
          }
        }
      }
      return UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      cooldown(6000);
    }
  }

  /** Illumination: click to carry a light with you. Click again to put it out. */
  static final class Illumination extends K.Base {
    private long start;
    private boolean off;
    private Block lit;
    private TempLight light;

    Illumination(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Optional<Illumination> existing = K.first(user, Illumination.class);
      if (existing.isPresent()) {
        existing.get().off = true;
        return false;
      }
      start = System.currentTimeMillis();
      return true;
    }

    @Override
    public UpdateResult update() {
      if (off || System.currentTimeMillis() - start > 600000) {
        return UpdateResult.REMOVE;
      }
      Block eye = user.eyeBlock();
      if (!eye.equals(lit) || light == null) {
        unlight();
        lit = eye;
        light = TempLight.builder(14).duration(60000).build(eye).map(TempLight::lock).orElse(null);
      }
      return UpdateResult.CONTINUE;
    }

    private void unlight() {
      if (light != null) {
        light.unlock();
        light.revert();
        light = null;
      }
    }

    @Override
    public void onDestroy() {
      unlight();
      cooldown(500);
    }
  }

  /**
   * Shared jet logic. FireJet (blue), JetBlaze (orange) and JetBlast (black smoke) are meant to be chained:
   * each lasts 3s and has a 5s cooldown that starts when it ends, so rotating through all three keeps you
   * in the air forever, but any two alone leave a gap.
   */
  abstract static class Jet extends K.Base {
    static final long COOLDOWN = 5000;
    protected long start;
    protected final Set<UUID> hit = new HashSet<>();

    Jet(AbilityDescription desc) {
      super(desc);
    }

    abstract double speed();

    abstract long duration();

    abstract void trail();

    void onTick() {
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (user.underWater() || user.inLava() || K.first(user, getClass()).isPresent()) {
        return false;
      }
      start = System.currentTimeMillis();
      return true;
    }

    @Override
    public UpdateResult update() {
      killSuppressed();
      if (System.currentTimeMillis() - start > duration() || user.underWater()) {
        return UpdateResult.REMOVE;
      }
      user.applyVelocity(this, user.direction().multiply(speed()));
      user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
      trail();
      onTick();
      return UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      cooldown(COOLDOWN);
    }
  }

  /** JetBlast: an explosive, extra-fast jet that trails black smoke. */
  static final class JetBlast extends Jet {
    JetBlast(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      if (!super.activate(user, method)) {
        return false;
      }
      suppress("FireJet", "FireShield");
      killSuppressed();
      SoundEffect.EXPLOSION.play(user.world(), user.location());
      Particle.LARGE_SMOKE.builder(user.location()).count(30).offset(0.8).spawn(user.world());
      return true;
    }

    @Override
    double speed() {
      return 1.7;
    }

    @Override
    long duration() {
      return 3500;
    }

    @Override
    void trail() {
      Vector3d below = user.location().subtract(0, 0.4, 0);
      Particle.LARGE_SMOKE.builder(below).count(6).offset(0.3).spawn(user.world());
      Particle.SQUID_INK.builder(below).count(3).offset(0.25).spawn(user.world());
    }
  }

  /** JetBlaze: a jet of normal orange fire that leaves a burning trail and scorches anyone you fly past. */
  static final class JetBlaze extends Jet {
    JetBlaze(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      if (!super.activate(user, method)) {
        return false;
      }
      suppress("FireJet", "Blaze");
      killSuppressed();
      return true;
    }

    @Override
    double speed() {
      return 1.3;
    }

    @Override
    long duration() {
      return 6000;
    }

    @Override
    void trail() {
      Particle.FLAME.builder(user.location()).count(6).offset(0.3).spawn(user.world());
    }

    @Override
    void onTick() {
      Block b = user.block();
      if (MaterialUtil.isIgnitable(b) && user.canBuild(b)) {
        TempBlock.fire().duration(BendingProperties.instance().fireRevertTime()).ability(this).build(b);
      }
      for (Entity e : user.world().nearbyEntities(user.location(), 3.0)) {
        if (K.living(e) && !e.uuid().equals(user.uuid()) && hit.add(e.uuid())) {
          e.damage(2, user, description());
          BendingEffect.FIRE_TICK.apply(user, e);
        }
      }
    }
  }
}
