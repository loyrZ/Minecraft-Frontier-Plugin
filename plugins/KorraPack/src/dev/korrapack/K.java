package dev.korrapack;

import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Predicate;

import me.moros.bending.api.ability.Ability;
import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.AbilityInstance;
import me.moros.bending.api.ability.common.basic.ParticleStream;
import me.moros.bending.api.collision.geometry.Ray;
import me.moros.bending.api.game.AbilityManager;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.block.BlockType;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.entity.EntityUtil;
import me.moros.bending.api.platform.entity.LivingEntity;
import me.moros.bending.api.platform.potion.PotionEffect;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.user.User;
import me.moros.math.Vector3d;

/** Shared helpers for KorraPack abilities. */
final class K {
  private K() {
  }

  static AbilityManager manager(User user) {
    return user.game().abilityManager(user.worldKey());
  }

  static <T extends Ability> Optional<T> first(User user, Class<T> type) {
    return manager(user).firstInstance(user, type);
  }

  static boolean living(Entity entity) {
    return entity instanceof LivingEntity;
  }

  static void potion(Entity entity, PotionEffect effect, int ticks, int amplifier) {
    EntityUtil.tryAddPotion(entity, effect, ticks, amplifier);
  }

  static Entity targetEntity(User user, double range) {
    return user.rayTrace(range).raySize(0.6).filterForUser(user).cast(user.world()).entity();
  }

  static Block targetBlock(User user, double range) {
    return user.rayTrace(range).blocks(user.world()).block();
  }

  static Vector3d target(User user, double range) {
    return user.rayTrace(range).filterForUser(user).cast(user.world()).position();
  }

  static Optional<TempBlock> temp(Block block, BlockType type, long ms, Ability ability) {
    return TempBlock.builder(type).duration(ms).ability(ability).build(block);
  }

  static boolean isOpen(Block block) {
    return block.type().isAir() || (!block.type().isCollidable() && !block.type().isLiquid());
  }

  /** Pushes an entity along a direction. */
  static void push(Ability ability, Entity entity, Vector3d dir, double power) {
    entity.applyVelocity(ability, dir.normalize().multiply(power));
  }

  /** A basic particle projectile with callbacks. */
  static final class Shot extends ParticleStream {
    private final Consumer<Vector3d> renderer;
    private final Predicate<Entity> entityHit;
    private final Predicate<Block> blockHit;

    Shot(User user, Vector3d origin, Vector3d dir, double range, double speed, double radius,
         Consumer<Vector3d> renderer, Predicate<Entity> entityHit, Predicate<Block> blockHit) {
      super(user, Ray.of(origin, dir.normalize().multiply(range)), speed, radius);
      this.renderer = renderer;
      this.entityHit = entityHit;
      this.blockHit = blockHit;
    }

    @Override
    public void render(Vector3d location) {
      renderer.accept(location);
    }

    @Override
    public boolean onEntityHit(Entity entity) {
      return entityHit.test(entity);
    }

    @Override
    public boolean onBlockHit(Block block) {
      return blockHit.test(block);
    }
  }

  /** Base class with no-op config. */
  abstract static class Base extends AbilityInstance {
    protected Base(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public void loadConfig() {
    }

    protected void cooldown(long ms) {
      user.addCooldown(description(), ms);
    }

    private java.util.Set<String> suppressed = java.util.Set.of();

    /** Combo parts that Bending also fires on the last key press. These get shut down while the combo runs. */
    protected void suppress(String... names) {
      java.util.Set<String> set = new java.util.HashSet<>();
      for (String n : names) {
        set.add(n.toLowerCase(java.util.Locale.ROOT));
      }
      suppressed = set;
    }

    protected void killSuppressed() {
      if (!suppressed.isEmpty()) {
        manager(user).destroyUserInstances(user, a -> a != this && suppressed.contains(a.description().key().value()));
      }
    }
  }
}
