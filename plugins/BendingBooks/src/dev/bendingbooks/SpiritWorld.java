package dev.bendingbooks;

import java.util.List;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.inventory.ItemStack;

/**
 * The End's secret. After the dragon dies, pushing the egg with a piston (the usual trick to take it)
 * cracks it instead and wakes the Hollow Sovereign: a raid boss that shifts element every 25% health.
 * Its current element barely hurts it, the element that counters it hurts it a lot. Bring a mixed squad.
 * Kill it and the egg is yours, plus a big haul for everyone who fought.
 */
final class SpiritWorld implements Listener {
  static final String TAG = "spirit_sovereign";
  private static final long RETRY_MS = 30 * 60_000L;

  private final Rpg rpg;
  private Location egg;
  private boolean active;
  private long lastStart;

  SpiritWorld(Rpg rpg) {
    this.rpg = rpg;
  }

  @EventHandler(ignoreCancelled = true)
  public void onPush(BlockPistonExtendEvent event) {
    check(event.getBlocks(), event);
  }

  @EventHandler(ignoreCancelled = true)
  public void onPull(BlockPistonRetractEvent event) {
    check(event.getBlocks(), event);
  }

  private void check(List<Block> blocks, org.bukkit.event.Cancellable event) {
    for (Block b : blocks) {
      if (b.getType() == Material.DRAGON_EGG && b.getWorld().getEnvironment() == World.Environment.THE_END) {
        event.setCancelled(true);
        crack(b);
        return;
      }
    }
  }

  private void crack(Block b) {
    long now = System.currentTimeMillis();
    if (active || now - lastStart < RETRY_MS) {
      return;
    }
    active = true;
    lastStart = now;
    egg = b.getLocation();
    World w = b.getWorld();
    Bukkit.broadcast(Component.text("The dragon egg cracks. Something hollow and ancient wakes in the End...", NamedTextColor.DARK_PURPLE));
    for (Player p : w.getPlayers()) {
      p.showTitle(net.kyori.adventure.title.Title.title(Component.text("The Hollow Sovereign", NamedTextColor.DARK_PURPLE),
        Component.text("It shifts element as it weakens. Hit it with the counter.", NamedTextColor.GRAY),
        net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(500), java.time.Duration.ofSeconds(4), java.time.Duration.ofSeconds(1))));
      p.playSound(p.getLocation(), "entity.wither.spawn", 1f, 0.5f);
    }
    Location above = egg.clone().add(0.5, 6, 0.5);
    for (int i = 0; i < 3; i++) {
      int delay = i * 15;
      Bukkit.getScheduler().runTaskLater(rpg.plugin, () -> w.strikeLightningEffect(above), delay);
    }
    Bukkit.getScheduler().runTaskLater(rpg.plugin, () -> {
      rpg.frontier.spawnMythic("Frontier_HollowSovereign", 20, above);
      Bukkit.getScheduler().runTaskLater(rpg.plugin, () -> {
        for (Entity e : w.getNearbyEntities(above, 8, 8, 8)) {
          if (e.getScoreboardTags().contains("frontier_boss")) {
            e.addScoreboardTag(TAG);
          }
        }
      }, 5L);
    }, 50L);
  }

  /** Called from Rpg.onKill. */
  void onDeath(Location at) {
    active = false;
    Bukkit.broadcast(Component.text("The Hollow Sovereign has fallen! The egg is free.", NamedTextColor.GOLD));
    for (Player p : at.getWorld().getPlayers()) {
      if (p.getLocation().distanceSquared(at) > 100 * 100) {
        continue;
      }
      Quests.give(p, rpg.enchants.book(Enchants.Rarity.LEGENDARY));
      Quests.give(p, Items.core());
      ItemStack shards = Items.shard();
      shards.setAmount(5);
      Quests.give(p, shards);
      Quests.give(p, Npcs.tome(Math.max(2, Npcs.rollTomeRarity(3))));
      rpg.addCoins(p, 1000);
      rpg.addAdvXp(p, 1500);
    }
    if (egg != null && egg.getBlock().getType() == Material.DRAGON_EGG) {
      egg.getBlock().setType(Material.AIR);
      egg.getWorld().dropItemNaturally(egg.clone().add(0.5, 0.5, 0.5), new ItemStack(Material.DRAGON_EGG));
    }
  }
}
