package dev.bendingbooks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * 1.5.0 Death: you keep most of your stuff. A random 20% of your item stacks drop where you died.
 * Outside the safe zone you also lose 10% of your coins; part of it spills as a coin pouch (no amount shown).
 */
final class DeathPenalty implements Listener {
  private final Rpg rpg;
  private final double itemShare;
  private final double coinShare;

  DeathPenalty(Rpg rpg) {
    this.rpg = rpg;
    this.itemShare = rpg.plugin.getConfig().getDouble("death.item-drop-share", 0.20);
    this.coinShare = rpg.plugin.getConfig().getDouble("death.coin-loss-share", 0.10);
  }

  @EventHandler(priority = EventPriority.HIGH)
  public void onDeath(PlayerDeathEvent event) {
    if (!rpg.plugin.getConfig().getBoolean("death.enabled", true)) {
      return;
    }
    Player p = event.getEntity();
    if (p.getGameMode() == GameMode.CREATIVE || p.getGameMode() == GameMode.SPECTATOR) {
      return;
    }
    event.setKeepInventory(true);
    event.getDrops().clear();
    PlayerInventory inv = p.getInventory();
    ItemStack[] contents = inv.getContents();
    List<Integer> slots = new ArrayList<>();
    for (int i = 0; i < contents.length; i++) {
      if (contents[i] != null && !contents[i].getType().isAir()) {
        slots.add(i);
      }
    }
    ThreadLocalRandom r = ThreadLocalRandom.current();
    double want = slots.size() * itemShare;
    int n = (int) want + (r.nextDouble() < want - (int) want ? 1 : 0);
    Collections.shuffle(slots, r);
    Location at = p.getLocation();
    for (int i = 0; i < n && i < slots.size(); i++) {
      int slot = slots.get(i);
      ItemStack it = inv.getItem(slot);
      if (it == null) {
        continue;
      }
      inv.setItem(slot, null);
      at.getWorld().dropItemNaturally(at, it);
    }
    if (n > 0) {
      Rpg.msg(p, "You dropped " + n + " of your " + slots.size() + " item stacks where you died. The rest stayed with you.", NamedTextColor.GRAY);
    }
    if (rpg.frontier.ring(at) > 0) {
      Rpg.Profile pr = rpg.profile(p.getUniqueId());
      long lost = (long) Math.floor(pr.coins * coinShare);
      if (lost > 0) {
        pr.coins -= lost;
        pr.dirty = true;
        // only part of it spills (randomly 50-100%), so a pouch never tells anyone exactly how rich you were
        long spilled = Math.max(1, Math.round(lost * (0.5 + r.nextDouble() * 0.5)));
        rpg.dropCoinPouch(at, spilled);
        Rpg.msg(p, "You lost " + lost + " coins out here. Some of them spilled where you fell.", NamedTextColor.GOLD);
      }
    }
  }
}
