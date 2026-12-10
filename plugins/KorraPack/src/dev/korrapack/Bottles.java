package dev.korrapack;

import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.platform.block.BlockType;
import me.moros.bending.api.platform.particle.Particle;
import me.moros.bending.api.platform.sound.SoundEffect;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.user.User;
import me.moros.math.Vector3d;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;

/**
 * Waterbenders can use water bottles as a source. The bottle is poured out in front of you as a real
 * (temporary) water block and becomes an empty glass bottle. Bending mobs have endless bottles.
 */
final class Bottles {
  private Bottles() {
  }

  /** Pours a bottle in front of the user. Returns the new water block, or null if they have no water bottle. */
  static Block conjure(User user) {
    return conjure(user, false);
  }

  /** ground = the water lands on the ground in front of you (ice moves), otherwise at the height you're aiming. */
  static Block conjure(User user, boolean ground) {
    Block spot = ground ? groundSpot(user) : spot(user);
    if (spot == null) {
      return null;
    }
    Player player = Bukkit.getPlayer(user.uuid());
    if (player != null) {
      if (!hasBottle(player)) {
        return null;
      }
      // Bottomless enchant: 25% per level to keep the bottle
      if (java.util.concurrent.ThreadLocalRandom.current().nextDouble() >= 0.25 * Systems.Books.ench(user.uuid(), "bottomless")) {
        takeBottle(player);
      }
    }
    TempBlock.builder(BlockType.WATER).bendable(true).duration(10000).build(spot);
    Particle.SPLASH.builder(spot.center()).count(10).offset(0.3).spawn(user.world());
    SoundEffect.WATER.play(user.world(), spot.center());
    return spot;
  }

  /**
   * Where pulled or poured water appears: 1.5 to 3 blocks in front of you, at the height of what you're aiming at,
   * so a shot from it flies straight at the target instead of dropping to its height first.
   */
  static Block spot(User user) {
    Vector3d flat = user.direction().withY(0);
    Vector3d aim = K.target(user, 24);
    if (aim != null && flat.lengthSq() > 1e-4) {
      flat = flat.normalize();
      int feet = (int) Math.floor(user.location().y());
      int y = Math.max(feet - 2, Math.min(feet + 4, (int) Math.floor(aim.y())));
      for (double d = 1.5; d <= 3.0; d += 0.5) {
        Vector3d p = user.location().add(flat.multiply(d));
        Block b = user.world().blockAt((int) Math.floor(p.x()), y, (int) Math.floor(p.z()));
        if (b.type().isAir() && user.canBuild(b)) {
          return b;
        }
      }
    }
    return lookSpot(user);
  }

  /** On the ground in front of you (an air block with something solid under it). */
  static Block groundSpot(User user) {
    Vector3d flat = user.direction().withY(0);
    if (flat.lengthSq() > 1e-4) {
      flat = flat.normalize();
      int feet = (int) Math.floor(user.location().y());
      for (double d = 1.5; d <= 3.0; d += 0.5) {
        Vector3d p = user.location().add(flat.multiply(d));
        for (int dy = 0; dy >= -1; dy--) {
          Block b = user.world().blockAt((int) Math.floor(p.x()), feet + dy, (int) Math.floor(p.z()));
          if (b.type().isAir() && b.offset(0, -1, 0).type().isCollidable() && user.canBuild(b)) {
            return b;
          }
        }
      }
    }
    return lookSpot(user);
  }

  private static Block lookSpot(User user) {
    Vector3d dir = user.direction();
    for (double d = 1.5; d <= 3.5; d += 0.5) {
      Block b = user.world().blockAt(user.eyeLocation().add(dir.multiply(d)));
      if (b.type().isAir() && user.canBuild(b)) {
        return b;
      }
    }
    return null;
  }

  private static boolean hasBottle(Player player) {
    for (ItemStack item : player.getInventory().getContents()) {
      if (item != null && item.getType() == Material.POTION && item.getItemMeta() instanceof PotionMeta meta
        && meta.getBasePotionType() == PotionType.WATER) {
        return true;
      }
    }
    return false;
  }

  private static boolean takeBottle(Player player) {
    PlayerInventory inv = player.getInventory();
    ItemStack[] items = inv.getContents();
    for (int i = 0; i < items.length; i++) {
      ItemStack item = items[i];
      if (item != null && item.getType() == Material.POTION && item.getItemMeta() instanceof PotionMeta meta
        && meta.getBasePotionType() == PotionType.WATER) {
        inv.setItem(i, new ItemStack(Material.GLASS_BOTTLE));
        return true;
      }
    }
    return false;
  }
}
