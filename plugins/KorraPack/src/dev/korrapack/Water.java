package dev.korrapack;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.Activation;
import me.moros.bending.api.ability.Updatable.UpdateResult;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.block.BlockType;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.potion.PotionEffect;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.BendingEffect;
import me.moros.bending.api.util.material.MaterialUtil;
import me.moros.bending.api.util.material.WaterMaterials;
import me.moros.math.Vector3d;

final class Water {
  private Water() {
  }

  static Block findWater(User user, double range) {
    if (user.inWater()) {
      return user.block();
    }
    Block found = user.find(range, WaterMaterials::isWaterBendable);
    if (found == null) {
      found = pull(user, range);
    }
    if (found == null) {
      found = Bottles.conjure(user);
    }
    if (found == null) {
      noWater(user);
    }
    return found;
  }

  /** Bendable water anywhere within range (no need to look at it) flows to a spot in front of you. */
  static Block pull(User user, double range) {
    return pull(user, range, false);
  }

  static Block pull(User user, double range, boolean ground) {
    java.util.List<Block> near = user.world().nearbyBlocks(user.location(), range, WaterMaterials::isWaterBendable, 1);
    if (near.isEmpty()) {
      return null;
    }
    Block spot = ground ? Bottles.groundSpot(user) : Bottles.spot(user);
    if (spot == null) {
      return null;
    }
    me.moros.bending.api.temporal.TempBlock.builder(BlockType.WATER).bendable(true).duration(10000).build(spot);
    Vector3d from = near.get(0).center();
    Vector3d to = spot.center();
    Vector3d step = to.subtract(from);
    int n = (int) Math.max(1, Math.ceil(step.length() / 0.6));
    step = step.multiply(1.0 / n);
    Vector3d at = from;
    for (int i = 0; i <= n; i++) {
      particles(user, BlockType.WATER, at, 2);
      at = at.add(step);
    }
    SoundEffect.WATER.play(user.world(), to);
    return spot;
  }

  static void noWater(User user) {
    user.sendActionBar(net.kyori.adventure.text.Component.text("No water nearby", net.kyori.adventure.text.format.NamedTextColor.AQUA));
  }

  /** Points of a flat disc facing a direction. */
  static List<Vector3d> disc(Vector3d center, Vector3d dir, double radius) {
    Vector3d side = dir.cross(Vector3d.PLUS_J);
    side = side.lengthSq() < 0.01 ? Vector3d.PLUS_I : side.normalize();
    Vector3d up = side.cross(dir).normalize();
    List<Vector3d> out = new ArrayList<>();
    for (double a = -radius; a <= radius; a += 0.9) {
      for (double b = -radius; b <= radius; b += 0.9) {
        if (a * a + b * b <= radius * radius + 0.01) {
          out.add(center.add(side.multiply(a)).add(up.multiply(b)));
        }
      }
    }
    return out;
  }

  static void particles(User user, BlockType type, Vector3d at, int count) {
    type.asParticle(at).count(count).offset(0.2).spawn(user.world());
  }

  /** Surge: click to send a wave from a water source, hold sneak for a water shield. */
  static final class Surge extends K.Base {
    private boolean wall;
    private Vector3d head;
    private Vector3d dir;
    private double travelled;
    private long start;
    private final Set<UUID> hit = new HashSet<>();

    Surge(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (K.first(user, Surge.class).isPresent()) {
        return false;
      }
      Block source = findWater(user, 8);
      if (source == null) {
        return false;
      }
      start = System.currentTimeMillis();
      wall = method == Activation.SNEAK;
      if (wall) {
        return true;
      }
      head = source.center();
      dir = K.target(user, 20).subtract(head);
      if (dir.lengthSq() < 0.01) {
        dir = user.direction();
      }
      dir = dir.normalize();
      SoundEffect.WATER.play(user.world(), head);
      return true;
    }

    @Override
    public UpdateResult update() {
      return wall ? updateWall() : updateWave();
    }

    private UpdateResult updateWave() {
      travelled += 0.8;
      if (travelled > 20) {
        return UpdateResult.REMOVE;
      }
      head = head.add(dir.multiply(0.8));
      double radius = Math.min(2.0, 0.6 + travelled * 0.15);
      for (Vector3d p : disc(head, dir, radius)) {
        Block b = user.world().blockAt(p);
        if (K.isOpen(b) && user.canBuild(b)) {
          TempBlock.water().duration(300).ability(this).build(b);
        }
      }
      for (Entity e : user.world().nearbyEntities(head, radius + 0.6)) {
        if (!e.uuid().equals(user.uuid())) {
          K.push(this, e, dir.add(0, 0.2, 0), 1.2);
          BendingEffect.FIRE_TICK.reset(e);
          if (hit.add(e.uuid())) {
            e.damage(1, user, description());
          }
        }
      }
      return UpdateResult.CONTINUE;
    }

    private UpdateResult updateWall() {
      if (!user.sneaking() || System.currentTimeMillis() - start > 8000) {
        return UpdateResult.REMOVE;
      }
      Vector3d center = user.eyeLocation().add(user.direction().multiply(3));
      for (Vector3d p : disc(center, user.direction(), 2.0)) {
        Block b = user.world().blockAt(p);
        if (K.isOpen(b) && user.canBuild(b)) {
          TempBlock.water().duration(200).ability(this).build(b);
        }
      }
      for (Entity e : user.world().nearbyEntities(center, 2.6)) {
        if (!e.uuid().equals(user.uuid())) {
          if (e.isProjectile()) {
            e.remove();
          } else {
            K.push(this, e, user.direction(), 0.6);
          }
        }
      }
      return UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      cooldown(wall ? 3000 : 1500);
    }
  }

  /** WaterArms: two arms of water; each click lashes out with one of them. */
  static final class WaterArms extends K.Base {
    private long start;
    private int uses;
    private boolean right;
    private boolean ended;
    private final List<K.Shot> lashes = new ArrayList<>();

    WaterArms(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Optional<WaterArms> existing = K.first(user, WaterArms.class);
      if (existing.isPresent()) {
        if (method == Activation.ATTACK) {
          existing.get().lash();
        } else if (method == Activation.SNEAK) {
          existing.get().ended = true;
        }
        return false;
      }
      if (method != Activation.SNEAK || findWater(user, 6) == null) {
        return false;
      }
      start = System.currentTimeMillis();
      SoundEffect.WATER.play(user.world(), user.location());
      return true;
    }

    private void lash() {
      if (uses >= 24) {
        return;
      }
      uses++;
      right = !right;
      Vector3d origin = user.handSide(right);
      lashes.add(new K.Shot(user, origin, user.direction(), 10, 2.0, 0.7,
        loc -> particles(user, BlockType.WATER, loc, 3),
        e -> {
          if (K.living(e)) {
            e.damage(2, user, description());
            K.push(this, e, user.direction().add(0, 0.2, 0), 0.8);
            BendingEffect.FIRE_TICK.reset(e);
          }
          return true;
        },
        b -> true));
      SoundEffect.WATER.play(user.world(), origin);
    }

    @Override
    public UpdateResult update() {
      lashes.removeIf(s -> s.update() == UpdateResult.REMOVE);
      if (ended || uses >= 24 || System.currentTimeMillis() - start > 30000) {
        return lashes.isEmpty() ? UpdateResult.REMOVE : UpdateResult.CONTINUE;
      }
      for (boolean side : new boolean[]{true, false}) {
        Vector3d shoulder = user.handSide(side);
        Vector3d reach = shoulder.subtract(user.location().withY(shoulder.y()));
        Vector3d tip = shoulder.add(reach.lengthSq() < 0.01 ? Vector3d.ZERO : reach.normalize().multiply(0.6)).add(user.direction().multiply(0.8));
        particles(user, BlockType.WATER, tip, 2);
      }
      return UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      cooldown(5000);
    }
  }

  /** IceBlast: sneak to pick an ice or water source, click to hurl a block of ice. */
  static final class IceBlast extends K.Base {
    private Block source;
    private boolean launched;
    private long start;
    private Vector3d pos;
    private Vector3d dir;
    private double travelled;
    private TempBlock current;

    IceBlast(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Optional<IceBlast> existing = K.first(user, IceBlast.class);
      if (method == Activation.ATTACK) {
        existing.ifPresent(IceBlast::launch);
        return false;
      }
      Block found = user.find(10, WaterMaterials::isWaterOrIceBendable);
      if (found == null) {
        found = Bottles.conjure(user);
      }
      if (found == null) {
        return false;
      }
      existing.filter(i -> !i.launched).ifPresent(i -> K.manager(user).destroyInstance(i));
      source = found;
      start = System.currentTimeMillis();
      return true;
    }

    private void launch() {
      if (launched) {
        return;
      }
      launched = true;
      pos = source.center();
      dir = K.target(user, 25).subtract(pos);
      dir = dir.lengthSq() < 0.01 ? user.direction() : dir.normalize();
      if (WaterMaterials.isIceBendable(source) && user.canBuild(source)) {
        TempBlock.air().duration(10000).build(source);
      }
      SoundEffect.ICE.play(user.world(), pos);
    }

    @Override
    public UpdateResult update() {
      if (!launched) {
        if (System.currentTimeMillis() - start > 15000 || source.center().distanceSq(user.location()) > 14 * 14) {
          return UpdateResult.REMOVE;
        }
        particles(user, BlockType.ICE, source.center().add(0, 0.7, 0), 1);
        return UpdateResult.CONTINUE;
      }
      revert();
      travelled += 1;
      if (travelled > 25) {
        return UpdateResult.REMOVE;
      }
      pos = pos.add(dir);
      Block b = user.world().blockAt(pos);
      if (!K.isOpen(b) || !user.canBuild(b)) {
        shatter();
        return UpdateResult.REMOVE;
      }
      current = TempBlock.ice().duration(1000).ability(this).build(b).orElse(null);
      for (Entity e : user.world().nearbyEntities(pos, 1.3)) {
        if (K.living(e) && !e.uuid().equals(user.uuid())) {
          e.damage(3, user, description());
          K.potion(e, PotionEffect.SLOWNESS, 60, 2);
          BendingEffect.FROST_TICK.apply(user, e);
          shatter();
          return UpdateResult.REMOVE;
        }
      }
      return UpdateResult.CONTINUE;
    }

    private void shatter() {
      particles(user, BlockType.ICE, pos, 12);
      SoundEffect.ICE.play(user.world(), pos);
    }

    private void revert() {
      if (current != null) {
        current.revert();
        current = null;
      }
    }

    @Override
    public void onDestroy() {
      revert();
      if (launched) {
        cooldown(1500);
      }
    }
  }

  /** IceBullet (combo): keep sneaking to fire a rapid stream of ice shards. */
  static final class IceBullet extends K.Base {
    private long start;
    private int ticks;
    private final List<K.Shot> shards = new ArrayList<>();

    IceBullet(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      start = System.currentTimeMillis();
      suppress("WaterBubble", "IceBlast");
      cooldown(10000);
      return true;
    }

    @Override
    public UpdateResult update() {
      killSuppressed();
      shards.removeIf(s -> s.update() == UpdateResult.REMOVE);
      boolean firing = user.sneaking() && System.currentTimeMillis() - start < 5000;
      if (firing && ticks++ % 4 == 0) {
        shards.add(new K.Shot(user, user.eyeLocation(), user.direction(), 20, 1.6, 0.5,
          loc -> particles(user, BlockType.ICE, loc, 2),
          e -> {
            if (K.living(e)) {
              e.damage(1, user, description());
              K.potion(e, PotionEffect.SLOWNESS, 40, 0);
              BendingEffect.FROST_TICK.apply(user, e);
            }
            return true;
          },
          b -> true));
        SoundEffect.ICE.play(user.world(), user.eyeLocation());
      }
      return firing || !shards.isEmpty() ? UpdateResult.CONTINUE : UpdateResult.REMOVE;
    }
  }

  /** IceWave (combo): a freezing wave that traps whoever it hits in ice. */
  static final class IceWave extends K.Base {
    private Vector3d head;
    private Vector3d dir;
    private double travelled;
    private final Set<UUID> frozen = new HashSet<>();

    IceWave(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      dir = user.direction();
      head = user.eyeLocation().add(dir.multiply(1.5));
      suppress("Surge", "PhaseChange");
      cooldown(12000);
      SoundEffect.ICE.play(user.world(), head);
      return true;
    }

    @Override
    public UpdateResult update() {
      killSuppressed();
      travelled += 0.9;
      if (travelled > 18) {
        return UpdateResult.REMOVE;
      }
      head = head.add(dir.multiply(0.9));
      if (user.world().blockAt(head).type().isCollidable()) {
        return UpdateResult.REMOVE;
      }
      for (Vector3d p : disc(head, dir, 1.6)) {
        particles(user, BlockType.ICE, p, 1);
        Block b = user.world().blockAt(p);
        if (K.isOpen(b) && user.canBuild(b) && Math.random() < 0.3) {
          TempBlock.builder(BlockType.PACKED_ICE).duration(250).ability(this).build(b);
        }
      }
      for (Entity e : user.world().nearbyEntities(head, 2.2)) {
        if (K.living(e) && !e.uuid().equals(user.uuid()) && frozen.add(e.uuid())) {
          freeze(e);
        }
      }
      return UpdateResult.CONTINUE;
    }

    private void freeze(Entity e) {
      e.damage(2, user, description());
      e.velocity(Vector3d.ZERO);
      K.potion(e, PotionEffect.SLOWNESS, 70, 4);
      BendingEffect.FROST_TICK.apply(user, e);
      Block feet = e.block();
      int[][] around = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
      for (int y = 0; y <= 1; y++) {
        for (int[] o : around) {
          Block b = feet.offset(o[0], y, o[1]);
          if (K.isOpen(b) && user.canBuild(b)) {
            TempBlock.ice().duration(3500).ability(this).build(b);
          }
        }
      }
      Block top = feet.offset(0, 2, 0);
      if (K.isOpen(top) && user.canBuild(top)) {
        TempBlock.ice().duration(3500).ability(this).build(top);
      }
    }
  }
}
