package dev.korrapack;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.Activation;
import me.moros.bending.api.ability.Updatable.UpdateResult;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.block.BlockType;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.entity.EntityProperties;
import me.moros.bending.api.platform.item.Item;
import me.moros.bending.api.platform.item.ItemSnapshot;
import me.moros.bending.api.platform.item.PlayerInventory;
import me.moros.bending.api.platform.potion.PotionEffect;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.BendingEffect;
import me.moros.bending.api.util.material.EarthMaterials;
import me.moros.math.Vector3d;
import me.moros.math.VectorUtil;

/** One new show move per element: Glider, IceSlide, Earthquake, FireWhip. */
final class Extra {
  private Extra() {
  }

  /** Glider (air): hold a breeze rod in this slot and sneak while falling to glide like Aang. */
  static final class Glider extends K.Base {
    Glider(AbilityDescription desc) {
      super(desc);
    }

    static boolean holdingRod(User user) {
      if (!(user.inventory() instanceof PlayerInventory)) {
        return true;
      }
      ItemSnapshot item = user.inventory().itemInMainHand();
      return item != null && !item.isEmpty() && item.type() == Item.BREEZE_ROD;
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (user.isOnGround() || !holdingRod(user) || K.first(user, Glider.class).isPresent()) {
        return false;
      }
      SoundEffect.AIR.play(user.world(), user.location());
      return true;
    }

    @Override
    public UpdateResult update() {
      if (!user.sneaking() || user.isOnGround() || user.inWater() || !holdingRod(user)) {
        return UpdateResult.REMOVE;
      }
      Vector3d look = user.direction();
      Vector3d flat = look.withY(0);
      flat = flat.lengthSq() < 1e-4 ? Vector3d.ZERO : flat.normalize();
      double fall = Math.max(user.velocity().y(), -0.12);
      if (look.y() < -0.5) {
        fall = Math.max(user.velocity().y(), -0.6);
      }
      user.applyVelocity(this, flat.multiply(0.65).withY(fall));
      user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
      Air.airParticles(user, user.location().add(0, 2.1, 0), 2, 0.4);
      return UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      cooldown(500);
    }
  }

  /** IceSlide (water): hold sneak near water to freeze a path under your feet and skate on it. */
  static final class IceSlide extends K.Base {
    private long start;

    IceSlide(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (K.first(user, IceSlide.class).isPresent() || Water.findWater(user, 8) == null) {
        return false;
      }
      start = System.currentTimeMillis();
      SoundEffect.ICE.play(user.world(), user.location());
      return true;
    }

    @Override
    public UpdateResult update() {
      if (!user.sneaking() || System.currentTimeMillis() - start > 6000) {
        return UpdateResult.REMOVE;
      }
      Vector3d flat = user.direction().withY(0);
      if (flat.lengthSq() < 1e-4) {
        return UpdateResult.CONTINUE;
      }
      flat = flat.normalize();
      Block below = user.block().offset(0, -1, 0);
      for (int dx = -1; dx <= 1; dx++) {
        for (int dz = -1; dz <= 1; dz++) {
          freeze(below.offset(dx, 0, dz));
        }
      }
      Block ahead = user.world().blockAt(user.location().add(flat.multiply(1.5))).offset(0, -1, 0);
      freeze(ahead);
      double y = user.velocity().y();
      user.applyVelocity(this, flat.multiply(0.75).withY(Math.max(y, -0.08)));
      user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
      Water.particles(user, BlockType.ICE, user.location(), 2);
      return UpdateResult.CONTINUE;
    }

    private void freeze(Block b) {
      if (!user.canBuild(b)) {
        return;
      }
      if (b.type() == BlockType.WATER || b.type().isAir() || EarthMaterials.isEarthOrSand(b)) {
        TempBlock.builder(BlockType.PACKED_ICE).duration(3000).ability(this).build(b);
      }
    }

    @Override
    public void onDestroy() {
      cooldown(4000);
    }
  }

  /** Earthquake (earth): King Bumi style. A shockwave ripples out around you, throwing everyone on the ground. */
  static final class Earthquake extends K.Base {
    private Block center;
    private double radius;
    private final Set<UUID> hit = new HashSet<>();

    Earthquake(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (!Earth.standingOnEarth(user)) {
        return false;
      }
      center = user.block().offset(0, -1, 0);
      radius = 1;
      SoundEffect.EARTH.play(user.world(), user.location());
      cooldown(8000);
      return true;
    }

    @Override
    public UpdateResult update() {
      radius += 0.5;
      if (radius > 12) {
        return UpdateResult.REMOVE;
      }
      for (Vector3d v : VectorUtil.circle(Vector3d.PLUS_I.multiply(radius), Vector3d.PLUS_J, (int) (radius * 6))) {
        Vector3d at = center.center().add(v);
        Block ground = user.world().blockAt(at);
        for (int dy = 2; dy >= -2; dy--) {
          Block b = ground.offset(0, dy, 0);
          if (EarthMaterials.isEarthbendable(user, b) && K.isOpen(b.offset(0, 1, 0))) {
            b.type().asBlockCrumbleParticle(b.center().add(0, 0.6, 0)).count(2).offset(0.3).spawn(user.world());
            Block up = b.offset(0, 1, 0);
            if (Math.random() < 0.15 && user.canBuild(up)) {
              K.temp(up, b.type(), 300, this);
            }
            break;
          }
        }
      }
      if (((int) (radius * 2)) % 3 == 0) {
        SoundEffect.EARTH.play(user.world(), center.center());
      }
      for (Entity e : user.world().nearbyEntities(center.center(), radius + 1)) {
        if (!e.uuid().equals(user.uuid()) && e.isOnGround() && hit.add(e.uuid())) {
          e.damage(3, user, description());
          Vector3d out = e.location().subtract(center.center()).withY(0);
          out = out.lengthSq() < 1e-4 ? Vector3d.ZERO : out.normalize().multiply(0.4);
          e.applyVelocity(this, out.withY(0.7));
          K.potion(e, PotionEffect.NAUSEA, 100, 0);
        }
      }
      return UpdateResult.CONTINUE;
    }
  }

  /** FireWhip (fire): lash a long whip of fire in a wide arc in front of you. */
  static final class FireWhip extends K.Base {
    private int tick;
    private Vector3d origin;
    private Vector3d dir;
    private final Set<UUID> hit = new HashSet<>();

    FireWhip(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      origin = user.eyeLocation().subtract(0, 0.3, 0);
      dir = user.direction();
      SoundEffect.FIRE.play(user.world(), origin);
      cooldown(2000);
      return true;
    }

    @Override
    public UpdateResult update() {
      tick++;
      if (tick > 8) {
        return UpdateResult.REMOVE;
      }
      double angle = Math.toRadians(60 - tick * 15);
      Vector3d swing = VectorUtil.rotateAroundAxisY(dir, Math.cos(angle), Math.sin(angle));
      for (double d = 1; d <= 9; d += 0.5) {
        Vector3d at = origin.add(swing.multiply(d)).add(0, Math.sin(d / 9 * Math.PI) * 0.6, 0);
        if (user.world().blockAt(at).type().isCollidable()) {
          break;
        }
        Fire.fire(user, at, 2, 0.08);
        for (Entity e : user.world().nearbyEntities(at, 1.0)) {
          if (K.living(e) && !e.uuid().equals(user.uuid()) && hit.add(e.uuid())) {
            e.damage(3, user, description());
            BendingEffect.FIRE_TICK.apply(user, e);
            K.push(this, e, swing.add(0, 0.3, 0), 0.7);
          }
        }
      }
      return UpdateResult.CONTINUE;
    }
  }
}
