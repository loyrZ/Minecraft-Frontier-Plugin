package dev.bendingbooks;

import java.util.List;

import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/** Custom items shared by several systems, and their resource pack models (frontier:...). */
final class Items {
  static final String SHARD = "spirit_shard";
  static final String CORE = "spirit_core";
  static final String FORGE = "spirit_forge";

  private static NamespacedKey idKey;

  private Items() {
  }

  static void init(BendingBooksPlugin plugin) {
    idKey = new NamespacedKey(plugin, "frontier_item");
  }

  /** Points the item at a model in the server resource pack. Harmless if the API or pack is missing. */
  static void model(ItemMeta meta, String name) {
    try {
      meta.setItemModel(NamespacedKey.fromString("frontier:" + name));
    } catch (Throwable ignored) {
      // older API: the item just keeps its vanilla look
    }
  }

  private static ItemStack make(Material m, String id, String name, List<String> lore) {
    ItemStack item = new ItemStack(m);
    ItemMeta meta = item.getItemMeta();
    meta.setDisplayName(name);
    meta.setLore(lore);
    meta.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, id);
    model(meta, id);
    item.setItemMeta(meta);
    return item;
  }

  static String id(ItemStack item) {
    if (item == null || item.getType().isAir() || !item.hasItemMeta() || idKey == null) {
      return null;
    }
    return item.getItemMeta().getPersistentDataContainer().get(idKey, PersistentDataType.STRING);
  }

  static ItemStack shard() {
    return make(Material.AMETHYST_SHARD, SHARD, "§bSpirit Shard", List.of(
      "§7A splinter of the spirit world.", "§7Used at a Spirit Forge.", "§8Drops from monsters past 1000 blocks, keepers and bosses."));
  }

  static ItemStack core() {
    return make(Material.HEART_OF_THE_SEA, CORE, "§dSpirit Core", List.of(
      "§7Still warm. Still humming.", "§7Crafting ingredient for a Spirit Forge.", "§8Rare boss drop."));
  }

  static ItemStack forge() {
    return make(Material.ANVIL, FORGE, "§5Spirit Forge", List.of(
      "§7Place it, then right-click it while holding", "§7a bending tome or enchanted gear.",
      "§7Reroll or empower its weakest enchant."));
  }

  /** Removes n items with this custom id from the inventory. False (and removes nothing) if they don't have enough. */
  static boolean take(Player p, String id, int n) {
    int have = 0;
    ItemStack[] contents = p.getInventory().getContents();
    for (ItemStack it : contents) {
      if (id.equals(id(it))) {
        have += it.getAmount();
      }
    }
    if (have < n) {
      return false;
    }
    for (int i = 0; i < contents.length && n > 0; i++) {
      ItemStack it = contents[i];
      if (id.equals(id(it))) {
        int use = Math.min(n, it.getAmount());
        it.setAmount(it.getAmount() - use);
        p.getInventory().setItem(i, it.getAmount() <= 0 ? null : it);
        n -= use;
      }
    }
    return true;
  }

  static int count(Player p, String id) {
    int have = 0;
    for (ItemStack it : p.getInventory().getContents()) {
      if (id.equals(id(it))) {
        have += it.getAmount();
      }
    }
    return have;
  }
}
