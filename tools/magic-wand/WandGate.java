package dev.korrapack.magicgate;

import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.ItemStack;

/** MagicAbilities only fires while the player holds a blaze rod (the wand). Added by KorraPack. */
public final class WandGate {
  private WandGate() {
  }

  /** True when MagicAbilities should skip this event. */
  public static boolean blocked(Object event) {
    try {
      if (!(event instanceof PlayerEvent)) {
        return false;
      }
      Player player = ((PlayerEvent) event).getPlayer();
      ItemStack item = player.getInventory().getItemInMainHand();
      return item == null || !"BLAZE_ROD".equals(item.getType().name());
    } catch (Throwable t) {
      return false;
    }
  }
}
