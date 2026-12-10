package dev.korrapack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.Activation;
import me.moros.bending.api.ability.Updatable.UpdateResult;
import me.moros.bending.api.platform.Platform;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.block.BlockTag;
import me.moros.bending.api.platform.block.BlockType;
import me.moros.bending.api.platform.entity.Entity;
import me.moros.bending.api.platform.entity.EntityProperties;
import me.moros.bending.api.platform.entity.LivingEntity;
import me.moros.bending.api.platform.item.Item;
import me.moros.bending.api.platform.item.ItemSnapshot;
import me.moros.bending.api.platform.particle.Particle;
import me.moros.bending.api.platform.potion.PotionEffect;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.temporal.TempLight;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.BendingEffect;
import me.moros.bending.api.util.material.EarthMaterials;
import me.moros.bending.api.util.material.MaterialUtil;
import me.moros.bending.api.util.material.WaterMaterials;
import me.moros.math.Vector3d;
import net.kyori.adventure.key.Key;

/** Utility / support moves: AirCushion, GaleHarvest, HealingRain, Purify, EarthSpout, EarthBridge, Forge, Hearth. */
final class Utility {
  private Utility() {
  }

  static Block nearbyWater(User user, double radius) {
    if (user.inWater()) {
      return user.block();
    }
    List<Block> found = user.world().nearbyBlocks(user.location(), radius, WaterMaterials::isWaterBendable, 1);
    Block b = found.isEmpty() ? Bottles.conjure(user) : found.get(0);
    if (b == null) {
      Water.noWater(user);
    }
    return b;
  }

  /** Instant abilities: do the work in activate, then end on the first tick. */
  abstract static class Instant extends K.Base {
    Instant(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public UpdateResult update() {
      return UpdateResult.REMOVE;
    }
  }

  // ------------------------------------------------------------------ AIR

  /** AirCushion: catch whoever you're looking at (or yourself) so they float down safely. */
  static final class AirCushion extends Instant {
    AirCushion(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Entity target = K.targetEntity(user, 25);
      Entity center = target != null && K.living(target) ? target : user;
      for (Entity e : user.world().nearbyEntities(center.location(), 3)) {
        if (K.living(e)) {
          K.potion(e, PotionEffect.SLOW_FALLING, 160, 0);
          e.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
          Air.airParticles(user, e.location(), 15, 0.6);
        }
      }
      SoundEffect.AIR.play(user.world(), center.location());
      return true;
    }
  }

  /** GaleHarvest: a gust that clears leaves and plants in front of you. They drop like you broke them. */
  static final class GaleHarvest extends Instant {
    GaleHarvest(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Vector3d eye = user.eyeLocation();
      Vector3d dir = user.direction();
      int broken = 0;
      for (Block b : user.world().nearbyBlocks(eye.add(dir.multiply(5)), 6)) {
        if (broken >= 150) {
          break;
        }
        boolean plant = BlockTag.LEAVES.isTagged(b) || MaterialUtil.BREAKABLE_PLANTS.isTagged(b);
        if (!plant || BlockTag.CROPS.isTagged(b) || TempBlock.MANAGER.isTemp(b) || !user.canBuild(b)) {
          continue;
        }
        Vector3d to = b.center().subtract(eye);
        if (to.lengthSq() > 121 || to.normalize().dot(dir) < 0.7) {
          continue;
        }
        if (user.world().breakNaturally(b.blockX(), b.blockY(), b.blockZ())) {
          broken++;
          if (broken % 4 == 0) {
            Air.airParticles(user, b.center(), 2, 0.3);
          }
        }
      }
      for (double d = 1; d < 10; d += 1) {
        Air.airParticles(user, eye.add(dir.multiply(d)), 4, 0.5);
      }
      SoundEffect.AIR_FAST.play(user.world(), eye);
      return true;
    }
  }

  // ------------------------------------------------------------------ WATER

  /** HealingRain: call a rain cloud that heals everyone under it. Needs water nearby. */
  static final class HealingRain extends K.Base {
    private Vector3d center;
    private int ticks;

    HealingRain(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (nearbyWater(user, 12) == null) {
        return false;
      }
      K.first(user, HealingRain.class).ifPresent(r -> K.manager(user).destroyInstance(r));
      center = K.target(user, 15);
      SoundEffect.WATER.play(user.world(), center);
      return true;
    }

    @Override
    public UpdateResult update() {
      ticks++;
      if (ticks > 160) {
        return UpdateResult.REMOVE;
      }
      Vector3d cloud = center.add(0, 4, 0);
      Particle.CLOUD.builder(cloud).count(10).offset(2.5, 0.3, 2.5).spawn(user.world());
      Particle.FALLING_WATER.builder(cloud.subtract(0, 0.5, 0)).count(12).offset(3, 0.2, 3).spawn(user.world());
      if (ticks % 20 == 0) {
        for (Entity e : user.world().nearbyEntities(center, 4.5)) {
          if (K.living(e)) {
            K.potion(e, PotionEffect.REGENERATION, 50, 1);
            BendingEffect.FIRE_TICK.reset(e);
            Particle.HAPPY_VILLAGER.builder(e.center()).count(3).offset(0.3).spawn(user.world());
          }
        }
      }
      return UpdateResult.CONTINUE;
    }
  }

  /** Purify: wash poison, wither and other bad effects off yourself and everyone near you. */
  static final class Purify extends Instant {
    private static final PotionEffect[] BAD = {
      PotionEffect.POISON, PotionEffect.WITHER, PotionEffect.SLOWNESS, PotionEffect.WEAKNESS,
      PotionEffect.BLINDNESS, PotionEffect.NAUSEA, PotionEffect.MINING_FATIGUE, PotionEffect.HUNGER,
      PotionEffect.DARKNESS, PotionEffect.LEVITATION
    };

    Purify(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      for (Entity e : user.world().nearbyEntities(user.location(), 6)) {
        if (e instanceof LivingEntity living) {
          for (PotionEffect bad : BAD) {
            living.removePotion(bad);
          }
          BendingEffect.FIRE_TICK.reset(e);
          Particle.SPLASH.builder(e.center()).count(15).offset(0.4).spawn(user.world());
        }
      }
      SoundEffect.WATER.play(user.world(), user.location());
      return true;
    }
  }

  // ------------------------------------------------------------------ EARTH

  /** EarthSpout: ride a pillar of earth. Jump to climb, sneak to sink. Click again to drop it. */
  static final class EarthSpout extends K.Base {
    private static final int MAX_HEIGHT = 10;
    private boolean ended;
    private int sneakTicks;

    EarthSpout(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Optional<EarthSpout> existing = K.first(user, EarthSpout.class);
      if (existing.isPresent()) {
        existing.get().ended = true;
        return false;
      }
      if (ground() == null) {
        return false;
      }
      SoundEffect.EARTH.play(user.world(), user.location());
      return true;
    }

    private Block ground() {
      Block feet = user.block();
      for (int i = 1; i <= MAX_HEIGHT + 1; i++) {
        Block b = feet.offset(0, -i, 0);
        if (TempBlock.MANAGER.isTemp(b)) {
          continue;
        }
        if (b.type().isCollidable()) {
          return EarthMaterials.isEarthbendable(user, b) ? b : null;
        }
      }
      return null;
    }

    @Override
    public UpdateResult update() {
      if (ended) {
        return UpdateResult.REMOVE;
      }
      Block g = ground();
      if (g == null) {
        return UpdateResult.REMOVE;
      }
      int top = user.block().blockY() - 1;
      if (user.sneaking() && ++sneakTicks % 6 == 0 && top > g.blockY()) {
        Block under = user.world().blockAt(g.blockX(), top, g.blockZ());
        TempBlock.MANAGER.get(under).ifPresent(TempBlock::revert);
        top--;
      } else if (!user.sneaking()) {
        sneakTicks = 0;
      }
      for (int y = g.blockY() + 1; y <= top; y++) {
        Block b = user.world().blockAt(g.blockX(), y, g.blockZ());
        if (K.isOpen(b) || TempBlock.MANAGER.isTemp(b)) {
          TempBlock.builder(g.type()).duration(250).ability(this).build(b);
        } else {
          break;
        }
      }
      user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
      return UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      cooldown(1000);
    }
  }

  /** EarthBridge: raise a 3-wide walkway (or stairs, if you look up or down) in front of you. Lasts 1 minute. */
  static final class EarthBridge extends K.Base {
    private Vector3d flat;
    private Vector3d side;
    private double x;
    private double z;
    private int y;
    private double climb;
    private double slope;
    private int built;
    private BlockType type;

    EarthBridge(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      if (!Earth.standingOnEarth(user)) {
        return false;
      }
      Vector3d dir = user.direction();
      Vector3d f = dir.withY(0);
      if (f.lengthSq() < 0.05) {
        return false;
      }
      flat = f.normalize();
      side = flat.cross(Vector3d.PLUS_J).normalize();
      slope = Math.max(-1, Math.min(1, dir.y() / f.length()));
      if (Math.abs(slope) < 0.25) {
        slope = 0;
      }
      Block ground = user.block().offset(0, -1, 0);
      type = ground.type();
      x = user.location().x();
      z = user.location().z();
      y = ground.blockY();
      SoundEffect.EARTH.play(user.world(), user.location());
      return true;
    }

    @Override
    public UpdateResult update() {
      for (int step = 0; step < 2; step++) {
        if (built >= 24) {
          return UpdateResult.REMOVE;
        }
        built++;
        x += flat.x();
        z += flat.z();
        climb += slope;
        if (climb >= 1) {
          climb -= 1;
          y++;
        } else if (climb <= -1) {
          climb += 1;
          y--;
        }
        boolean placed = false;
        for (int w = -1; w <= 1; w++) {
          Vector3d p = Vector3d.of(x, y + 0.5, z).add(side.multiply(w));
          Block b = user.world().blockAt(p);
          if (K.isOpen(b) && user.canBuild(b)) {
            K.temp(b, type, 60000, this);
            type.asBlockCrumbleParticle(b.center().add(0, 0.6, 0)).count(2).offset(0.3).spawn(user.world());
            placed = true;
          } else if (b.type().isCollidable()) {
            placed = true;
          }
        }
        if (!placed) {
          return UpdateResult.REMOVE;
        }
      }
      return UpdateResult.CONTINUE;
    }
  }

  // ------------------------------------------------------------------ FIRE

  /** Forge: smelt the stack in your hand with your own fire. */
  static final class Forge extends Instant {
    private static final Map<String, String> SMELT = new HashMap<>();

    static {
      String[][] pairs = {
        {"raw_iron", "iron_ingot"}, {"raw_gold", "gold_ingot"}, {"raw_copper", "copper_ingot"},
        {"iron_ore", "iron_ingot"}, {"deepslate_iron_ore", "iron_ingot"},
        {"gold_ore", "gold_ingot"}, {"deepslate_gold_ore", "gold_ingot"}, {"nether_gold_ore", "gold_ingot"},
        {"copper_ore", "copper_ingot"}, {"deepslate_copper_ore", "copper_ingot"},
        {"ancient_debris", "netherite_scrap"},
        {"sand", "glass"}, {"red_sand", "glass"}, {"cobblestone", "stone"}, {"stone", "smooth_stone"},
        {"cobbled_deepslate", "deepslate"}, {"clay_ball", "brick"}, {"clay", "terracotta"},
        {"netherrack", "nether_brick"}, {"wet_sponge", "sponge"}, {"cactus", "green_dye"},
        {"kelp", "dried_kelp"}, {"potato", "baked_potato"},
        {"beef", "cooked_beef"}, {"porkchop", "cooked_porkchop"}, {"chicken", "cooked_chicken"},
        {"mutton", "cooked_mutton"}, {"rabbit", "cooked_rabbit"}, {"cod", "cooked_cod"}, {"salmon", "cooked_salmon"}
      };
      for (String[] p : pairs) {
        SMELT.put(p[0], p[1]);
      }
    }

    Forge(AbilityDescription desc) {
      super(desc);
    }

    static String result(String input) {
      String out = SMELT.get(input);
      if (out == null && (input.endsWith("_log") || input.endsWith("_wood"))) {
        out = "charcoal";
      }
      return out;
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      ItemSnapshot held = user.inventory().itemInMainHand();
      if (held == null || held.isEmpty()) {
        return false;
      }
      String out = result(held.type().key().value());
      if (out == null) {
        return false;
      }
      Item item = Item.registry().get(Key.key("minecraft", out));
      if (item == null) {
        return false;
      }
      ItemSnapshot smelted = Platform.instance().factory().itemBuilder(item).build(held.amount());
      user.inventory().setItemInMainHand(smelted);
      Fire.fire(user, user.handSide(true), 25, 0.2);
      SoundEffect.FIRE.play(user.world(), user.location());
      return true;
    }
  }

  /** Hearth: set down a warm fire that slowly heals and lights up everyone around it for 20 seconds. */
  static final class Hearth extends K.Base {
    private Block spot;
    private int ticks;

    Hearth(AbilityDescription desc) {
      super(desc);
    }

    @Override
    public boolean activate(User user, Activation method) {
      this.user = user;
      Block hit = K.targetBlock(user, 10);
      Block place = hit.type().isCollidable() ? hit.offset(0, 1, 0) : hit;
      if (!K.isOpen(place) || !place.offset(0, -1, 0).type().isCollidable() || !user.canBuild(place)) {
        return false;
      }
      K.first(user, Hearth.class).ifPresent(h -> K.manager(user).destroyInstance(h));
      spot = place;
      TempBlock.builder(BlockType.CAMPFIRE).duration(20000).ability(this).build(spot);
      TempLight.builder(15).duration(20000).build(spot.offset(0, 1, 0));
      SoundEffect.FIRE.play(user.world(), spot.center());
      return true;
    }

    @Override
    public UpdateResult update() {
      ticks++;
      if (ticks > 400 || spot.type() != BlockType.CAMPFIRE) {
        return UpdateResult.REMOVE;
      }
      if (ticks % 20 == 0) {
        for (Entity e : user.world().nearbyEntities(spot.center(), 6)) {
          if (K.living(e)) {
            K.potion(e, PotionEffect.REGENERATION, 50, 0);
            Particle.HEART.builder(e.center().add(0, 1, 0)).count(1).spawn(user.world());
          }
        }
        Fire.fire(user, spot.center().add(0, 0.5, 0), 6, 0.3);
      }
      return UpdateResult.CONTINUE;
    }

    @Override
    public void onDestroy() {
      TempBlock.MANAGER.get(spot).ifPresent(TempBlock::revert);
    }
  }
}
