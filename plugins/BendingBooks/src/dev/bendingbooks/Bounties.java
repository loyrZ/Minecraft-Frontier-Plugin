package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;

/**
 * Player-placed bounties. /bounty place &lt;player&gt; &lt;coins&gt; (anonymous, min 50). Bounties stack.
 * Kill a bountied player outside the safe zone (not your party) to collect it all.
 * Only bounty amounts are public, never how many coins anyone has.
 */
final class Bounties implements Listener {
  static final long MIN = 50;

  private final Rpg rpg;
  private final File file;
  private final Map<UUID, Long> bounties = new HashMap<>();
  private final Map<UUID, String> names = new HashMap<>();

  Bounties(Rpg rpg) {
    this.rpg = rpg;
    this.file = new File(rpg.plugin.getDataFolder(), "bounties.yml");
    if (file.isFile()) {
      YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
      for (String line : y.getStringList("bounties")) {
        String[] p = line.split(";");
        if (p.length == 3) {
          try {
            bounties.put(UUID.fromString(p[0]), Long.parseLong(p[1]));
            names.put(UUID.fromString(p[0]), p[2]);
          } catch (Exception ignored) {
          }
        }
      }
    }
  }

  private void save() {
    List<String> lines = new ArrayList<>();
    bounties.forEach((id, amount) -> lines.add(id + ";" + amount + ";" + names.getOrDefault(id, "?")));
    YamlConfiguration y = new YamlConfiguration();
    y.set("bounties", lines);
    try {
      y.save(file);
    } catch (IOException e) {
      rpg.plugin.getLogger().warning("Could not save bounties: " + e);
    }
  }

  long on(UUID id) {
    return bounties.getOrDefault(id, 0L);
  }

  @EventHandler
  public void onDeath(PlayerDeathEvent event) {
    Player dead = event.getEntity();
    Player killer = dead.getKiller();
    Long amount = bounties.get(dead.getUniqueId());
    if (amount == null || killer == null || killer.equals(dead) || rpg.parties.same(killer.getUniqueId(), dead.getUniqueId())
      || rpg.frontier.ring(dead.getLocation()) == 0) {
      return;
    }
    bounties.remove(dead.getUniqueId());
    save();
    rpg.addCoins(killer, amount);
    rpg.profile(killer.getUniqueId()).addStat("bounties", 1);
    Bukkit.broadcast(Component.text(killer.getName() + " collected the " + amount + " coin bounty on " + dead.getName() + "!", NamedTextColor.GOLD));
  }

  BasicCommand command() {
    return new BasicCommand() {
      @Override
      public void execute(CommandSourceStack source, String[] args) {
        if (!(source.getSender() instanceof Player p)) {
          return;
        }
        if (args.length >= 3 && args[0].equalsIgnoreCase("place")) {
          Player target = Bukkit.getPlayerExact(args[1]);
          long amount;
          try {
            amount = Long.parseLong(args[2]);
          } catch (NumberFormatException e) {
            amount = -1;
          }
          if (target == null || target.equals(p) || amount < MIN) {
            Rpg.msg(p, "Usage: /bounty place <online player> <coins> (at least " + MIN + ")", NamedTextColor.GRAY);
            return;
          }
          if (!rpg.spend(p, amount)) {
            Rpg.msg(p, "You don't have enough coins for that.", NamedTextColor.RED);
            return;
          }
          long total = bounties.merge(target.getUniqueId(), amount, Long::sum);
          names.put(target.getUniqueId(), target.getName());
          save();
          Bukkit.broadcast(Component.text("Someone put a bounty on " + target.getName() + ". It's now worth " + total + " coins.", NamedTextColor.RED));
          return;
        }
        if (bounties.isEmpty()) {
          Rpg.msg(p, "No bounties right now. /bounty place <player> <coins>", NamedTextColor.GRAY);
          return;
        }
        Rpg.msg(p, "Bounties (collect by killing them outside the safe zone):", NamedTextColor.RED);
        bounties.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).limit(10)
          .forEach(e -> Rpg.msg(p, "  " + names.getOrDefault(e.getKey(), "?") + ": " + e.getValue() + " coins", NamedTextColor.YELLOW));
      }

      @Override
      public java.util.Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
          return List.of("place", "list");
        }
        List<String> out = new ArrayList<>();
        for (Player pl : Bukkit.getOnlinePlayers()) {
          out.add(pl.getName());
        }
        return out;
      }
    };
  }
}
