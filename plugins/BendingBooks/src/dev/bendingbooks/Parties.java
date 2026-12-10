package dev.bendingbooks;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/** Parties of up to 5: shared kill rewards and quest progress, no bending or sword damage to each other. */
final class Parties {
  static final int MAX = 5;

  private static final class Party {
    UUID leader;
    final Set<UUID> members = new LinkedHashSet<>();
  }

  private final Rpg rpg;
  private final Map<UUID, Party> byMember = new HashMap<>();
  private final Map<UUID, UUID> invites = new HashMap<>();

  Parties(Rpg rpg) {
    this.rpg = rpg;
  }

  boolean same(UUID a, UUID b) {
    Party p = byMember.get(a);
    return p != null && !a.equals(b) && p.members.contains(b);
  }

  /** The player plus party members within range (same world). */
  List<Player> nearby(Player p, double range) {
    List<Player> out = new ArrayList<>();
    out.add(p);
    Party party = byMember.get(p.getUniqueId());
    if (party == null) {
      return out;
    }
    for (UUID id : party.members) {
      Player m = Bukkit.getPlayer(id);
      if (m != null && !m.equals(p) && m.getWorld().equals(p.getWorld()) && m.getLocation().distanceSquared(p.getLocation()) <= range * range) {
        out.add(m);
      }
    }
    return out;
  }

  boolean inParty(Player p) {
    return byMember.containsKey(p.getUniqueId());
  }

  void onQuit(Player p) {
    invites.remove(p.getUniqueId());
  }

  private void tell(Party party, String text) {
    for (UUID id : party.members) {
      Player m = Bukkit.getPlayer(id);
      if (m != null) {
        m.sendMessage(Component.text("[Party] " + text, NamedTextColor.AQUA));
      }
    }
  }

  private void leave(Player p) {
    Party party = byMember.remove(p.getUniqueId());
    if (party == null) {
      return;
    }
    party.members.remove(p.getUniqueId());
    tell(party, p.getName() + " left the party.");
    if (party.members.size() <= 1) {
      for (UUID id : party.members) {
        byMember.remove(id);
        Player m = Bukkit.getPlayer(id);
        if (m != null) {
          m.sendMessage(Component.text("Your party disbanded.", NamedTextColor.GRAY));
        }
      }
      return;
    }
    if (party.leader.equals(p.getUniqueId())) {
      party.leader = party.members.iterator().next();
      Player l = Bukkit.getPlayer(party.leader);
      tell(party, (l == null ? "Someone" : l.getName()) + " is the new leader.");
    }
  }

  BasicCommand command() {
    return new BasicCommand() {
      @Override
      public void execute(CommandSourceStack source, String[] args) {
        if (!(source.getSender() instanceof Player p)) {
          return;
        }
        String sub = args.length == 0 ? "help" : args[0].toLowerCase(java.util.Locale.ROOT);
        switch (sub) {
          case "invite" -> {
            Player to = args.length > 1 ? Bukkit.getPlayerExact(args[1]) : null;
            if (to == null || to.equals(p)) {
              Rpg.msg(p, "Usage: /party invite <online player>", NamedTextColor.GRAY);
              return;
            }
            Party party = byMember.computeIfAbsent(p.getUniqueId(), k -> {
              Party n = new Party();
              n.leader = p.getUniqueId();
              n.members.add(p.getUniqueId());
              return n;
            });
            if (!party.leader.equals(p.getUniqueId())) {
              Rpg.msg(p, "Only the party leader can invite.", NamedTextColor.RED);
              return;
            }
            if (party.members.size() >= MAX) {
              Rpg.msg(p, "Parties are capped at " + MAX + ".", NamedTextColor.RED);
              return;
            }
            invites.put(to.getUniqueId(), p.getUniqueId());
            Rpg.msg(p, "Invited " + to.getName() + ".", NamedTextColor.AQUA);
            Rpg.msg(to, p.getName() + " invited you to their party. Type /party accept", NamedTextColor.AQUA);
          }
          case "accept" -> {
            UUID leader = invites.remove(p.getUniqueId());
            Party party = leader == null ? null : byMember.get(leader);
            if (party == null) {
              Rpg.msg(p, "You don't have an invite.", NamedTextColor.GRAY);
              return;
            }
            if (party.members.size() >= MAX) {
              Rpg.msg(p, "That party is full.", NamedTextColor.RED);
              return;
            }
            leave(p);
            party.members.add(p.getUniqueId());
            byMember.put(p.getUniqueId(), party);
            tell(party, p.getName() + " joined the party!");
          }
          case "leave" -> {
            if (!byMember.containsKey(p.getUniqueId())) {
              Rpg.msg(p, "You're not in a party.", NamedTextColor.GRAY);
              return;
            }
            leave(p);
            Rpg.msg(p, "You left the party.", NamedTextColor.GRAY);
          }
          case "kick" -> {
            Party party = byMember.get(p.getUniqueId());
            Player who = args.length > 1 ? Bukkit.getPlayerExact(args[1]) : null;
            if (party == null || !party.leader.equals(p.getUniqueId()) || who == null || !party.members.contains(who.getUniqueId())) {
              Rpg.msg(p, "Usage (leader only): /party kick <member>", NamedTextColor.GRAY);
              return;
            }
            leave(who);
            Rpg.msg(who, "You were removed from the party.", NamedTextColor.GRAY);
          }
          case "list" -> {
            Party party = byMember.get(p.getUniqueId());
            if (party == null) {
              Rpg.msg(p, "You're not in a party.", NamedTextColor.GRAY);
              return;
            }
            StringBuilder sb = new StringBuilder("Party: ");
            for (UUID id : party.members) {
              Player m = Bukkit.getPlayer(id);
              sb.append(m == null ? "?" : m.getName()).append(id.equals(party.leader) ? " (leader)" : "").append("  ");
            }
            Rpg.msg(p, sb.toString(), NamedTextColor.AQUA);
          }
          default -> {
            Rpg.msg(p, "/party invite <player>, /party accept, /party leave, /party kick <player>, /party list, /p <message>", NamedTextColor.AQUA);
            Rpg.msg(p, "Party members share kill rewards and quest progress within 48 blocks, and can't hurt each other.", NamedTextColor.GRAY);
          }
        }
      }

      @Override
      public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
          return List.of("invite", "accept", "leave", "kick", "list");
        }
        List<String> names = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
          names.add(p.getName());
        }
        return names;
      }
    };
  }

  BasicCommand chatCommand() {
    return (source, args) -> {
      if (!(source.getSender() instanceof Player p)) {
        return;
      }
      Party party = byMember.get(p.getUniqueId());
      if (party == null) {
        Rpg.msg(p, "You're not in a party.", NamedTextColor.GRAY);
        return;
      }
      tell(party, p.getName() + ": " + String.join(" ", args));
    };
  }
}
