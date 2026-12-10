package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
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
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;

/**
 * 1.5.0 The Haven Beacon. An admin places it once in the safe zone. While it burns, the safe zone is protected:
 * no PvP, no wild spawns, and the dead can't dig into it. Reckoning breachers attack it. If it falls,
 * the safe zone becomes the Outskirts until players relight it together with 20 Spirit Shards.
 */
final class SafeBeacon implements Listener {
  private static SafeBeacon instance;

  final Rpg rpg;
  private final File file;
  private final double maxHp;
  private final int relightCost;
  private String worldName;
  private int x;
  private int y;
  private int z;
  private boolean set;
  private boolean down;
  private double hp;
  private int shards;
  private long lastHit;
  private long lastWarn;
  private final Set<UUID> contributors = new HashSet<>();
  private final BossBar bar = BossBar.bossBar(Component.text("Haven Beacon"), 1f, BossBar.Color.GREEN, BossBar.Overlay.NOTCHED_10);
  private final Set<UUID> viewers = new HashSet<>();
  private int ticks;

  SafeBeacon(Rpg rpg) {
    this.rpg = rpg;
    this.file = new File(rpg.plugin.getDataFolder(), "beacon.yml");
    this.maxHp = rpg.plugin.getConfig().getDouble("beacon.health", 1500);
    this.relightCost = rpg.plugin.getConfig().getInt("beacon.relight-shards", 20);
    load();
    instance = this;
    Bukkit.getScheduler().runTaskTimer(rpg.plugin, this::tick, 40L, 20L);
  }

  /** True when the safe zone has lost its protection. */
  static boolean down() {
    SafeBeacon b = instance;
    return b != null && b.set && b.down;
  }

  boolean standing() {
    return set && !down && world() != null;
  }

  World world() {
    return set ? Bukkit.getWorld(worldName) : null;
  }

  Location location() {
    World w = world();
    return w == null ? null : new Location(w, x + 0.5, y + 0.5, z + 0.5);
  }

  private boolean isBeacon(Block b) {
    return set && b.getX() == x && b.getY() == y && b.getZ() == z && b.getWorld().getName().equals(worldName);
  }

  /** The beacon and the pyramid under it. */
  boolean isProtected(Block b) {
    if (!set || !b.getWorld().getName().equals(worldName)) {
      return false;
    }
    if (isBeacon(b)) {
      return true;
    }
    int dy = y - b.getY();
    return dy >= 1 && dy <= 4 && Math.abs(b.getX() - x) <= dy && Math.abs(b.getZ() - z) <= dy;
  }

  // ======================================================================= damage

  void damage(double amount) {
    if (!standing()) {
      return;
    }
    hp -= amount;
    long now = System.currentTimeMillis();
    lastHit = now;
    Location c = location();
    c.getWorld().spawnParticle(Particle.CRIT, c, 6, 0.4, 0.4, 0.4, 0.1);
    if (ticks % 2 == 0) {
      Sfx.at(c, "beacon.crack", org.bukkit.SoundCategory.BLOCKS, 0.5f, Sfx.vary());
    }
    if (now - lastWarn > 30_000) {
      lastWarn = now;
      Bukkit.broadcast(Component.text("⛨ The Haven Beacon is under attack! (" + (int) Math.max(0, hp) + "/" + (int) maxHp + ")",
        NamedTextColor.RED));
    }
    if (hp <= 0) {
      fall();
    }
  }

  private void fall() {
    down = true;
    hp = 0;
    shards = 0;
    contributors.clear();
    save();
    Location c = location();
    c.getWorld().playSound(c, "block.beacon.deactivate", 1f, 0.5f);
    Sfx.at(c, "beacon.fall", org.bukkit.SoundCategory.BLOCKS, 1.5f, 1f);
    c.getWorld().strikeLightningEffect(c);
    c.getWorld().spawnParticle(Particle.LARGE_SMOKE, c, 80, 1.5, 2, 1.5, 0.05);
    for (Player p : Bukkit.getOnlinePlayers()) {
      p.showTitle(Title.title(Component.text("THE HAVEN HAS FALLEN", NamedTextColor.DARK_RED),
        Component.text("The safe zone has lost its protection.", NamedTextColor.GRAY)));
      Sfx.play(p, "beacon.fall", org.bukkit.SoundCategory.AMBIENT, 0.4f, 1f);
    }
    Bukkit.broadcast(Component.text("⛨ The Haven Beacon went dark. Spawn is open: PvP is on, monsters roam it and the dead can dig in. "
      + "Right-click the beacon with Spirit Shards to relight it (" + relightCost + " needed, everyone can chip in).", NamedTextColor.RED));
  }

  private void relight() {
    down = false;
    hp = maxHp;
    for (UUID id : contributors) {
      Player p = Bukkit.getPlayer(id);
      Rpg.Profile pr = rpg.profile(id);
      pr.addStat("relit", 1);
      if (p != null) {
        Sfx.play(p, "ui.title", org.bukkit.SoundCategory.PLAYERS, 0.7f, 1f);
      }
    }
    contributors.clear();
    shards = 0;
    save();
    Location c = location();
    c.getWorld().playSound(c, "block.beacon.activate", 1f, 0.8f);
    Sfx.at(c, "beacon.relight", org.bukkit.SoundCategory.BLOCKS, 1.5f, 1f);
    c.getWorld().spawnParticle(Particle.END_ROD, c, 120, 0.6, 6, 0.6, 0.05);
    for (Player p : Bukkit.getOnlinePlayers()) {
      p.showTitle(Title.title(Component.text("The Haven burns again", NamedTextColor.GOLD),
        Component.text("The safe zone is protected.", NamedTextColor.GRAY)));
    }
  }

  // ======================================================================= every second

  private void tick() {
    ticks++;
    World w = world();
    if (w == null) {
      return;
    }
    if (ticks == 1 && rpg.frontier.distance(location()) > rpg.frontier.safeRadius()) {
      rpg.plugin.getLogger().warning("The Haven Beacon at " + x + " " + y + " " + z + " is outside the safe zone (300 blocks around 0,0). "
        + "Put a beacon inside it and run /frontier beacon again.");
    }
    long now = System.currentTimeMillis();
    if (!down && hp < maxHp && now - lastHit > 20_000) {
      hp = Math.min(maxHp, hp + maxHp / 300); // back to full in about 5 minutes
    }
    Location c = location();
    boolean show = down || hp < maxHp;
    Set<UUID> now2 = new HashSet<>();
    if (show) {
      for (Player p : w.getPlayers()) {
        if (p.getLocation().distanceSquared(c) < 96 * 96) {
          now2.add(p.getUniqueId());
        }
      }
    }
    for (UUID v : viewers) {
      if (!now2.contains(v)) {
        Player p = Bukkit.getPlayer(v);
        if (p != null) {
          p.hideBossBar(bar);
        }
      }
    }
    for (UUID v : now2) {
      Player p = Bukkit.getPlayer(v);
      if (p != null) {
        p.showBossBar(bar);
      }
    }
    viewers.clear();
    viewers.addAll(now2);
    if (down) {
      bar.name(Component.text("⛨ The Haven Beacon is dark  (" + shards + "/" + relightCost + " Spirit Shards to relight)", NamedTextColor.DARK_PURPLE));
      bar.progress(Math.min(1f, shards / (float) relightCost));
      bar.color(BossBar.Color.PURPLE);
      if (ticks % 3 == 0) {
        w.spawnParticle(Particle.LARGE_SMOKE, c.clone().add(0, 0.8, 0), 6, 0.2, 0.3, 0.2, 0.01);
      }
    } else {
      float pct = (float) Math.max(0, Math.min(1, hp / maxHp));
      bar.name(Component.text("⛨ Haven Beacon  " + (int) Math.ceil(hp) + "/" + (int) maxHp, pct > 0.6 ? NamedTextColor.GREEN
        : pct > 0.3 ? NamedTextColor.YELLOW : NamedTextColor.RED));
      bar.progress(pct);
      bar.color(pct > 0.6 ? BossBar.Color.GREEN : pct > 0.3 ? BossBar.Color.YELLOW : BossBar.Color.RED);
      if (ticks % 2 == 0 && w.isChunkLoaded(x >> 4, z >> 4)) {
        w.spawnParticle(Particle.END_ROD, c.clone().add(0, 1.2, 0), 2, 0.15, 0.4, 0.15, 0.01);
      }
      if (ticks % 4 == 0 && w.isChunkLoaded(x >> 4, z >> 4)) {
        for (Player p : w.getPlayers()) {
          if (p.getLocation().distanceSquared(c) < 14 * 14) {
            Sfx.at(c, "beacon.hum", org.bukkit.SoundCategory.BLOCKS, 0.3f, 1f); // a soft hum while it burns
            break;
          }
        }
      }
    }
    if (ticks % 30 == 0) {
      save();
    }
  }

  // ======================================================================= players

  @EventHandler(priority = EventPriority.HIGH)
  public void onUse(PlayerInteractEvent event) {
    if (event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getHand() != EquipmentSlot.HAND || event.getClickedBlock() == null
      || !isBeacon(event.getClickedBlock())) {
      return;
    }
    Player p = event.getPlayer();
    ItemStack hand = p.getInventory().getItemInMainHand();
    boolean holdingShards = Items.SHARD.equals(Items.id(hand));
    if (!down) {
      if (holdingShards) {
        event.setCancelled(true);
        Rpg.msg(p, "The Haven Beacon burns: " + (int) Math.ceil(hp) + "/" + (int) maxHp + ". Shards only help when it's dark.", NamedTextColor.GREEN);
      }
      return;
    }
    event.setCancelled(true);
    if (!holdingShards) {
      Rpg.msg(p, "The Haven Beacon is dark. Hold Spirit Shards and right-click it to relight it ("
        + shards + "/" + relightCost + ").", NamedTextColor.DARK_PURPLE);
      return;
    }
    int give = Math.min(hand.getAmount(), relightCost - shards);
    hand.setAmount(hand.getAmount() - give);
    p.getInventory().setItemInMainHand(hand.getAmount() <= 0 ? null : hand);
    shards += give;
    contributors.add(p.getUniqueId());
    Location c = location();
    c.getWorld().spawnParticle(Particle.ENCHANT, c, 40, 0.5, 0.8, 0.5, 0.5);
    Sfx.at(c, "ward.place", org.bukkit.SoundCategory.BLOCKS, 0.7f, 0.8f);
    Bukkit.broadcast(Component.text("⛨ " + p.getName() + " gave " + give + " Spirit Shard" + (give == 1 ? "" : "s")
      + " to the Haven Beacon (" + shards + "/" + relightCost + ").", NamedTextColor.LIGHT_PURPLE));
    if (shards >= relightCost) {
      relight();
    }
    save();
  }

  @EventHandler(ignoreCancelled = true)
  public void onBreak(BlockBreakEvent event) {
    if (!isBeacon(event.getBlock())) {
      return;
    }
    Player p = event.getPlayer();
    if (p.isOp() && p.isSneaking()) {
      set = false;
      save();
      Rpg.msg(p, "Haven Beacon removed. The safe zone is protected without it (no beacon = nothing to defend).", NamedTextColor.YELLOW);
      return;
    }
    event.setCancelled(true);
    Rpg.msg(p, "The Haven Beacon can't be broken. Defend it.", NamedTextColor.GRAY);
  }

  @EventHandler(ignoreCancelled = true)
  public void onExplode(EntityExplodeEvent event) {
    event.blockList().removeIf(b -> isProtected(b) || (rpg.wards != null && rpg.wards.isWard(b)));
  }

  @EventHandler(ignoreCancelled = true)
  public void onBlockExplode(BlockExplodeEvent event) {
    event.blockList().removeIf(b -> isProtected(b) || (rpg.wards != null && rpg.wards.isWard(b)));
  }

  // ======================================================================= admin

  /** /frontier beacon [set|remove|heal|fall|status]. */
  boolean admin(CommandSourceStack source, String[] args) {
    if (args.length < 1 || !args[0].equalsIgnoreCase("beacon")) {
      return false;
    }
    var sender = source.getSender();
    String sub = args.length >= 2 ? args[1].toLowerCase() : "set";
    switch (sub) {
      case "set" -> {
        if (!(sender instanceof Player p)) {
          Rpg.msg(sender, "Run it in game, looking at a beacon.", NamedTextColor.RED);
          return true;
        }
        Block b = p.getTargetBlockExact(6);
        if (b == null || b.getType() != Material.BEACON) {
          Rpg.msg(p, "Look at a beacon block (within 6 blocks) and run /frontier beacon again.", NamedTextColor.RED);
          return true;
        }
        if (rpg.frontier.distance(b.getLocation()) > rpg.frontier.safeRadius() || b.getWorld().getEnvironment() != World.Environment.NORMAL) {
          Rpg.msg(p, "The Haven Beacon has to be inside the safe zone.", NamedTextColor.RED);
          return true;
        }
        worldName = b.getWorld().getName();
        x = b.getX();
        y = b.getY();
        z = b.getZ();
        set = true;
        down = false;
        hp = maxHp;
        shards = 0;
        save();
        Rpg.msg(p, "Haven Beacon set at " + x + " " + y + " " + z + " (" + (int) maxHp + " HP). Reckoning breachers will come for it.",
          NamedTextColor.GREEN);
      }
      case "remove" -> {
        set = false;
        down = false;
        save();
        Rpg.msg(sender, "Haven Beacon removed.", NamedTextColor.YELLOW);
      }
      case "heal" -> {
        if (set) {
          if (down) {
            relight();
          } else {
            hp = maxHp;
            save();
          }
        }
        Rpg.msg(sender, "Beacon restored.", NamedTextColor.GREEN);
      }
      case "fall" -> {
        if (standing()) {
          fall();
        }
      }
      default -> Rpg.msg(sender, !set ? "No Haven Beacon set. Look at a beacon in the safe zone and run /frontier beacon."
        : (down ? "Dark (" + shards + "/" + relightCost + " shards)" : "Burning: " + (int) Math.ceil(hp) + "/" + (int) maxHp)
        + " at " + worldName + " " + x + " " + y + " " + z, NamedTextColor.GRAY);
    }
    return true;
  }

  // ======================================================================= saving

  void save() {
    YamlConfiguration yml = new YamlConfiguration();
    yml.set("set", set);
    yml.set("world", worldName);
    yml.set("x", x);
    yml.set("y", y);
    yml.set("z", z);
    yml.set("down", down);
    yml.set("hp", Math.round(hp));
    yml.set("shards", shards);
    try {
      yml.save(file);
    } catch (IOException e) {
      rpg.plugin.getLogger().warning("Could not save the beacon: " + e);
    }
  }

  private void load() {
    if (!file.isFile()) {
      return;
    }
    YamlConfiguration yml = YamlConfiguration.loadConfiguration(file);
    set = yml.getBoolean("set", false);
    worldName = yml.getString("world");
    x = yml.getInt("x");
    y = yml.getInt("y");
    z = yml.getInt("z");
    down = yml.getBoolean("down", false);
    hp = yml.getDouble("hp", maxHp);
    shards = yml.getInt("shards", 0);
    if (worldName == null) {
      set = false;
    }
  }
}
