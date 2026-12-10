package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Spirit Forge: a crafted anvil. Right-click it holding a bending tome or enchanted gear:
 * - Reroll: the weakest enchant is replaced by a random one (1 Spirit Shard + coins).
 * - Empower: the weakest enchant goes up one level, if it isn't maxed (2 Spirit Shards + double coins).
 * Cost in coins depends on how strong the item already is.
 */
final class Forge implements Listener {
  private static final long[] COINS = {50, 150, 400, 1000};

  static final class Gui implements RpgGui {
    Inventory inventory;

    @Override
    public Inventory getInventory() {
      return inventory;
    }
  }

  private final Rpg rpg;
  private final File file;
  private final Set<String> forges = new HashSet<>();

  Forge(Rpg rpg) {
    this.rpg = rpg;
    this.file = new File(rpg.plugin.getDataFolder(), "forges.yml");
    if (file.isFile()) {
      forges.addAll(YamlConfiguration.loadConfiguration(file).getStringList("forges"));
    }
    try {
      ShapedRecipe r = new ShapedRecipe(new NamespacedKey(rpg.plugin, "spirit_forge"), Items.forge());
      r.shape("OCO", "EAE", "O O");
      r.setIngredient('O', Material.CRYING_OBSIDIAN);
      r.setIngredient('E', Material.ECHO_SHARD);
      r.setIngredient('A', Material.ANVIL);
      r.setIngredient('C', new RecipeChoice.ExactChoice(Items.core()));
      Bukkit.addRecipe(r);
    } catch (Throwable t) {
      rpg.plugin.getLogger().warning("Spirit Forge recipe could not be added: " + t);
    }
    Bukkit.getScheduler().runTaskTimer(rpg.plugin, this::glow, 40L, 40L);
  }

  private static String key(Block b) {
    return b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ();
  }

  private void save() {
    YamlConfiguration y = new YamlConfiguration();
    y.set("forges", new ArrayList<>(forges));
    try {
      y.save(file);
    } catch (IOException e) {
      rpg.plugin.getLogger().warning("Could not save forges: " + e);
    }
  }

  private void glow() {
    for (String k : forges) {
      String[] p = k.split(":");
      World w = Bukkit.getWorld(p[0]);
      if (w == null) {
        continue;
      }
      org.bukkit.Location at = new org.bukkit.Location(w, Integer.parseInt(p[1]) + 0.5, Integer.parseInt(p[2]) + 1.1, Integer.parseInt(p[3]) + 0.5);
      for (Player pl : w.getPlayers()) {
        if (pl.getLocation().distanceSquared(at) < 24 * 24) {
          pl.spawnParticle(Particle.SOUL_FIRE_FLAME, at, 3, 0.25, 0.1, 0.25, 0.01);
        }
      }
    }
  }

  @EventHandler(ignoreCancelled = true)
  public void onPlace(BlockPlaceEvent event) {
    if (Items.FORGE.equals(Items.id(event.getItemInHand()))) {
      forges.add(key(event.getBlockPlaced()));
      save();
      Rpg.msg(event.getPlayer(), "Spirit Forge placed. Right-click it holding a tome or enchanted gear.", NamedTextColor.LIGHT_PURPLE);
    }
  }

  boolean isForge(Block b) {
    return forges.contains(key(b));
  }

  @EventHandler(ignoreCancelled = true)
  public void onBreak(BlockBreakEvent event) {
    String k = key(event.getBlock());
    if (forges.remove(k)) {
      save();
      event.setDropItems(false);
      event.getBlock().getWorld().dropItemNaturally(event.getBlock().getLocation(), Items.forge());
    }
  }

  @EventHandler(priority = EventPriority.HIGH)
  public void onUse(PlayerInteractEvent event) {
    if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND || event.getClickedBlock() == null
      || !forges.contains(key(event.getClickedBlock()))) {
      return;
    }
    event.setCancelled(true);
    open(event.getPlayer());
  }

  private long price(Map<String, Integer> ench) {
    return COINS[Enchants.rarityOf(ench).ordinal()];
  }

  private void open(Player p) {
    ItemStack hand = p.getInventory().getItemInMainHand();
    Map<String, Integer> ench = rpg.enchants.read(hand);
    Gui g = new Gui();
    g.inventory = Bukkit.createInventory(g, 27, "Spirit Forge");
    if (ench.isEmpty()) {
      g.inventory.setItem(13, icon(Material.BARRIER, "§cHold a bending tome or enchanted gear",
        List.of("§7Then right-click the forge again.", "§8/guide spirit forge")));
      p.openInventory(g.inventory);
      return;
    }
    long coins = price(ench);
    String weakest = weakest(ench);
    Enchants.Def d = Enchants.DEFS.get(weakest);
    g.inventory.setItem(13, hand.clone());
    g.inventory.setItem(11, icon(Material.AMETHYST_SHARD, "§bReroll " + d.name() + " " + Enchants.roman(ench.get(weakest)),
      List.of("§7Replaces your weakest enchant with a random one.", "§7Could be better, could be worse.",
        "§6Cost: " + coins + " coins + 1 Spirit Shard", "§7You have " + Items.count(p, Items.SHARD) + " shards.")));
    boolean maxed = ench.get(weakest) >= d.max();
    g.inventory.setItem(15, icon(maxed ? Material.GRAY_DYE : Material.NETHER_STAR,
      maxed ? "§7Already maxed" : "§dEmpower " + d.name() + " to " + Enchants.roman(ench.get(weakest) + 1),
      maxed ? List.of("§7Your weakest enchant is already at max.") : List.of("§7Raises your weakest enchant by one level.",
        "§6Cost: " + coins * 2 + " coins + 2 Spirit Shards", "§7You have " + Items.count(p, Items.SHARD) + " shards.")));
    p.openInventory(g.inventory);
  }

  private static ItemStack icon(Material m, String name, List<String> lore) {
    ItemStack item = new ItemStack(m);
    ItemMeta meta = item.getItemMeta();
    meta.setDisplayName(name);
    meta.setLore(lore);
    item.setItemMeta(meta);
    return item;
  }

  /** Lowest level enchant (ties: random). */
  private static String weakest(Map<String, Integer> ench) {
    List<String> low = new ArrayList<>();
    int min = Integer.MAX_VALUE;
    for (Map.Entry<String, Integer> e : ench.entrySet()) {
      if (e.getValue() < min) {
        min = e.getValue();
        low.clear();
      }
      if (e.getValue() == min) {
        low.add(e.getKey());
      }
    }
    return low.get(ThreadLocalRandom.current().nextInt(low.size()));
  }

  @EventHandler(priority = EventPriority.LOWEST)
  public void onClick(InventoryClickEvent event) {
    if (!(event.getView().getTopInventory().getHolder() instanceof Gui g)) {
      return;
    }
    event.setCancelled(true);
    if (!(event.getWhoClicked() instanceof Player p) || event.getClickedInventory() != g.inventory) {
      return;
    }
    int slot = event.getSlot();
    if (slot != 11 && slot != 15) {
      return;
    }
    ItemStack hand = p.getInventory().getItemInMainHand();
    Map<String, Integer> ench = rpg.enchants.read(hand);
    if (ench.isEmpty()) {
      return;
    }
    String weakest = weakest(ench);
    Enchants.Def d = Enchants.DEFS.get(weakest);
    long coins = price(ench);
    boolean empower = slot == 15;
    if (empower && ench.get(weakest) >= d.max()) {
      return;
    }
    int shards = empower ? 2 : 1;
    long cost = empower ? coins * 2 : coins;
    if (Items.count(p, Items.SHARD) < shards) {
      Rpg.msg(p, "You need " + shards + " Spirit Shard" + (shards > 1 ? "s" : "") + ". /guide spirit shard", NamedTextColor.RED);
      return;
    }
    if (!rpg.spend(p, cost)) {
      Rpg.msg(p, "You need " + cost + " coins.", NamedTextColor.RED);
      return;
    }
    Items.take(p, Items.SHARD, shards);
    Map<String, Integer> out = new LinkedHashMap<>(ench);
    if (empower) {
      out.put(weakest, ench.get(weakest) + 1);
      Rpg.msg(p, d.name() + " empowered to " + Enchants.roman(ench.get(weakest) + 1) + "!", NamedTextColor.LIGHT_PURPLE);
    } else {
      out.remove(weakest);
      List<String> pool = new ArrayList<>(Enchants.DEFS.keySet());
      pool.removeAll(out.keySet());
      pool.remove(weakest);
      boolean legendary = Enchants.rarityOf(ench) == Enchants.Rarity.LEGENDARY;
      if (!legendary) {
        pool.remove("avatars_echo");
      }
      String pick = pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
      Enchants.Def nd = Enchants.DEFS.get(pick);
      int lvl = Math.max(1, Math.min(nd.max(), ench.get(weakest) + ThreadLocalRandom.current().nextInt(-1, 2)));
      out.put(pick, lvl);
      Rpg.msg(p, d.name() + " became " + nd.name() + " " + Enchants.roman(lvl) + ".", NamedTextColor.LIGHT_PURPLE);
    }
    p.getInventory().setItemInMainHand(rpg.enchants.rewrite(hand, out));
    p.playSound(p.getLocation(), "block.anvil.use", 0.8f, 1.3f);
    p.playSound(p.getLocation(), "block.enchantment_table.use", 0.8f, 1.0f);
    open(p);
  }
}
