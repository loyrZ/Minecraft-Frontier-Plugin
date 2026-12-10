package dev.bendingbooks;

import java.io.File;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.registry.Registries;
import me.moros.bending.api.user.User;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/**
 * 1.3.1 one-time fixes:
 * 1. 1.3.0 saved coins/levels into players/&lt;uuid&gt;.yml, the same file that holds learned abilities, so each
 *    overwrote the other. RPG data now lives in rpg/. Anything 1.3.0 wrote there is moved over.
 * 2. Everyone keeps only the abilities they could get inside the safe zone (tier 1 books + starter).
 *    Higher tiers have to be found again out in the world (their books can drop again).
 * 3. If 1.3.0 wiped someone's learned list, their tier 1 abilities are restored from their binds when they join.
 */
final class Migration implements Listener {
  private static final String[] RPG_KEYS = {"coins", "adventure-xp", "quests", "shrines", "bought", "bought-day"};

  private final BendingBooksPlugin plugin;
  private final File marker;
  private final Set<String> pending = new HashSet<>();

  private Migration(BendingBooksPlugin plugin) {
    this.plugin = plugin;
    this.marker = new File(plugin.getDataFolder(), "migration-1.3.1.txt");
  }

  static void install(BendingBooksPlugin plugin) {
    Migration m = new Migration(plugin);
    plugin.getServer().getPluginManager().registerEvents(m, plugin);
    Bukkit.getScheduler().runTask(plugin, m::runOnce);
  }

  private PlayerData data() {
    try {
      Field f = BendingBooksPlugin.class.getDeclaredField("data");
      f.setAccessible(true);
      return (PlayerData) f.get(plugin);
    } catch (Exception e) {
      return null;
    }
  }

  private boolean safeZoneTier(AbilityDescription desc) {
    Progression prog = plugin.progression();
    return prog != null && prog.tierOf(desc) <= 1;
  }

  private void runOnce() {
    if (marker.isFile()) {
      try {
        for (String line : Files.readAllLines(marker.toPath(), StandardCharsets.UTF_8)) {
          if (!line.isBlank() && !line.startsWith("#")) {
            pending.add(line.trim());
          }
        }
      } catch (Exception ignored) {
      }
      return;
    }
    File players = new File(plugin.getDataFolder(), "players");
    File rpg = new File(plugin.getDataFolder(), "rpg");
    rpg.mkdirs();
    File[] files = players.listFiles();
    int removed = 0;
    int people = 0;
    if (files != null) {
      for (File file : files) {
        if (!file.getName().endsWith(".yml")) {
          continue;
        }
        String id = file.getName().substring(0, file.getName().length() - 4);
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
        // 1. rescue RPG data
        File rpgFile = new File(rpg, file.getName());
        if (!rpgFile.isFile() && (y.contains("coins") || y.contains("adventure-xp"))) {
          YamlConfiguration r = new YamlConfiguration();
          for (String k : RPG_KEYS) {
            if (y.contains(k)) {
              r.set(k, y.get(k));
            }
          }
          try {
            r.save(rpgFile);
          } catch (Exception e) {
            plugin.getLogger().warning("Could not move RPG data for " + id + ": " + e);
          }
        }
        // 2. keep only safe-zone abilities
        List<String> keep = new ArrayList<>();
        for (String key : y.getStringList("learned")) {
          AbilityDescription desc = Registries.ABILITIES.fromString(key);
          if (desc != null && safeZoneTier(desc)) {
            keep.add(key);
          } else {
            removed++;
          }
        }
        YamlConfiguration out = new YamlConfiguration();
        out.set("learned", keep);
        try {
          out.save(file);
        } catch (Exception e) {
          plugin.getLogger().warning("Could not rewrite abilities for " + id + ": " + e);
        }
        try {
          UUID uuid = UUID.fromString(id);
          DupeGuard.forgetOffered(uuid, k -> {
            AbilityDescription d = Registries.ABILITIES.fromString(k);
            return d == null || !safeZoneTier(d);
          });
        } catch (IllegalArgumentException ignored) {
        }
        pending.add(id);
        people++;
      }
    }
    PlayerData data = data();
    for (Player p : Bukkit.getOnlinePlayers()) {
      if (data != null) {
        data.unload(p.getUniqueId());
      }
    }
    savePending();
    plugin.getLogger().info("Migration 1.3.1: " + people + " players reset to safe-zone abilities (" + removed + " higher-tier abilities removed).");
    for (Player p : Bukkit.getOnlinePlayers()) {
      fix(p);
    }
  }

  private void savePending() {
    List<String> lines = new ArrayList<>();
    lines.add("# Players still to be fixed on their next join. Delete this file only if you want the reset to run again.");
    lines.addAll(pending);
    try {
      Files.write(marker.toPath(), lines, StandardCharsets.UTF_8);
    } catch (Exception e) {
      plugin.getLogger().warning("Could not save migration list: " + e);
    }
  }

  @EventHandler
  public void onJoin(PlayerJoinEvent event) {
    Player p = event.getPlayer();
    if (pending.contains(p.getUniqueId().toString())) {
      Bukkit.getScheduler().runTaskLater(plugin, () -> fix(p), 40L);
    }
  }

  /** Restores wiped tier 1 abilities from binds, clears binds of abilities they no longer know. */
  private void fix(Player p) {
    if (!p.isOnline() || !pending.contains(p.getUniqueId().toString())) {
      return;
    }
    User user = BendingBooksPlugin.user(p);
    PlayerData data = data();
    if (user == null || data == null || plugin.pool() == null) {
      return;
    }
    UUID uuid = p.getUniqueId();
    Element element = BendingBooksPlugin.elementOf(user);
    int restored = 0;
    if (data.learned(uuid).isEmpty()) {
      List<AbilityDescription> bound = new ArrayList<>();
      for (int slot = 1; slot <= 9; slot++) {
        bound.add(user.boundAbility(slot));
      }
      File page = new File(plugin.getDataFolder(), "pages/" + uuid + ".txt");
      if (page.isFile()) {
        try {
          List<String> lines = Files.readAllLines(page.toPath(), StandardCharsets.UTF_8);
          for (int i = 1; i < lines.size(); i++) {
            if (!lines.get(i).isBlank()) {
              bound.add(Registries.ABILITIES.fromString(lines.get(i).trim()));
            }
          }
        } catch (Exception ignored) {
        }
      }
      for (AbilityDescription d : bound) {
        if (d != null && plugin.pool().isManaged(d) && safeZoneTier(d) && (element == null || d.elements().contains(element))) {
          if (data.learn(uuid, d.key().asString())) {
            restored++;
          }
        }
      }
    }
    int cleared = 0;
    for (int slot = 1; slot <= 9; slot++) {
      AbilityDescription d = user.boundAbility(slot);
      if (d != null && plugin.pool().isManaged(d) && !plugin.knows(uuid, d)) {
        user.clearSlot(slot);
        cleared++;
      }
    }
    plugin.refresh(p);
    pending.remove(uuid.toString());
    savePending();
    p.sendMessage(Component.text("The world changed: you keep the abilities you can learn in the safe zone. "
      + "Stronger books are out past the safe zone now." + (restored > 0 ? " (Restored " + restored + " abilities.)" : ""), NamedTextColor.GOLD));
    if (cleared > 0) {
      p.sendMessage(Component.text(cleared + " bound abilities were unbound. Find their books out in the wilds to learn them again.", NamedTextColor.GRAY));
    }
  }
}
