package dev.bendingbooks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.AbstractVillager;
import org.bukkit.entity.Ageable;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/**
 * Village NPCs. Some villagers become Quest Givers, Enchanters or Mystics (randomly, once).
 * Wandering traders are traveling enchanters. Further from spawn = better stock, higher prices.
 * Mystics sell Magic Tomes: MagicAbilities powers, used with the blaze rod wand.
 */
final class Npcs implements Listener {

  enum Role { QUEST, ENCHANTER, MYSTIC, TRAVELER, NONE }

  /** Our GUI screens. */
  static final class Gui implements RpgGui {
    final Role role;
    final UUID npc;
    final int ring;
    Inventory inventory;
    final Map<Integer, Object> actions = new HashMap<>();

    Gui(Role role, UUID npc, int ring) {
      this.role = role;
      this.npc = npc;
      this.ring = ring;
    }

    @Override
    public Inventory getInventory() {
      return inventory;
    }
  }

  private record Offer(ItemStack item, long price, String id) {
  }

  private static final String[] NAMES = {"Aiko", "Bao", "Chen", "Dara", "Emi", "Fen", "Gyatso", "Hana", "Jiro", "Jin", "Kai", "Lin",
    "Mako", "Nori", "Oma", "Pema", "Qiu", "Ren", "Sora", "Tenzin", "Ume", "Wei", "Yuki", "Zhao"};
  private static final double[] PRICE_MULT = {1, 1.4, 2, 3};
  private static final long[] BOOK_PRICE = {40, 120, 320, 900};
  private static final long[] TOME_PRICE = {300, 700, 1600, 4000};

  static final String[][] POWERS = {
    {"POTATO", "ALCOHOLIZM"},
    {"ICE", "FIRE", "NATURE", "WARP"},
    {"LIGHTNING", "SHOGUN", "WITCHER", "UNSTABLE"},
    {"SUPERIOR_WARP", "TWILIGHT_MIRAGE", "ETERNITY", "CURSEWEAVER"}
  };
  private static final int[][] TOME_ODDS = {{50, 40, 10, 0}, {25, 45, 25, 5}, {10, 40, 38, 12}, {0, 30, 45, 25}};
  private static final String[] TIER_COLOR = {"§f", "§9", "§5", "§6"};
  private static final String[] TIER_NAME = {"Common", "Rare", "Epic", "Legendary"};

  private static Npcs instance;
  private final Rpg rpg;
  private final NamespacedKey roleKey;
  private final NamespacedKey tomeKey;
  private final Map<String, List<Offer>> stock = new HashMap<>();
  private final Map<UUID, Long> confirm = new HashMap<>();

  Npcs(Rpg rpg) {
    this.rpg = rpg;
    this.roleKey = new NamespacedKey(rpg.plugin, "npc_role");
    this.tomeKey = new NamespacedKey(rpg.plugin, "magic_power");
    instance = this;
  }

  static long day(Entity e) {
    return e.getWorld().getFullTime() / 24000L;
  }

  // ======================================================================= roles

  /** Every second: villagers near players get a role (once). */
  void tick() {
    for (Player p : Bukkit.getOnlinePlayers()) {
      for (Entity e : p.getNearbyEntities(32, 16, 32)) {
        if (e instanceof AbstractVillager v && !v.getPersistentDataContainer().has(roleKey, PersistentDataType.STRING)) {
          assign(v);
        }
      }
    }
  }

  private void assign(AbstractVillager v) {
    ThreadLocalRandom r = ThreadLocalRandom.current();
    Role role;
    if (v.getType().name().equals("WANDERING_TRADER")) {
      role = Role.TRAVELER;
    } else if (v instanceof Ageable a && !a.isAdult()) {
      role = Role.NONE;
    } else {
      int roll = r.nextInt(100);
      int ring = rpg.frontier.ring(v.getLocation());
      role = roll < 22 ? Role.QUEST : roll < 32 ? Role.ENCHANTER : roll < 36 ? (ring >= 1 ? Role.MYSTIC : Role.QUEST) : Role.NONE;
    }
    v.getPersistentDataContainer().set(roleKey, PersistentDataType.STRING, role.name());
    if (role == Role.NONE) {
      return;
    }
    String name = NAMES[r.nextInt(NAMES.length)];
    v.setCustomName(switch (role) {
      case QUEST -> "§e❖ Quest Giver " + name;
      case ENCHANTER -> "§d✦ Enchanter " + name;
      case MYSTIC -> "§5☯ Mystic " + name;
      case TRAVELER -> "§b✦ Traveling Enchanter " + name;
      default -> name;
    });
    v.setCustomNameVisible(true);
  }

  private Role role(Entity e) {
    String s = e.getPersistentDataContainer().get(roleKey, PersistentDataType.STRING);
    try {
      return s == null ? Role.NONE : Role.valueOf(s);
    } catch (IllegalArgumentException ex) {
      return Role.NONE;
    }
  }

  @EventHandler(priority = EventPriority.HIGH)
  public void onTalk(PlayerInteractEntityEvent event) {
    if (event.getHand() != EquipmentSlot.HAND || !(event.getRightClicked() instanceof AbstractVillager v)) {
      return;
    }
    Role role = role(v);
    if (role == Role.NONE) {
      return;
    }
    event.setCancelled(true);
    int ring = rpg.frontier.ring(v.getLocation());
    switch (role) {
      case QUEST -> openQuests(event.getPlayer(), v, ring);
      case ENCHANTER -> openShop(event.getPlayer(), v, ring, role);
      case TRAVELER -> openShop(event.getPlayer(), v, Math.min(3, ring + 1), role);
      case MYSTIC -> openShop(event.getPlayer(), v, ring, role);
      default -> {
      }
    }
  }

  // ======================================================================= item helpers

  private static ItemStack icon(Material m, String name, List<String> lore) {
    ItemStack item = new ItemStack(m);
    ItemMeta meta = item.getItemMeta();
    meta.setDisplayName(name);
    meta.setLore(lore);
    item.setItemMeta(meta);
    return item;
  }

  private Gui gui(Role role, UUID npc, int ring, String title) {
    Gui g = new Gui(role, npc, ring);
    g.inventory = Bukkit.createInventory(g, 27, title);
    return g;
  }

  // ======================================================================= quest giver

  private void openQuests(Player p, AbstractVillager v, int ring) {
    Gui g = gui(Role.QUEST, v.getUniqueId(), ring, "Quest Giver");
    List<Quests.Quest> offers = Quests.offers(v.getUniqueId(), ring, day(v));
    List<Quests.Quest> active = rpg.quests.active(p);
    int[] slots = {10, 12, 14};
    for (int i = 0; i < offers.size(); i++) {
      Quests.Quest q = offers.get(i);
      boolean taken = false;
      for (Quests.Quest a : active) {
        taken |= a.id().equals(q.id());
      }
      List<String> lore = new ArrayList<>();
      lore.add("§7Reward: " + q.rewardText());
      lore.add(taken ? "§8Already on your list" : "§aClick to accept");
      g.inventory.setItem(slots[i], icon(taken ? Material.MAP : Material.PAPER, "§e" + q.title(), lore));
      g.actions.put(slots[i], q);
    }
    List<String> mine = new ArrayList<>();
    for (Quests.Quest a : active) {
      mine.add("§7- " + a.title() + (a.type == Quests.Type.GATHER ? "" : " (" + a.have + "/" + a.need + ")"));
    }
    if (mine.isEmpty()) {
      mine.add("§7None yet.");
    }
    g.inventory.setItem(16, icon(Material.CHEST, "§6Turn in items", List.of("§7Hands in any gather quests", "§7you have the items for.")));
    g.actions.put(16, "turnin");
    g.inventory.setItem(22, icon(Material.WRITABLE_BOOK, "§fYour quests (" + active.size() + "/" + Quests.MAX_ACTIVE + ")", mine));
    p.openInventory(g.inventory);
  }

  // ======================================================================= shops

  private List<Offer> stockFor(AbstractVillager v, int ring, Role role) {
    String id = v.getUniqueId() + ":" + day(v) + ":" + role;
    return stock.computeIfAbsent(id, k -> {
      List<Offer> list = new ArrayList<>();
      double mult = PRICE_MULT[ring];
      if (role == Role.MYSTIC) {
        for (int i = 0; i < 2; i++) {
          int tier = rollTomeRarity(ring);
          list.add(new Offer(tome(tier), Math.round(TOME_PRICE[tier] * mult), k + ":t" + i));
        }
        for (int i = 0; i < 2; i++) {
          Enchants.Rarity r = Enchants.roll(ring, 2);
          list.add(new Offer(rpg.enchants.book(r), Math.round(BOOK_PRICE[r.ordinal()] * mult), k + ":b" + i));
        }
      } else {
        int bonus = role == Role.TRAVELER ? 1 : 0;
        for (int i = 0; i < 5; i++) {
          Enchants.Rarity r = Enchants.roll(ring, bonus);
          list.add(new Offer(rpg.enchants.book(r), Math.round(BOOK_PRICE[r.ordinal()] * mult), k + ":b" + i));
        }
      }
      return list;
    });
  }

  private void openShop(Player p, AbstractVillager v, int ring, Role role) {
    String title = switch (role) {
      case MYSTIC -> "Mystic";
      case TRAVELER -> "Traveling Enchanter";
      default -> "Enchanter";
    };
    Gui g = gui(role, v.getUniqueId(), ring, title);
    Rpg.Profile pr = rpg.profile(p.getUniqueId());
    long today = day(v);
    if (pr.boughtDay != today) {
      pr.bought.clear();
      pr.boughtDay = today;
    }
    List<Offer> offers = stockFor(v, ring, role);
    int[] slots = offers.size() == 4 ? new int[]{10, 12, 14, 16} : new int[]{9, 11, 13, 15, 17};
    for (int i = 0; i < offers.size() && i < slots.length; i++) {
      Offer o = offers.get(i);
      if (pr.bought.contains(o.id())) {
        g.inventory.setItem(slots[i], icon(Material.BARRIER, "§8Sold out", List.of("§7Come back tomorrow.")));
        continue;
      }
      ItemStack shown = o.item().clone();
      ItemMeta meta = shown.getItemMeta();
      List<String> lore = meta.getLore() == null ? new ArrayList<>() : new ArrayList<>(meta.getLore());
      lore.add("");
      lore.add("§6Price: " + o.price() + " coins");
      lore.add(pr.coins >= o.price() ? "§aClick to buy" : "§cNot enough coins");
      meta.setLore(lore);
      shown.setItemMeta(meta);
      g.inventory.setItem(slots[i], shown);
      g.actions.put(slots[i], o);
    }
    g.inventory.setItem(22, icon(Material.GOLD_NUGGET, "§6Your coins: " + pr.coins,
      List.of("§7Stock changes every day.", "§7Further from spawn: better tomes, higher prices.")));
    p.openInventory(g.inventory);
  }

  // ======================================================================= clicks

  @EventHandler(priority = EventPriority.LOWEST)
  public void onClick(InventoryClickEvent event) {
    if (!(event.getView().getTopInventory().getHolder() instanceof Gui g)) {
      return;
    }
    event.setCancelled(true);
    if (!(event.getWhoClicked() instanceof Player p) || event.getClickedInventory() != g.inventory) {
      return;
    }
    Object action = g.actions.get(event.getSlot());
    Entity npc = Bukkit.getEntity(g.npc);
    if (action == null || !(npc instanceof AbstractVillager v)) {
      return;
    }
    if (action instanceof Quests.Quest q) {
      Rpg.msg(p, rpg.quests.accept(p, q), NamedTextColor.YELLOW);
      openQuests(p, v, g.ring);
    } else if ("turnin".equals(action)) {
      int n = rpg.quests.turnIn(p);
      Rpg.msg(p, n == 0 ? "You don't have the items for any gather quest yet." : "Turned in " + n + " quest" + (n > 1 ? "s" : "") + "!",
        n == 0 ? NamedTextColor.GRAY : NamedTextColor.GOLD);
      openQuests(p, v, g.ring);
    } else if (action instanceof Offer o) {
      Rpg.Profile pr = rpg.profile(p.getUniqueId());
      if (pr.bought.contains(o.id())) {
        return;
      }
      if (!rpg.spend(p, o.price())) {
        Rpg.msg(p, "You need " + o.price() + " coins (you have " + pr.coins + ").", NamedTextColor.RED);
        return;
      }
      pr.bought.add(o.id());
      pr.dirty = true;
      Quests.give(p, o.item().clone());
      p.playSound(p.getLocation(), "entity.villager.yes", 1f, 1f);
      Rpg.msg(p, "Bought for " + o.price() + " coins.", NamedTextColor.GOLD);
      openShop(p, v, g.ring, g.role);
    }
  }

  @EventHandler
  public void onDrag(InventoryDragEvent event) {
    if (event.getView().getTopInventory().getHolder() instanceof Gui) {
      event.setCancelled(true);
    }
  }

  // ======================================================================= magic tomes (MagicAbilities)

  static int rollTomeRarity(int ring) {
    int[] odds = TOME_ODDS[Math.max(0, Math.min(3, ring))];
    int r = ThreadLocalRandom.current().nextInt(100);
    int idx = 0;
    int acc = odds[0];
    while (r >= acc && idx < 3) {
      idx++;
      acc += odds[idx];
    }
    return idx;
  }

  static ItemStack tome(int tier) {
    String[] pool = POWERS[tier];
    String power = pool[ThreadLocalRandom.current().nextInt(pool.length)];
    String nice = Quests.pretty(power);
    nice = Character.toUpperCase(nice.charAt(0)) + nice.substring(1);
    ItemStack item = icon(Material.KNOWLEDGE_BOOK, TIER_COLOR[tier] + "Magic Tome: " + nice,
      List.of("§7" + TIER_NAME[tier] + " magic", "§7Right-click to learn " + nice + " magic.",
        "§7Replaces the magic power you have now.", "§7Magic only works while holding a blaze rod."));
    ItemMeta meta = item.getItemMeta();
    meta.getPersistentDataContainer().set(instance.tomeKey, PersistentDataType.STRING, power);
    Items.model(meta, "magic_tome");
    item.setItemMeta(meta);
    return item;
  }

  @EventHandler(priority = EventPriority.HIGH)
  public void onReadTome(PlayerInteractEvent event) {
    if (event.getHand() != EquipmentSlot.HAND || (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)) {
      return;
    }
    Player p = event.getPlayer();
    ItemStack hand = p.getInventory().getItemInMainHand();
    if (hand == null || hand.getType() != Material.KNOWLEDGE_BOOK || !hand.hasItemMeta()) {
      return;
    }
    PersistentDataContainer pdc = hand.getItemMeta().getPersistentDataContainer();
    String power = pdc.get(tomeKey, PersistentDataType.STRING);
    if (power == null) {
      return;
    }
    event.setCancelled(true);
    if (Bukkit.getPluginManager().getPlugin("MagicAbilities") == null) {
      Rpg.msg(p, "MagicAbilities isn't installed.", NamedTextColor.RED);
      return;
    }
    Long asked = confirm.get(p.getUniqueId());
    long now = System.currentTimeMillis();
    if (asked == null || now - asked > 5000) {
      confirm.put(p.getUniqueId(), now);
      Rpg.msg(p, "This replaces your current magic power. Right-click again within 5 seconds to learn it.", NamedTextColor.LIGHT_PURPLE);
      return;
    }
    confirm.remove(p.getUniqueId());
    hand.setAmount(hand.getAmount() - 1);
    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "magicabilities:setpower " + p.getName() + " " + power);
    p.playSound(p.getLocation(), "block.enchantment_table.use", 1f, 0.6f);
    p.showTitle(net.kyori.adventure.title.Title.title(Component.text("New magic: " + Quests.pretty(power), NamedTextColor.DARK_PURPLE),
      Component.text("Hold a blaze rod to use it", NamedTextColor.GRAY),
      net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(200), java.time.Duration.ofSeconds(3), java.time.Duration.ofMillis(500))));
  }
}
