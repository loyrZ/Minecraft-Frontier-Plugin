package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Chunk;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.ChunkLoadEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

/**
 * Fast travel shrines. One small stone shrine with a lodestone appears in every ~480x480 area of the overworld
 * (on natural, flat-ish ground). Right-click the lodestone to discover it and open the travel menu.
 * You can travel to any shrine you've discovered (and spawn) for a few coins, but not in combat.
 */
final class Shrines implements Listener {
  private static final int CELL = 480;
  private static final String[] A = {"Whispering", "Ember", "Stone", "Tide", "Sky", "Hollow", "Jade", "Ashen", "Silver", "Moon",
    "Sun", "Misty", "Iron", "Crimson", "Frozen", "Golden"};
  private static final String[] B = {"Pines", "Spire", "Falls", "Hollow", "Ridge", "Steppe", "Grove", "Mesa", "Shore", "Peak",
    "Vale", "Crossing", "Basin", "Bluff", "Meadow", "Gate"};
  private static final Set<String> GROUND = Set.of("GRASS_BLOCK", "DIRT", "COARSE_DIRT", "ROOTED_DIRT", "PODZOL", "MYCELIUM", "SAND",
    "RED_SAND", "SANDSTONE", "RED_SANDSTONE", "STONE", "DEEPSLATE", "ANDESITE", "DIORITE", "GRANITE", "TUFF", "CALCITE", "GRAVEL",
    "CLAY", "MUD", "MOSS_BLOCK", "SNOW_BLOCK", "DIRT_PATH");

  record Shrine(String id, String name, String world, int x, int y, int z) {
    Location lodestone() {
      World w = Bukkit.getWorld(world);
      return w == null ? null : new Location(w, x, y, z);
    }
  }

  static final class Gui implements RpgGui {
    Inventory inventory;
    final Map<Integer, Shrine> targets = new HashMap<>();
    Shrine from;

    @Override
    public Inventory getInventory() {
      return inventory;
    }
  }

  private final Rpg rpg;
  private final File file;
  private final Map<String, Shrine> byId = new HashMap<>();
  private final Map<String, Shrine> byBlock = new HashMap<>();
  private final Set<String> cellsDone = new HashSet<>();
  private boolean dirty;

  Shrines(Rpg rpg) {
    this.rpg = rpg;
    this.file = new File(rpg.plugin.getDataFolder(), "shrines.yml");
    load();
    Bukkit.getScheduler().runTaskTimer(rpg.plugin, () -> {
      if (dirty) {
        saveAll();
      }
    }, 1200L, 1200L);
  }

  // ======================================================================= storage

  private void load() {
    if (!file.isFile()) {
      return;
    }
    YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
    cellsDone.addAll(y.getStringList("cells"));
    for (String s : y.getStringList("shrines")) {
      String[] p = s.split(";");
      if (p.length == 6) {
        add(new Shrine(p[0], p[1], p[2], Integer.parseInt(p[3]), Integer.parseInt(p[4]), Integer.parseInt(p[5])));
      }
    }
  }

  void saveAll() {
    YamlConfiguration y = new YamlConfiguration();
    y.set("cells", new ArrayList<>(cellsDone));
    List<String> list = new ArrayList<>();
    for (Shrine s : byId.values()) {
      list.add(s.id() + ";" + s.name() + ";" + s.world() + ";" + s.x() + ";" + s.y() + ";" + s.z());
    }
    y.set("shrines", list);
    try {
      y.save(file);
      dirty = false;
    } catch (IOException e) {
      rpg.plugin.getLogger().warning("Could not save shrines: " + e);
    }
  }

  private void add(Shrine s) {
    byId.put(s.id(), s);
    byBlock.put(s.world() + ":" + s.x() + ":" + s.y() + ":" + s.z(), s);
  }

  // ======================================================================= generation

  private static long hash(long a, long b, long salt) {
    long h = a * 0x9E3779B97F4A7C15L ^ b * 0xC2B2AE3D27D4EB4FL ^ salt;
    h ^= h >>> 33;
    h *= 0xff51afd7ed558ccdL;
    h ^= h >>> 33;
    return h;
  }

  @EventHandler
  public void onChunk(ChunkLoadEvent event) {
    Chunk chunk = event.getChunk();
    World w = chunk.getWorld();
    if (w.getEnvironment() != World.Environment.NORMAL) {
      return;
    }
    int bx = chunk.getX() << 4;
    int bz = chunk.getZ() << 4;
    int cellX = Math.floorDiv(bx, CELL);
    int cellZ = Math.floorDiv(bz, CELL);
    String cell = w.getName() + ":" + cellX + ":" + cellZ;
    if (cellsDone.contains(cell)) {
      return;
    }
    long h = hash(cellX, cellZ, 0x5A17E5L);
    int sx = cellX * CELL + 64 + (int) Math.floorMod(h, (long) (CELL - 128));
    int sz = cellZ * CELL + 64 + (int) Math.floorMod(h >>> 20, (long) (CELL - 128));
    if ((sx >> 4) != chunk.getX() || (sz >> 4) != chunk.getZ()) {
      return;
    }
    // keep the 5x5 inside this chunk
    int lx = Math.max(2, Math.min(13, sx & 15));
    int lz = Math.max(2, Math.min(13, sz & 15));
    int x = bx + lx;
    int z = bz + lz;
    cellsDone.add(cell);
    dirty = true;
    Bukkit.getScheduler().runTaskLater(rpg.plugin, () -> build(w, x, z, h), 2L);
  }

  private void build(World w, int x, int z, long h) {
    int y = w.getHighestBlockYAt(x, z);
    Block center = w.getBlockAt(x, y, z);
    for (int i = 0; i < 3 && !center.getType().isSolid(); i++) {
      y--;
      center = w.getBlockAt(x, y, z);
    }
    for (int dx = -2; dx <= 2; dx++) {
      for (int dz = -2; dz <= 2; dz++) {
        int gy = w.getHighestBlockYAt(x + dx, z + dz);
        Block b = w.getBlockAt(x + dx, gy, z + dz);
        for (int i = 0; i < 3 && !b.getType().isSolid(); i++) {
          gy--;
          b = w.getBlockAt(x + dx, gy, z + dz);
        }
        String type = b.getType().name();
        boolean natural = GROUND.contains(type) || (type.endsWith("TERRACOTTA") && !type.contains("GLAZED"));
        if (!natural || Math.abs(gy - y) > 2) {
          return; // water, trees, builds or too steep: no shrine in this area
        }
      }
    }
    for (int dx = -2; dx <= 2; dx++) {
      for (int dz = -2; dz <= 2; dz++) {
        w.getBlockAt(x + dx, y, z + dz).setType(dx == 0 && dz == 0 ? Material.CHISELED_STONE_BRICKS : Material.STONE_BRICKS);
        for (int dy = 1; dy <= 4; dy++) {
          w.getBlockAt(x + dx, y + dy, z + dz).setType(Material.AIR);
        }
        for (int dy = -3; dy < 0; dy++) {
          Block below = w.getBlockAt(x + dx, y + dy, z + dz);
          if (below.isPassable()) {
            below.setType(Material.STONE_BRICKS);
          }
        }
      }
    }
    w.getBlockAt(x, y + 1, z).setType(Material.LODESTONE);
    for (int[] c : new int[][]{{-2, -2}, {-2, 2}, {2, -2}, {2, 2}}) {
      w.getBlockAt(x + c[0], y + 1, z + c[1]).setType(Material.MOSSY_STONE_BRICK_WALL);
      w.getBlockAt(x + c[0], y + 2, z + c[1]).setType(Material.MOSSY_STONE_BRICK_WALL);
      w.getBlockAt(x + c[0], y + 3, z + c[1]).setType(Material.SOUL_LANTERN);
    }
    String name = "Shrine of the " + A[(int) Math.floorMod(h >>> 8, (long) A.length)] + " " + B[(int) Math.floorMod(h >>> 14, (long) B.length)];
    Shrine s = new Shrine(Long.toHexString(h & 0xffffffffL), name, w.getName(), x, y + 1, z);
    add(s);
    dirty = true;
    label(w, s);
  }

  private void label(World w, Shrine s) {
    try {
      Location at = new Location(w, s.x() + 0.5, s.y() + 1.6, s.z() + 0.5);
      w.spawn(at, org.bukkit.entity.TextDisplay.class, td -> {
        td.text(Component.text(s.name(), NamedTextColor.AQUA));
        td.setBillboard(org.bukkit.entity.Display.Billboard.CENTER);
      });
    } catch (Throwable ignored) {
      // floating names are just decoration
    }
  }

  // ======================================================================= use

  @EventHandler(priority = EventPriority.HIGH)
  public void onUse(PlayerInteractEvent event) {
    if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND || event.getClickedBlock() == null) {
      return;
    }
    Block b = event.getClickedBlock();
    if (b.getType() != Material.LODESTONE) {
      return;
    }
    Shrine s = byBlock.get(b.getWorld().getName() + ":" + b.getX() + ":" + b.getY() + ":" + b.getZ());
    if (s == null) {
      return;
    }
    event.setCancelled(true);
    Player p = event.getPlayer();
    Rpg.Profile pr = rpg.profile(p.getUniqueId());
    if (pr.shrines.add(s.id())) {
      pr.dirty = true;
      p.showTitle(net.kyori.adventure.title.Title.title(Component.text("Shrine discovered", NamedTextColor.AQUA),
        Component.text(s.name(), NamedTextColor.WHITE),
        net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(200), java.time.Duration.ofSeconds(2), java.time.Duration.ofMillis(500))));
      Sfx.play(p, "shrine.unlock", org.bukkit.SoundCategory.PLAYERS, 0.7f, 1f);
      rpg.addAdvXp(p, 40);
      rpg.quests.onShrine(p);
    }
    open(p, s);
  }

  private static long cost(Location from, Location to) {
    if (!from.getWorld().equals(to.getWorld())) {
      return 50;
    }
    return 5 + Math.round(from.distance(to) / 100.0);
  }

  private void open(Player p, Shrine here) {
    Gui g = new Gui();
    g.from = here;
    g.inventory = Bukkit.createInventory(g, 54, "Fast Travel");
    Location from = here.lodestone();
    List<Shrine> list = new ArrayList<>();
    list.add(new Shrine("spawn", "Spawn", Bukkit.getWorlds().get(0).getName(), 0, 0, 0));
    for (String id : rpg.profile(p.getUniqueId()).shrines) {
      Shrine s = byId.get(id);
      if (s != null) {
        list.add(s);
      }
    }
    int slot = 0;
    for (Shrine s : list) {
      if (slot >= 54) {
        break;
      }
      Location to = target(s);
      if (to == null) {
        continue;
      }
      boolean isHere = s.id().equals(here.id());
      ItemStack icon = new ItemStack(isHere ? Material.ENDER_EYE : s.id().equals("spawn") ? Material.COMPASS : Material.LODESTONE);
      ItemMeta meta = icon.getItemMeta();
      meta.setDisplayName((isHere ? "§a" : "§b") + s.name());
      long c = cost(from, to);
      meta.setLore(isHere ? List.of("§7You are here.") : List.of(
        "§7Distance: " + (from.getWorld().equals(to.getWorld()) ? (int) from.distance(to) + " blocks" : "another world"),
        "§6Cost: " + c + " coins", "§aClick to travel"));
      icon.setItemMeta(meta);
      g.inventory.setItem(slot, icon);
      if (!isHere) {
        g.targets.put(slot, s);
      }
      slot++;
    }
    p.openInventory(g.inventory);
  }

  private static Location target(Shrine s) {
    if (s.id().equals("spawn")) {
      return Bukkit.getWorlds().get(0).getSpawnLocation();
    }
    Location l = s.lodestone();
    return l == null ? null : l.clone().add(0.5, 1, 1.5);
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
    Shrine s = g.targets.get(event.getSlot());
    if (s == null) {
      return;
    }
    Location to = target(s);
    if (to == null) {
      return;
    }
    if (rpg.inCombat(p)) {
      Rpg.msg(p, "You can't fast travel in combat.", NamedTextColor.RED);
      return;
    }
    long c = cost(g.from.lodestone(), to);
    if (!rpg.spend(p, c)) {
      Rpg.msg(p, "Travel costs " + c + " coins (you have " + rpg.coins(p) + ").", NamedTextColor.RED);
      return;
    }
    p.closeInventory();
    p.teleport(to);
    p.playSound(to, "frontier:shrine.travel", org.bukkit.SoundCategory.PLAYERS, 0.7f, 1f);
    Rpg.msg(p, "Traveled to " + s.name() + " for " + c + " coins.", NamedTextColor.AQUA);
  }

  /** Shrine platforms are off limits to Reckoning diggers too. */
  boolean isProtected(Block b) {
    for (Shrine s : byId.values()) {
      if (s.world().equals(b.getWorld().getName()) && Math.abs(b.getX() - s.x()) <= 2 && Math.abs(b.getZ() - s.z()) <= 2
        && b.getY() >= s.y() - 1 && b.getY() <= s.y() + 3) {
        return true;
      }
    }
    return false;
  }

  @EventHandler(ignoreCancelled = true)
  public void onBreak(BlockBreakEvent event) {
    Block b = event.getBlock();
    for (Shrine s : byId.values()) {
      if (s.world().equals(b.getWorld().getName()) && Math.abs(b.getX() - s.x()) <= 2 && Math.abs(b.getZ() - s.z()) <= 2
        && b.getY() >= s.y() - 1 && b.getY() <= s.y() + 3) {
        if (!(event.getPlayer().isOp() && event.getPlayer().isSneaking())) {
          event.setCancelled(true);
          Rpg.msg(event.getPlayer(), "Shrines can't be broken.", NamedTextColor.GRAY);
        }
        return;
      }
    }
  }
}
