package dev.korrapack;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Logger;

import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.block.BlockType;
import me.moros.bending.api.platform.entity.EntityProperties;
import me.moros.bending.api.platform.particle.Particle;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.registry.Registries;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.Tasker;
import me.moros.bending.api.util.material.EarthMaterials;
import me.moros.bending.api.util.material.WaterMaterials;
import me.moros.math.Vector3d;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * Free element passives on the jump key (double tap space in the air):
 * Air: up to 2 boosts toward where you look. Earth: one big pillar launch (needs earth below).
 * Water: hold space to hover on pulled-up water (stamina). Fire: hold space to lift on flames from your feet (stamina).
 * Everything refills when you land. Works in combat.
 */
final class Passives {
  private static final Logger LOG = Logger.getLogger("KorraPack");

  private static final int AIR_BOOSTS = 2;
  private static final int EARTH_LAUNCHES = 1;
  private static final int WATER_TICKS = 6 * 20;
  private static final int FIRE_TICKS = 4 * 20;
  private static final double AIR_COST = 12;
  private static final double EARTH_COST = 20;
  private static final double FIRE_COST_PER_TICK = 1.2;
  private static final double WATER_COST_PER_TICK = 0.6;

  private static final class State {
    int tick;
    boolean wasJump;
    boolean releasedInAir;
    boolean holding;
    int charges = -1;
    int meter = -1;
    Vector3d waterSource;
  }

  private final Map<UUID, State> states = new HashMap<>();
  private boolean broken;

  void start() {
    Tasker.sync().repeat(this::tick, 1);
  }

  private void tick() {
    if (broken) {
      return;
    }
    try {
      Registries.BENDERS.players().forEach(this::handle);
    } catch (Throwable t) {
      broken = true;
      LOG.warning("KorraPack: jump passives turned off, this server version doesn't support them: " + t);
    }
  }

  private static Element element(User user) {
    for (Element e : new Element[]{Element.AIR, Element.WATER, Element.EARTH, Element.FIRE}) {
      if (user.hasElement(e)) {
        return e;
      }
    }
    return null;
  }

  private void handle(User user) {
    Element element = element(user);
    Player player = Bukkit.getPlayer(user.uuid());
    if (element == null || player == null || player.isFlying() || !user.valid()) {
      return;
    }
    State s = states.computeIfAbsent(user.uuid(), k -> new State());
    boolean jump = player.getCurrentInput().isJump();
    boolean pressed = jump && !s.wasJump;
    s.wasJump = jump;
    if (Systems.holdingWand(user)) {
      s.holding = false;
      return;
    }
    Systems sys = Systems.instance;

    // Water hover stands on its own water, so being "in water" doesn't count as landing while hovering.
    boolean hoveringOnOwnWater = element == Element.WATER && s.holding && jump;
    if (user.isOnGround() || (user.inWater() && !hoveringOnOwnWater)) {
      refill(s, element);
      s.releasedInAir = false;
      s.holding = false;
      return;
    }
    if (s.charges < 0) {
      refill(s, element);
    }
    if (!jump) {
      s.releasedInAir = true;
      if (s.holding) {
        s.holding = false;
      }
    }
    switch (element) {
      case AIR -> {
        if (pressed && s.releasedInAir && s.charges > 0 && (sys == null || sys.spend(user, AIR_COST))) {
          s.charges--;
          airBoost(user);
        }
      }
      case EARTH -> {
        Block below = earthBelow(user);
        if (pressed && s.releasedInAir && s.charges > 0 && below != null && (sys == null || sys.spend(user, EARTH_COST))) {
          s.charges--;
          earthLaunch(user, below);
        }
      }
      case WATER -> {
        // Costs stamina while held (12/s), needs a water source within range. Walks on real water in the look direction.
        if (pressed && s.releasedInAir) {
          s.holding = true;
          SoundEffect.WATER.play(user.world(), user.location());
        }
        if (s.holding && jump) {
          if (s.tick % 10 == 0 || s.waterSource == null) {
            Block src = nearbyWater(user);
            s.waterSource = src == null ? null : src.center();
          }
          if (s.waterSource == null) {
            s.holding = false;
            user.sendActionBar(Component.text("No water nearby", NamedTextColor.AQUA));
          } else if (sys != null && !sys.spend(user, WATER_COST_PER_TICK)) {
            s.holding = false; // out of stamina: you drop, same as the fire hover
          } else {
            if (moving(player)) {
              waterHover(user);
            } else {
              still(user); // just holding space: float in place
            }
            waterBlocks(user);
          }
        } else if (s.holding) {
          s.holding = false;
        }
        s.tick++;
      }
      case FIRE -> {
        if (pressed && s.releasedInAir) {
          s.holding = true;
          SoundEffect.FIRE.play(user.world(), user.location());
        }
        if (s.holding && jump && (sys == null || sys.spend(user, FIRE_COST_PER_TICK))) {
          if (moving(player)) {
            hover(user, 0.3, 0.45);
          } else {
            still(user); // just holding space: float in place
          }
          Fire.fire(user, user.location().subtract(0, 0.2, 0), 5, 0.2);
        } else if (s.holding) {
          s.holding = false;
        }
      }
      default -> {
      }
    }
  }

  private static void refill(State s, Element element) {
    s.charges = element == Element.AIR ? AIR_BOOSTS : EARTH_LAUNCHES;
    s.meter = element == Element.WATER ? WATER_TICKS : FIRE_TICKS;
  }

  private static void airBoost(User user) {
    Vector3d dir = user.direction();
    user.velocity(dir.multiply(1.4).add(0, 0.55, 0));
    user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
    Air.airParticles(user, user.location(), 20, 0.6);
    SoundEffect.AIR_FAST.play(user.world(), user.location());
  }

  private static Block earthBelow(User user) {
    Block feet = user.block();
    for (int i = 1; i <= 3; i++) {
      Block b = feet.offset(0, -i, 0);
      if (EarthMaterials.isEarthbendable(user, b) && user.canBuild(b)) {
        return b;
      }
      if (b.type().isCollidable()) {
        return null;
      }
    }
    return null;
  }

  private static void earthLaunch(User user, Block ground) {
    Vector3d dir = user.direction();
    user.velocity(dir.multiply(1.6).add(0, 1.0, 0));
    user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
    BlockType type = ground.type();
    for (int i = 1; i <= 3; i++) {
      Block b = ground.offset(0, i, 0);
      if (!K.isOpen(b) || b.equals(user.block())) {
        break;
      }
      TempBlock.builder(type).duration(1200).build(b);
    }
    type.asBlockCrumbleParticle(ground.center().add(0, 1, 0)).count(25).offset(0.6).spawn(user.world());
    SoundEffect.EARTH.play(user.world(), ground.center());
  }

  private static Block nearbyWater(User user) {
    for (Block b : user.world().nearbyBlocks(user.location(), 12, WaterMaterials::isWaterBendable, 1)) {
      return b;
    }
    return null;
  }

  /** Any movement key held (WASD). */
  private static boolean moving(Player player) {
    org.bukkit.Input in = player.getCurrentInput();
    return in.isForward() || in.isBackward() || in.isLeft() || in.isRight();
  }

  /** Hold still in the air. */
  private static void still(User user) {
    user.velocity(Vector3d.ZERO);
    user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
  }

  private static void hover(User user, double up, double forward) {
    Vector3d flat = user.direction().withY(0);
    flat = flat.lengthSq() < 1e-4 ? Vector3d.ZERO : flat.normalize().multiply(forward);
    user.velocity(flat.withY(up));
    user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
  }

  /** Rides along where you look. Can dip down freely but only climbs slowly. */
  private static void waterHover(User user) {
    Vector3d dir = user.direction();
    Vector3d flat = dir.withY(0);
    flat = flat.lengthSq() < 1e-4 ? Vector3d.ZERO : flat.normalize().multiply(0.45);
    double y = Math.max(-0.4, Math.min(0.08, dir.y() * 0.4));
    user.velocity(flat.withY(y));
    user.setProperty(EntityProperties.FALL_DISTANCE, 0.0);
  }

  /** Real water under your feet that dries up a moment after you pass. */
  private static void waterBlocks(User user) {
    Block feet = user.block();
    for (Block b : new Block[]{feet.offset(0, -1, 0), feet}) {
      if (b.type().isAir() && user.canBuild(b)) {
        TempBlock.builder(BlockType.WATER).duration(400).build(b);
      }
    }
    Particle.SPLASH.builder(user.location()).count(4).offset(0.3).spawn(user.world());
  }

  private static void meterBar(User user, String name, int left, int max, NamedTextColor color) {
    int bars = (int) Math.ceil(10.0 * left / max);
    StringBuilder sb = new StringBuilder(name).append(" ");
    for (int i = 0; i < 10; i++) {
      sb.append(i < bars ? '|' : '.');
    }
    user.sendActionBar(Component.text(sb.toString(), color));
  }
}
