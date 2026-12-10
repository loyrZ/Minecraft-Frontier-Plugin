package dev.bendingbooks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.PrepareAnvilEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;

/**
 * Bending enchantments. They drop as books (Common to Legendary, better further out), go on gear in an anvil
 * or by dropping the book onto an item in your inventory. Two books with the same enchant and level combine
 * into the next level, so you can build your own god roll. Effects add up over armor + both hands.
 */
final class Enchants implements Listener {

  enum Rarity {
    COMMON("Common", "§f", 1, 1, 1),
    RARE("Rare", "§9", 1, 2, 2),
    EPIC("Epic", "§5", 2, 3, 3),
    LEGENDARY("Legendary", "§6", 3, 4, 5);

    final String label;
    final String color;
    final int minEnchants;
    final int maxEnchants;
    final int maxLevel;

    Rarity(String label, String color, int minEnchants, int maxEnchants, int maxLevel) {
      this.label = label;
      this.color = color;
      this.minEnchants = minEnchants;
      this.maxEnchants = maxEnchants;
      this.maxLevel = maxLevel;
    }
  }

  record Def(String id, String name, int max, String what) {
  }

  static final Map<String, Def> DEFS = new LinkedHashMap<>();

  static {
    def("blazing", "Blazing", 3, "+8% firebending damage per level");
    def("tidal", "Tidal", 3, "+8% waterbending damage per level");
    def("seismic", "Seismic", 3, "+8% earthbending damage per level");
    def("gale", "Gale", 3, "+8% airbending damage per level");
    def("endurance", "Endurance", 5, "+15 max stamina per level");
    def("second_wind", "Second Wind", 3, "+12% stamina regen per level");
    def("flow", "Flow", 3, "-7% stamina cost and drain per level");
    def("reach", "Reach", 3, "+8% bending range per level");
    def("swiftcast", "Swiftcast", 3, "-8% charge time per level");
    def("momentum", "Momentum", 3, "-0.5s movement cooldown per level");
    def("spirit_leech", "Spirit Leech", 3, "heal 3% of bending damage dealt per level");
    def("ward", "Ward", 4, "-5% damage from monsters per level");
    def("fortune", "Fortune Seeker", 3, "+15% coins per level");
    def("wanderer", "Wanderer", 3, "+10% adventure XP per level");
    def("bottomless", "Bottomless", 3, "25% per level to keep your water bottle");
    def("avatars_echo", "Avatar's Echo", 1, "+10% all bending damage and XP (Legendary only)");
  }

  private static void def(String id, String name, int max, String what) {
    DEFS.put(id, new Def(id, name, max, what));
  }

  /** Rarity odds per ring (Common, Rare, Epic, Legendary). Further out = better books. */
  private static final int[][] ODDS = {{70, 25, 5, 0}, {45, 40, 13, 2}, {25, 40, 28, 7}, {10, 35, 38, 17}};
  static final int MAX_ON_ITEM = 5;
  private static final String MARK = "§d✦ ";

  private static Enchants instance;
  private final Rpg rpg;
  private final NamespacedKey key;
  private final NamespacedKey rarityKey;
  private final Map<UUID, Map<String, Integer>> totals = new ConcurrentHashMap<>();

  Enchants(Rpg rpg) {
    this.rpg = rpg;
    this.key = new NamespacedKey(rpg.plugin, "bending_enchants");
    this.rarityKey = new NamespacedKey(rpg.plugin, "bending_rarity");
    instance = this;
  }

  // ======================================================================= totals (read by KorraPack too)

  /** Total level of an enchant across armor and both hands (capped at twice its max). */
  int level(UUID uuid, String id) {
    Map<String, Integer> t = totals.get(uuid);
    return t == null ? 0 : t.getOrDefault(id, 0);
  }

  /** For KorraPack (reflection). */
  public static int levelOf(UUID uuid, String id) {
    Enchants e = instance;
    return e == null ? 0 : e.level(uuid, id);
  }

  String summary(UUID uuid) {
    Map<String, Integer> t = totals.get(uuid);
    if (t == null || t.isEmpty()) {
      return "none";
    }
    List<String> parts = new ArrayList<>();
    t.forEach((id, lvl) -> parts.add(DEFS.get(id).name() + " " + roman(lvl)));
    return String.join(", ", parts);
  }

  /** Every second: recount worn enchants. If they changed, re-apply bending scaling (range, charge). */
  void tick() {
    for (Player p : Bukkit.getOnlinePlayers()) {
      Map<String, Integer> now = new HashMap<>();
      PlayerInventory inv = p.getInventory();
      List<ItemStack> worn = new ArrayList<>();
      Collections.addAll(worn, inv.getArmorContents());
      worn.add(inv.getItemInMainHand());
      worn.add(inv.getItemInOffHand());
      for (ItemStack item : worn) {
        read(item).forEach((id, lvl) -> now.merge(id, lvl, Integer::sum));
      }
      now.replaceAll((id, lvl) -> Math.min(lvl, DEFS.get(id).max() * 2));
      Map<String, Integer> before = totals.put(p.getUniqueId(), now);
      if (before == null || !before.equals(now)) {
        var user = BendingBooksPlugin.user(p);
        if (user != null) {
          rpg.frontier.applyScaling(user);
        }
      }
    }
  }

  // ======================================================================= item data

  Map<String, Integer> read(ItemStack item) {
    Map<String, Integer> out = new LinkedHashMap<>();
    if (item == null || item.getType().isAir() || !item.hasItemMeta()) {
      return out;
    }
    String raw = item.getItemMeta().getPersistentDataContainer().get(key, PersistentDataType.STRING);
    if (raw == null || raw.isEmpty()) {
      return out;
    }
    for (String part : raw.split(",")) {
      String[] kv = part.split(":");
      if (kv.length == 2 && DEFS.containsKey(kv[0])) {
        try {
          out.put(kv[0], Integer.parseInt(kv[1]));
        } catch (NumberFormatException ignored) {
        }
      }
    }
    return out;
  }

  boolean isBook(ItemStack item) {
    return item != null && item.getType() == Material.ENCHANTED_BOOK && !read(item).isEmpty();
  }

  private void write(ItemStack item, Map<String, Integer> ench, boolean book) {
    ItemMeta meta = item.getItemMeta();
    StringBuilder sb = new StringBuilder();
    ench.forEach((id, lvl) -> sb.append(sb.length() == 0 ? "" : ",").append(id).append(':').append(lvl));
    meta.getPersistentDataContainer().set(key, PersistentDataType.STRING, sb.toString());
    List<String> lore = new ArrayList<>();
    List<String> old = meta.getLore();
    if (old != null) {
      for (String line : old) {
        if (!line.startsWith(MARK) && !line.startsWith("§8  ") && !line.startsWith("§7Drop onto gear")) {
          lore.add(line);
        }
      }
    }
    List<String> ours = new ArrayList<>();
    ench.forEach((id, lvl) -> {
      Def d = DEFS.get(id);
      ours.add(MARK + d.name() + " " + roman(lvl));
      if (book) {
        ours.add("§8  " + d.what());
      }
    });
    ours.addAll(lore);
    if (book) {
      ours.add("§7Drop onto gear in your inventory, or use an anvil.");
      Rarity r = rarityOf(ench);
      meta.setDisplayName(r.color + r.label + " Bending Tome");
      meta.getPersistentDataContainer().set(rarityKey, PersistentDataType.STRING, r.name());
      Items.model(meta, "tome_" + r.name().toLowerCase(java.util.Locale.ROOT));
    }
    meta.setLore(ours);
    item.setItemMeta(meta);
  }

  /** A copy of the item with exactly these enchants. */
  ItemStack rewrite(ItemStack item, Map<String, Integer> ench) {
    ItemStack out = item.clone();
    write(out, ench, out.getType() == Material.ENCHANTED_BOOK);
    return out;
  }

  /** Rarity from how strong the book is, so combined books get a better name. */
  static Rarity rarityOf(Map<String, Integer> ench) {
    int power = 0;
    for (int v : ench.values()) {
      power += v;
    }
    if (ench.containsKey("avatars_echo") || power >= 8) {
      return Rarity.LEGENDARY;
    }
    return power >= 5 ? Rarity.EPIC : power >= 2 ? Rarity.RARE : Rarity.COMMON;
  }

  static String roman(int n) {
    return switch (n) {
      case 1 -> "I";
      case 2 -> "II";
      case 3 -> "III";
      case 4 -> "IV";
      case 5 -> "V";
      case 6 -> "VI";
      case 7 -> "VII";
      case 8 -> "VIII";
      case 9 -> "IX";
      default -> "X";
    };
  }

  // ======================================================================= making books

  static Rarity roll(int ring, int bonus) {
    int[] odds = ODDS[Math.max(0, Math.min(3, ring))];
    int r = ThreadLocalRandom.current().nextInt(100);
    int idx = 0;
    int acc = odds[0];
    while (r >= acc && idx < 3) {
      idx++;
      acc += odds[idx];
    }
    return Rarity.values()[Math.min(3, idx + bonus)];
  }

  /** A random book of this rarity. */
  ItemStack book(Rarity rarity) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    List<String> pool = new ArrayList<>(DEFS.keySet());
    pool.remove("avatars_echo");
    Collections.shuffle(pool);
    int count = rarity.minEnchants + r.nextInt(rarity.maxEnchants - rarity.minEnchants + 1);
    Map<String, Integer> ench = new LinkedHashMap<>();
    if (rarity == Rarity.LEGENDARY && r.nextDouble() < 0.15) {
      ench.put("avatars_echo", 1);
      count--;
    }
    for (int i = 0; i < count && i < pool.size(); i++) {
      Def d = DEFS.get(pool.get(i));
      int cap = Math.min(d.max(), rarity.maxLevel);
      int lvl = rarity == Rarity.LEGENDARY && i == 0 ? d.max() : 1 + r.nextInt(cap);
      ench.put(d.id(), lvl);
    }
    ItemStack item = new ItemStack(Material.ENCHANTED_BOOK);
    write(item, ench, true);
    return item;
  }

  ItemStack book(int ring, int bonus) {
    return book(roll(ring, bonus));
  }

  // ======================================================================= combining

  /** Puts a book's enchants on target (gear or another book). Returns the new item, or null if nothing changes. */
  ItemStack merge(ItemStack target, ItemStack book) {
    if (target == null || target.getType().isAir() || !isBook(book)) {
      return null;
    }
    boolean targetIsBook = target.getType() == Material.ENCHANTED_BOOK;
    if (!targetIsBook && target.getMaxStackSize() > 1) {
      return null; // gear only: tools, weapons, armor
    }
    if (targetIsBook && !isBook(target)) {
      return null; // a vanilla enchanted book
    }
    Map<String, Integer> have = read(target);
    Map<String, Integer> add = read(book);
    boolean changed = false;
    for (Map.Entry<String, Integer> e : add.entrySet()) {
      String id = e.getKey();
      int lvl = e.getValue();
      int max = DEFS.get(id).max();
      Integer cur = have.get(id);
      if (cur == null) {
        if (!targetIsBook && have.size() >= MAX_ON_ITEM) {
          continue;
        }
        have.put(id, lvl);
        changed = true;
      } else if (cur == lvl && cur < max) {
        have.put(id, cur + 1); // same enchant, same level: goes up one
        changed = true;
      } else if (lvl > cur) {
        have.put(id, lvl);
        changed = true;
      }
    }
    if (!changed) {
      return null;
    }
    ItemStack out = target.clone();
    out.setAmount(1);
    write(out, have, targetIsBook);
    return out;
  }

  /** Anvil: gear (or a tome) on the left, a tome on the right. Costs 2 levels per enchant on the tome. */
  @EventHandler(priority = EventPriority.HIGH)
  public void onAnvil(PrepareAnvilEvent event) {
    ItemStack left = event.getInventory().getItem(0);
    ItemStack right = event.getInventory().getItem(1);
    if (!isBook(right)) {
      return;
    }
    ItemStack result = merge(left, right);
    event.setResult(result);
    int cost = Math.max(1, 2 * read(right).size());
    try {
      event.getView().setRepairCost(cost);
    } catch (Throwable t) {
      try {
        event.getInventory().setRepairCost(cost);
      } catch (Throwable ignored) {
        // anvil API changed: dropping the tome onto gear still works
      }
    }
  }

  /** Drop a tome onto gear (or onto another tome) in your inventory to apply it. */
  @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
  public void onClick(InventoryClickEvent event) {
    if (!(event.getWhoClicked() instanceof Player p) || event.getClickedInventory() == null
      || event.getView().getTopInventory().getHolder() instanceof RpgGui) {
      return;
    }
    ItemStack cursor = event.getCursor();
    ItemStack current = event.getCurrentItem();
    if (!isBook(cursor) || current == null || current.getType().isAir() || cursor.getAmount() != 1) {
      return;
    }
    ItemStack merged = merge(current, cursor);
    if (merged == null) {
      return;
    }
    event.setCancelled(true);
    event.setCurrentItem(merged);
    event.setCursor(null);
    p.playSound(p.getLocation(), "block.enchantment_table.use", 0.8f, 1.2f);
  }
}
