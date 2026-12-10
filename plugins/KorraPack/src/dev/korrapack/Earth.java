package dev.korrapack;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.Activation;
import me.moros.bending.api.ability.Updatable.UpdateResult;
import me.moros.bending.api.platform.Platform;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.block.BlockType;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.entity.EntityProperties;
import me.moros.bending.api.platform.item.Item;
import me.moros.bending.api.platform.item.ItemSnapshot;
import me.moros.bending.api.platform.item.PlayerInventory;
import me.moros.bending.api.platform.particle.ParticleBuilder;
import me.moros.bending.api.platform.potion.PotionEffect;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.temporal.TempLight;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.BendingEffect;
import me.moros.bending.api.util.material.EarthMaterials;
import me.moros.bending.api.util.material.MaterialUtil;
import me.moros.math.Vector3d;
import me.moros.math.VectorUtil;

final class Earth {
  private Earth() {
  }

  /** A head that travels along the ground. Returns false when it can't continue. */
  static final class GroundLine {
    final User user;
    Vector3d head;
    final Vector3d dir;
    double travelled;
    final double range;
    BlockType groundType = BlockType.DIRT;

    GroundLine(User user, Vector3d dir, double range) {
      this.user = user;
      Vector3d flat = dir.withY(0);
      this.dir = flat.lengthSq() < 1e-4 ? Vector3d.ZERO : flat.normalize();
      this.head = user.location().add(this.dir);
      this.range = range;
    }

    boolean step() {
      travelled += 1;
      if (travelled > range) {
        return false;
      }
      Vector3d next = head.add(dir);
      Block at = user.world().blockAt(next);
      if (!K.isOpen(at)) {
        next = next.add(0, 1, 0);
        if (!K.isOpen(user.world().blockAt(next))) {
          return false;
        }
      } else if (K.isOpen(at.offset(0, -1, 0))) {
        next = next.add(0, -1, 0);
      }
      Block ground = user.world().blockAt(next).offset(0, -1, 0);
      if (!EarthMaterials.isEarthbendable(user, ground) || !user.canBuild(ground)) {
        return false;
      }
      groundType = ground.type();
      head = next;
      groundType.asBlockCrumbleParticle(head.add(0, 0.2, 0)).count(5).offset(0.25).spawn(user.world());
      return true;
    }
  }

  static boolean standingOnEarth(User user) {
    return EarthMaterials.isEarthbendable(user, user.block().offset(0, -1, 0));
  }

  /** EarthGrab: click to trap a target in the ground, sneak to drag them to you. */
  static final class EarthGrab extends K.Base {
    private GroundLine line;
    private boolean drag;

    EarthGrab(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (!standingOnEarth(user)) {
        return false;
      }
      drag = method == Activation.SNEAK;
      line = new GroundLine(user, user.direction(), 16);
      if (line.dir.lengthSq() < 0.01) {
        return false;
      }
      SoundEffect.EARTH.play(user.world(), user.location());
      cooldown(4000);
      return true;
    }

    @Override
    public UpdateResult update() {
      if (!line.step()) {
        return UpdateResult.REMOVE;
      }
      for (Entity e : user.world().nearbyEntities(line.head.add(0, 0.5, 0), 1.3)) {
        if (K.living(e) && !e.uuid().equals(user.uuid())) {
          if (drag) {
            K.push(this, e, user.location().subtract(e.location()).add(0, 0.6, 0), 1.5);
          } else {
            trap(e);
          }
          return UpdateResult.REMOVE;
        }
      }
      return UpdateResult.CONTINUE;
    }

    private void trap(Entity e) {
      e.velocity(Vector3d.ZERO);
      K.potion(e, PotionEffect.SLOWNESS, 70, 5);
      Block feet = e.block();
      int[][] around = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
      for (int[] o : around) {
        Block b = feet.offset(o[0], 0, o[1]);
        if (K.isOpen(b) && user.canBuild(b)) {
          K.temp(b, line.groundType, 3500, this);
        }
      }
      SoundEffect.EARTH.play(user.world(), e.location());
    }
  }

  /** EarthDome: click to cage a target in a dome of earth, sneak to shelter yourself. */
  static final class EarthDome extends K.Base {
    EarthDome(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Vector3d center;
      if (method == Activation.SNEAK) {
        if (!standingOnEarth(user)) {
          return false;
        }
        center = user.location();
      } else {
        Entity e = K.targetEntity(user, 12);
        if (e == null || !K.living(e) || !EarthMaterials.isEarthbendable(user, e.block().offset(0, -1, 0))) {
          return false;
        }
        center = e.location();
      }
      Block base = user.world().blockAt(center);
      BlockType type = base.offset(0, -1, 0).type();
      for (int x = -3; x <= 3; x++) {
        for (int y = 0; y <= 3; y++) {
          for (int z = -3; z <= 3; z++) {
            double d = Math.sqrt(x * x + y * y + z * z);
            if (d < 2.0 || d > 2.9) {
              continue;
            }
            Block b = base.offset(x, y, z);
            if (K.isOpen(b) && user.canBuild(b)) {
              K.temp(b, type, 8000, this);
            }
          }
        }
      }
      SoundEffect.EARTH.play(user.world(), center);
      cooldown(8000);
      return true;
    }

    @Override
    public UpdateResult update() {
      return UpdateResult.REMOVE;
    }
  }

  /** Ripple: send a wave through the ground that throws anyone it passes into the air. */
  static final class Ripple extends K.Base {
    private GroundLine line;
    private final Set<UUID> hit = new HashSet<>();

    Ripple(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (!standingOnEarth(user)) {
        return false;
      }
      line = new GroundLine(user, user.direction(), 16);
      if (line.dir.lengthSq() < 0.01) {
        return false;
      }
      cooldown(3000);
      return true;
    }

    @Override
    public UpdateResult update() {
      if (!line.step()) {
        return UpdateResult.REMOVE;
      }
      Block above = user.world().blockAt(line.head);
      if (K.isOpen(above) && user.canBuild(above)) {
        K.temp(above, line.groundType, 250, this);
      }
      SoundEffect.EARTH.play(user.world(), line.head);
      for (Entity e : user.world().nearbyEntities(line.head.add(0, 0.5, 0), 1.6)) {
        if (!e.uuid().equals(user.uuid()) && hit.add(e.uuid())) {
          e.damage(2, user, description());
          e.applyVelocity(this, Vector3d.of(0, 0.9, 0).add(line.dir.multiply(0.3)));
        }
      }
      return UpdateResult.CONTINUE;
    }
  }

  /** Tremorsense: feel the vibrations in the ground to reveal everyone standing on it. */
  static final class Tremorsense extends K.Base {
    Tremorsense(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (!standingOnEarth(user)) {
        return false;
      }
      for (Entity e : user.world().nearbyEntities(user.location(), 18)) {
        if (K.living(e) && !e.uuid().equals(user.uuid()) && e.isOnGround()) {
          K.potion(e, PotionEffect.GLOWING, 100, 0);
        }
      }
      Block below = user.block().offset(0, -1, 0);
      for (int i = 1; i <= 10; i++) {
        Block b = below.offset(0, -i, 0);
        if (b.type().isAir()) {
          ParticleBuilder.rgb(below.center().add(0, 1.1, 0), "6e4a2e").count(8).offset(0.3).spawn(user.world());
          break;
        }
      }
      if (user.world().lightLevel(user.location()) < 7) {
        TempLight.builder(12).duration(5000).build(user.block());
      }
      SoundEffect.EARTH.play(user.world(), user.location());
      cooldown(3000);
      return true;
    }

    @Override
    public UpdateResult update() {
      return UpdateResult.REMOVE;
    }
  }

  /** Extraction (metal): pull the metal right out of an ore block. */
  static final class Extraction extends K.Base {
    Extraction(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Block b = K.targetBlock(user, 6);
      String name = b.type().key().value();
      boolean metal = name.endsWith("iron_ore") || name.endsWith("gold_ore") || name.endsWith("copper_ore");
      if (!metal || !user.canBuild(b) || TempBlock.MANAGER.isTemp(b)) {
        return false;
      }
      Collection<ItemSnapshot> drops = Platform.instance().factory().calculateOptimalOreDrops(b);
      b.setType(name.startsWith("deepslate") ? BlockType.DEEPSLATE : (name.startsWith("nether") ? BlockType.NETHERRACK : BlockType.STONE));
      int times = Math.random() < 0.3 ? 2 : 1;
      for (int i = 0; i < times; i++) {
        for (ItemSnapshot item : drops) {
          user.world().dropItem(b.center(), item);
        }
      }
      SoundEffect.METAL.play(user.world(), b.center());
      cooldown(2000);
      return true;
    }

    @Override
    public UpdateResult update() {
      return UpdateResult.REMOVE;
    }
  }

  /** MetalClips (metal): throw iron clips (uses iron ingots). Four clips lets you drag the target while sneaking. */
  static final class MetalClips extends K.Base {
    private final List<K.Shot> shots = new ArrayList<>();
    private final Map<UUID, Integer> clips = new HashMap<>();
    private Entity target;
    private long lastThrow;

    MetalClips(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Optional<MetalClips> existing = K.first(user, MetalClips.class);
      if (existing.isPresent()) {
        if (method == Activation.ATTACK) {
          existing.get().throwClip();
        }
        return false;
      }
      if (method != Activation.ATTACK) {
        return false;
      }
      return throwClip();
    }

    private boolean throwClip() {
      long now = System.currentTimeMillis();
      if (now - lastThrow < 700) {
        return false;
      }
      if (user.inventory() instanceof PlayerInventory inv) {
        if (!inv.has(Item.IRON_INGOT)) {
          return false;
        }
        inv.remove(Item.IRON_INGOT);
      }
      lastThrow = now;
      shots.add(new K.Shot(user, user.eyeLocation(), user.direction(), 20, 1.5, 0.6,
        loc -> BlockType.IRON_BLOCK.asParticle(loc).count(2).offset(0.05).spawn(user.world()),
        e -> {
          if (K.living(e)) {
            int count = clips.merge(e.uuid(), 1, Integer::sum);
            target = e;
            e.damage(1, user, description());
            K.potion(e, PotionEffect.SLOWNESS, 100, Math.min(count, 3) - 1);
            if (count >= 4) {
              K.potion(e, PotionEffect.WEAKNESS, 100, 1);
            }
            SoundEffect.METAL.play(user.world(), e.location());
          }
          return true;
        },
        b -> true));
      return true;
    }

    @Override
    public UpdateResult update() {
      shots.removeIf(s -> s.update() == UpdateResult.REMOVE);
      if (target != null && target.valid() && user.sneaking() && clips.getOrDefault(target.uuid(), 0) >= 4
        && target.world().equals(user.world())) {
        Vector3d goal = user.eyeLocation().add(user.direction().multiply(4));
        Vector3d pull = goal.subtract(target.center());
        target.applyVelocity(this, pull.lengthSq() < 0.01 ? Vector3d.ZERO : pull.normalize().multiply(Math.min(1.0, pull.length() * 0.4)));
        target.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
        lastThrow = Math.max(lastThrow, System.currentTimeMillis() - 5000);
      }
      boolean expired = System.currentTimeMillis() - lastThrow > 10000;
      return expired && shots.isEmpty() ? UpdateResult.REMOVE : UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      cooldown(2000);
    }
  }

  /** LavaFlow (lava): hold sneak to melt the ground around you into lava, click to cool lava back into stone. */
  static final class LavaFlow extends K.Base {
    private long start;
    private double radius;
    private Block center;

    LavaFlow(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (method == Activation.ATTACK) {
        return cool();
      }
      if (K.first(user, LavaFlow.class).isPresent() || !standingOnEarth(user)) {
        return false;
      }
      center = user.block().offset(0, -1, 0);
      start = System.currentTimeMillis();
      radius = 1.5;
      return true;
    }

    private boolean cool() {
      Block target = K.targetBlock(user, 15);
      boolean any = false;
      for (Block b : user.world().nearbyBlocks(target.center(), 3.5, MaterialUtil::isLava)) {
        if (user.canBuild(b)) {
          TempBlock.builder(BlockType.STONE).duration(30000).build(b);
          any = true;
        }
      }
      if (any) {
        SoundEffect.LAVA_EXTINGUISH.play(user.world(), target.center());
        cooldown(3000);
      }
      return false;
    }

    @Override
    public UpdateResult update() {
      if (!user.sneaking() || System.currentTimeMillis() - start > 3000) {
        return UpdateResult.REMOVE;
      }
      radius = Math.min(5, radius + 0.15);
      for (Block b : user.world().nearbyBlocks(center.center(), radius,
        b -> b.blockY() == center.blockY() && EarthMaterials.isEarthbendable(user, b))) {
        if (b.center().distanceSq(user.location().withY(b.center().y())) < 2.5 * 2.5 || !user.canBuild(b)) {
          continue;
        }
        if (Math.random() < 0.25 && !TempBlock.MANAGER.isTemp(b)) {
          TempBlock.builder(BlockType.LAVA).duration(12000).ability(this).build(b);
          ParticleBuilder.fire(user, b.center().add(0, 0.6, 0)).count(1).spawn(user.world());
        }
      }
      return UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      cooldown(10000);
    }
  }

  /** LavaSurge (lava): fling a burst of molten rock from a lava or earth source. */
  static final class LavaSurge extends K.Base {
    private final List<Vector3d[]> fragments = new ArrayList<>();
    private final Set<UUID> hit = new HashSet<>();
    private double travelled;

    LavaSurge(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Block source = user.find(8, b -> MaterialUtil.isLava(b) || EarthMaterials.isLavaBendable(b));
      if (source == null) {
        return false;
      }
      Vector3d origin = source.center().add(0, 1, 0);
      Vector3d aim = K.target(user, 20).subtract(origin);
      aim = aim.lengthSq() < 0.01 ? user.direction() : aim.normalize();
      for (int i = -1; i <= 1; i++) {
        double a = Math.toRadians(i * 10);
        fragments.add(new Vector3d[]{origin, VectorUtil.rotateAroundAxisY(aim, Math.cos(a), Math.sin(a))});
      }
      SoundEffect.LAVA.play(user.world(), origin);
      cooldown(6000);
      return true;
    }

    @Override
    public UpdateResult update() {
      travelled += 0.9;
      if (travelled > 16 || fragments.isEmpty()) {
        return UpdateResult.REMOVE;
      }
      fragments.removeIf(f -> {
        Vector3d next = f[0].add(f[1].multiply(0.9));
        if (user.world().blockAt(next).type().isCollidable()) {
          return true;
        }
        f[0] = next;
        BlockType.MAGMA_BLOCK.asParticle(next).count(2).offset(0.15).spawn(user.world());
        ParticleBuilder.fire(user, next).count(2).offset(0.15).spawn(user.world());
        for (Entity e : user.world().nearbyEntities(next, 1.3)) {
          if (K.living(e) && !e.uuid().equals(user.uuid()) && hit.add(e.uuid())) {
            e.damage(3, user, description());
            BendingEffect.FIRE_TICK.apply(user, e);
            return true;
          }
        }
        return false;
      });
      return UpdateResult.CONTINUE;
    }
  }
}
