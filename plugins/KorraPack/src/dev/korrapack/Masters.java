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
import me.moros.bending.api.config.BendingProperties;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.block.BlockType;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.particle.Particle;
import me.moros.bending.api.platform.potion.PotionEffect;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.platform.world.WorldUtil;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.BendingEffect;
import me.moros.bending.api.util.material.EarthMaterials;
import me.moros.bending.api.util.material.MaterialUtil;
import me.moros.math.Vector3d;
import me.moros.math.VectorUtil;

/** Master moves: AirSphere, TidalWave, Sinkhole, Inferno, CometStrike. No cooldowns; the big ones need a 2s charge. */
final class Masters {
  private Masters() {
  }

  static final int CHARGE_TICKS = 40;

  /** Shared hold-sneak-to-charge, release-to-fire logic. */
  abstract static class Charged extends K.Base {
    protected int charge;
    protected boolean released;

    Charged(AbilityDescription desc) {
      super(desc);
    }

    abstract void chargeFx(boolean ready);

    abstract boolean release();

    abstract UpdateResult fired();

    @Override
    public UpdateResult update() {
      if (!released) {
        if (user.sneaking()) {
          if (charge < CHARGE_TICKS) {
            charge++;
            if (charge == CHARGE_TICKS) {
              SoundEffect.EXPLOSION.play(user.world(), user.location());
            }
          }
          chargeFx(charge >= CHARGE_TICKS);
          return UpdateResult.CONTINUE;
        }
        if (charge < CHARGE_TICKS || !release()) {
          return UpdateResult.REMOVE;
        }
        released = true;
      }
      return fired();
    }
  }

  static List<Vector3d> sphere(double radius, int points) {
    List<Vector3d> out = new ArrayList<>(points);
    double golden = Math.PI * (3 - Math.sqrt(5));
    for (int i = 0; i < points; i++) {
      double y = 1 - (i / (double) (points - 1)) * 2;
      double r = Math.sqrt(1 - y * y);
      double theta = golden * i;
      out.add(Vector3d.of(Math.cos(theta) * r * radius, y * radius, Math.sin(theta) * r * radius));
    }
    return out;
  }

  /** AirSphere (air): Aang's Avatar State sphere. Charge, then a giant sphere of air throws everything out. */
  static final class AirSphere extends Charged {
    private Vector3d center;
    private double radius;
    private final Set<UUID> hit = new HashSet<>();

    AirSphere(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      return K.first(user, AirSphere.class).isEmpty();
    }

    @Override
    void chargeFx(boolean ready) {
      for (Vector3d v : sphere(ready ? 1.6 : 2.5 - charge * 0.02, 14)) {
        Air.airParticles(user, user.center().add(v), 1, 0.02);
      }
    }

    @Override
    boolean release() {
      center = user.center();
      radius = 1;
      SoundEffect.AIR_FAST.play(user.world(), center);
      return true;
    }

    @Override
    UpdateResult fired() {
      radius += 1;
      if (radius > 15) {
        for (Block b : user.world().nearbyBlocks(center, 15, MaterialUtil::isFire)) {
          WorldUtil.tryExtinguishFire(user, b);
        }
        return UpdateResult.REMOVE;
      }
      for (Vector3d v : sphere(radius, (int) Math.min(260, radius * radius * 3))) {
        Air.airParticles(user, center.add(v), 1, 0.05);
      }
      for (Entity e : user.world().nearbyEntities(center, radius)) {
        if (e.uuid().equals(user.uuid())) {
          continue;
        }
        if (e.isProjectile()) {
          e.remove();
          continue;
        }
        if (hit.add(e.uuid())) {
          Vector3d out = e.center().subtract(center);
          out = out.lengthSq() < 1e-4 ? Vector3d.PLUS_J : out.normalize();
          e.applyVelocity(this, out.multiply(2.4).add(0, 0.5, 0));
          e.damage(3, user, description());
          BendingEffect.FIRE_TICK.reset(e);
        }
      }
      return UpdateResult.CONTINUE;
    }
  }

  /** TidalWave (water): charge near water, then a huge wall of water rolls forward and washes everyone away. */
  static final class TidalWave extends Charged {
    private Vector3d head;
    private Vector3d dir;
    private Vector3d side;
    private double travelled;
    private final Set<UUID> hit = new HashSet<>();

    TidalWave(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      return K.first(user, TidalWave.class).isEmpty() && Water.findWater(user, 12) != null;
    }

    @Override
    void chargeFx(boolean ready) {
      Water.particles(user, BlockType.WATER, user.location().add(0, 1 + Math.sin(charge * 0.3), 0), ready ? 8 : 3);
    }

    @Override
    boolean release() {
      dir = user.direction().withY(0);
      if (dir.lengthSq() < 1e-4) {
        return false;
      }
      dir = dir.normalize();
      side = dir.cross(Vector3d.PLUS_J).normalize();
      head = user.location().add(dir.multiply(2));
      SoundEffect.WATER.play(user.world(), head);
      return true;
    }

    @Override
    UpdateResult fired() {
      travelled += 0.5;
      if (travelled > 25) {
        return UpdateResult.REMOVE;
      }
      head = head.add(dir.multiply(0.5));
      for (int w = -7; w <= 7; w++) {
        for (int h = 0; h < 6; h++) {
          Block b = user.world().blockAt(head.add(side.multiply(w)).add(0, h, 0));
          if (K.isOpen(b) && user.canBuild(b)) {
            TempBlock.water().duration(400).ability(this).build(b);
          }
        }
      }
      for (Entity e : user.world().nearbyEntities(head.add(0, 3, 0), 8.5)) {
        if (e.uuid().equals(user.uuid())) {
          continue;
        }
        Vector3d rel = e.location().subtract(head);
        if (Math.abs(rel.dot(dir)) > 1.8 || Math.abs(rel.dot(side)) > 7.5) {
          continue;
        }
        e.applyVelocity(this, dir.multiply(1.1).add(0, 0.3, 0));
        BendingEffect.FIRE_TICK.reset(e);
        if (hit.add(e.uuid())) {
          e.damage(4, user, description());
          K.potion(e, PotionEffect.SLOWNESS, 100, 1);
        }
      }
      if (((int) (travelled * 2)) % 6 == 0) {
        SoundEffect.WATER.play(user.world(), head);
      }
      return UpdateResult.CONTINUE;
    }
  }

  /** Sinkhole (earth): the ground opens under everyone in front of you, then slams shut on them. */
  static final class Sinkhole extends K.Base {
    private final List<TempBlock> top = new ArrayList<>();
    private Vector3d center;
    private int ticks;
    private final Set<UUID> trapped = new HashSet<>();

    Sinkhole(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (!Earth.standingOnEarth(user)) {
        return false;
      }
      Block ground = K.targetBlock(user, 20);
      if (!EarthMaterials.isEarthbendable(user, ground)) {
        ground = ground.offset(0, -1, 0);
        if (!EarthMaterials.isEarthbendable(user, ground)) {
          return false;
        }
      }
      center = ground.center();
      int opened = 0;
      for (int x = -3; x <= 3; x++) {
        for (int z = -3; z <= 3; z++) {
          if (x * x + z * z > 10) {
            continue;
          }
          for (int y = 0; y >= -4; y--) {
            Block b = ground.offset(x, y, z);
            if (!EarthMaterials.isEarthbendable(user, b) || !user.canBuild(b)
              || b.center().distanceSq(user.location()) < 4) {
              break;
            }
            TempBlock tb = TempBlock.air().duration(5000).ability(this).build(b).orElse(null);
            if (tb != null) {
              opened++;
              if (y == 0) {
                top.add(tb);
              }
            }
          }
        }
      }
      if (opened == 0) {
        return false;
      }
      user.world().blockAt(center).type().asBlockCrumbleParticle(center.add(0, 1, 0)).count(40).offset(2).spawn(user.world());
      SoundEffect.EARTH.play(user.world(), center);
      return true;
    }

    @Override
    public UpdateResult update() {
      ticks++;
      if (ticks < 25) {
        for (Entity e : user.world().nearbyEntities(center, 4.5)) {
          if (K.living(e) && !e.uuid().equals(user.uuid())) {
            trapped.add(e.uuid());
            e.applyVelocity(this, Vector3d.of(0, -0.6, 0));
          }
        }
        return UpdateResult.CONTINUE;
      }
      if (ticks == 25) {
        top.forEach(TempBlock::revert);
        SoundEffect.EARTH.play(user.world(), center);
        for (Entity e : user.world().nearbyEntities(center.subtract(0, 2, 0), 5)) {
          if (trapped.contains(e.uuid())) {
            e.damage(8, user, description());
            K.potion(e, PotionEffect.SLOWNESS, 60, 4);
            e.velocity(Vector3d.ZERO);
          }
        }
      }
      return ticks > 70 ? UpdateResult.REMOVE : UpdateResult.CONTINUE;
    }
  }

  /** Inferno (fire): a steerable tornado of fire that drags people in and burns them. */
  static final class Inferno extends K.Base {
    private Vector3d base;
    private long start;
    private int ticks;
    private final Map<UUID, Integer> lastHit = new HashMap<>();

    Inferno(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (K.first(user, Inferno.class).isPresent()) {
        return false;
      }
      Vector3d flat = user.direction().withY(0);
      flat = flat.lengthSq() < 1e-4 ? Vector3d.PLUS_I : flat.normalize();
      base = user.location().add(flat.multiply(3));
      start = System.currentTimeMillis();
      SoundEffect.FIRE.play(user.world(), base);
      return true;
    }

    @Override
    public UpdateResult update() {
      if (System.currentTimeMillis() - start > 8000) {
        return UpdateResult.REMOVE;
      }
      ticks++;
      Vector3d goal = K.target(user, 30).withY(base.y());
      Vector3d step = goal.subtract(base);
      if (step.lengthSq() > 0.09) {
        step = step.normalize().multiply(0.3);
      }
      Vector3d next = base.add(step);
      if (user.world().blockAt(next).type().isCollidable()) {
        next = next.add(0, 1, 0);
      } else if (!user.world().blockAt(next).offset(0, -1, 0).type().isCollidable()) {
        next = next.add(0, -1, 0);
      }
      if (!user.world().blockAt(next).type().isCollidable()) {
        base = next;
      }
      for (int i = 0; i < 8; i++) {
        double h = i * 0.9;
        double r = 0.5 + h * 0.4;
        double a = Math.toRadians(ticks * 30 + i * 45);
        Fire.fire(user, base.add(Math.cos(a) * r, h, Math.sin(a) * r), 3, 0.1);
      }
      if (ticks % 5 == 0) {
        SoundEffect.FIRE.play(user.world(), base);
      }
      for (Entity e : user.world().nearbyEntities(base.add(0, 3, 0), 4.5)) {
        if (e.uuid().equals(user.uuid())) {
          continue;
        }
        Vector3d toCenter = base.subtract(e.location()).withY(0);
        Vector3d tangent = toCenter.lengthSq() < 0.01 ? Vector3d.ZERO : toCenter.normalize().cross(Vector3d.PLUS_J);
        e.applyVelocity(this, tangent.multiply(0.4).add(toCenter.multiply(0.12)).withY(0.25));
        Integer last = lastHit.get(e.uuid());
        if (K.living(e) && (last == null || ticks - last >= 10)) {
          lastHit.put(e.uuid(), ticks);
          e.damage(2, user, description());
          BendingEffect.FIRE_TICK.apply(user, e);
        }
      }
      return UpdateResult.CONTINUE;
    }
  }

  /** CometStrike (fire): charge, then call down a burning comet where you're looking. */
  static final class CometStrike extends Charged {
    private Vector3d target;
    private Vector3d pos;
    private Vector3d vel;

    CometStrike(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      return K.first(user, CometStrike.class).isEmpty();
    }

    @Override
    void chargeFx(boolean ready) {
      Fire.fire(user, user.handSide(true), ready ? 6 : 2, 0.15);
    }

    @Override
    boolean release() {
      target = K.target(user, 40);
      Vector3d back = user.direction().withY(0);
      back = back.lengthSq() < 1e-4 ? Vector3d.ZERO : back.normalize().multiply(-10);
      pos = target.add(back).add(0, 25, 0);
      vel = target.subtract(pos).normalize().multiply(1.4);
      SoundEffect.FIRE.play(user.world(), user.location());
      return true;
    }

    @Override
    UpdateResult fired() {
      for (int i = 0; i < 2; i++) {
        pos = pos.add(vel);
        Fire.fire(user, pos, 12, 0.6);
        Particle.LARGE_SMOKE.builder(pos.subtract(vel)).count(4).offset(0.4).spawn(user.world());
        Block b = user.world().blockAt(pos);
        if (b.type().isCollidable() || pos.distanceSq(target) < 1.5 || pos.y() < target.y() - 1) {
          impact();
          return UpdateResult.REMOVE;
        }
      }
      return UpdateResult.CONTINUE;
    }

    private void impact() {
      Particle.EXPLOSION_EMITTER.builder(pos).count(1).spawn(user.world());
      Fire.fire(user, pos, 60, 2.5);
      SoundEffect.EXPLOSION.play(user.world(), pos);
      for (Entity e : user.world().nearbyEntities(pos, 5)) {
        double dist = Math.sqrt(e.center().distanceSq(pos));
        double power = Math.max(0.3, 1 - dist / 5);
        Vector3d out = e.center().subtract(pos);
        out = out.lengthSq() < 1e-4 ? Vector3d.PLUS_J : out.normalize();
        e.applyVelocity(this, out.multiply(1.5 * power).add(0, 0.6, 0));
        if (K.living(e) && !e.uuid().equals(user.uuid())) {
          e.damage(10 * power, user, description());
          BendingEffect.FIRE_TICK.apply(user, e);
        }
      }
      for (Block b : user.world().nearbyBlocks(pos, 3, MaterialUtil::isIgnitable)) {
        if (user.canBuild(b) && Math.random() < 0.4) {
          TempBlock.fire().duration(BendingProperties.instance().fireRevertTime()).ability(this).build(b);
        }
      }
    }
  }
}
