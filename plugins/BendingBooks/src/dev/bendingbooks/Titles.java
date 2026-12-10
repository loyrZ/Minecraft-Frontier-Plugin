package dev.bendingbooks;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiPredicate;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import me.moros.bending.api.ability.element.Element;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;

/** 1.5.0 Titles: earned by playing, shown before your name in chat. /titles to pick one. */
final class Titles implements Listener {
  record Def(String id, String name, String how, BiPredicate<Player, Rpg.Profile> earned) {
  }

  final Rpg rpg;
  final List<Def> defs = new ArrayList<>();
  private int ticks;

  Titles(Rpg rpg) {
    this.rpg = rpg;
    add("wanderer", "Wanderer", "Leave the safe zone", (p, pr) -> pr.stat("max_ring") >= 1);
    add("pathfinder", "Pathfinder", "Unlock 5 shrines", (p, pr) -> pr.shrines.size() >= 5);
    add("wildborn", "Wildborn", "Reach the Wilds (1000+ blocks out)", (p, pr) -> pr.stat("max_ring") >= 2);
    add("deadlands", "Deadlands Walker", "Reach the Deadlands (2500+ blocks out)", (p, pr) -> pr.stat("max_ring") >= 3);
    add("hunter", "Monster Hunter", "Kill 500 monsters", (p, pr) -> pr.stat("kills") >= 500);
    add("lorekeeper", "Lorekeeper", "Defeat 20 different kinds of monster", (p, pr) -> pr.bestiary.size() >= 20);
    add("delver", "Dungeon Delver", "Help defeat 5 dungeon keepers", (p, pr) -> pr.stat("keepers") >= 5);
    add("slayer", "Boss Slayer", "Help kill a boss", (p, pr) -> pr.stat("bosses") >= 1);
    add("titanbreaker", "Titan Breaker", "Help kill 10 bosses", (p, pr) -> pr.stat("bosses") >= 10);
    add("revenant", "Revenant Slayer", "Survive a Reckoning", (p, pr) -> pr.stat("reckonings") >= 1);
    add("unbroken", "Unbroken", "Survive a Reckoning without its target dying", (p, pr) -> pr.stat("unbroken") >= 1);
    add("gravebane", "Gravebane", "Survive a Reckoning of 250+", (p, pr) -> pr.stat("max_reckoning") >= 250);
    add("keeper", "Beacon Keeper", "Kill 25 breachers, or help relight the Haven Beacon",
      (p, pr) -> pr.stat("breachers") >= 25 || pr.stat("relit") >= 1);
    add("bountyhunter", "Bounty Hunter", "Collect a bounty", (p, pr) -> pr.stat("bounties") >= 1);
    for (Element e : new Element[]{Element.AIR, Element.WATER, Element.EARTH, Element.FIRE}) {
      String n = switch (e) {
        case AIR -> "Air";
        case WATER -> "Water";
        case EARTH -> "Earth";
        case FIRE -> "Fire";
      };
      add("master_" + n.toLowerCase(), "Master " + n + "bender", "Reach " + n + " level 10",
        (p, pr) -> Frontier.level(p.getUniqueId(), e) >= Frontier.MAX_LEVEL);
    }
    add("bane", "Sovereign's Bane", "Help kill the Hollow Sovereign", (p, pr) -> pr.stat("sovereign") >= 1);
    add("legend", "Legend", "Reach adventurer level " + Rpg.ADV_MAX, (p, pr) -> Rpg.advLevel(pr.advXp) >= Rpg.ADV_MAX);
    Bukkit.getScheduler().runTaskTimer(rpg.plugin, this::tick, 100L, 100L);
  }

  private void add(String id, String name, String how, BiPredicate<Player, Rpg.Profile> earned) {
    defs.add(new Def(id, name, how, earned));
  }

  Def def(String id) {
    for (Def d : defs) {
      if (d.id().equalsIgnoreCase(id)) {
        return d;
      }
    }
    return null;
  }

  private boolean has(Player p, Rpg.Profile pr, Def d) {
    try {
      return d.earned().test(p, pr);
    } catch (Throwable t) {
      return false;
    }
  }

  /** Every 5 seconds: zones reached, and popups for newly earned titles. */
  private void tick() {
    ticks++;
    for (Player p : Bukkit.getOnlinePlayers()) {
      Rpg.Profile pr = rpg.profile(p.getUniqueId());
      if (p.getWorld().getEnvironment() == org.bukkit.World.Environment.NORMAL) {
        boolean home = rpg.frontier.distance(p.getLocation()) <= rpg.frontier.safeRadius();
        pr.maxStat("max_ring", home ? 0 : rpg.frontier.ring(p.getLocation())); // a dark beacon doesn't make spawn the wilds
      }
      for (Def d : defs) {
        if (!pr.titlesSeen.contains(d.id()) && has(p, pr, d)) {
          pr.titlesSeen.add(d.id());
          pr.dirty = true;
          p.showTitle(Title.title(Component.text(d.name(), NamedTextColor.GOLD), Component.text("Title earned. /titles to wear it.", NamedTextColor.GRAY)));
          Sfx.play(p, "ui.title", org.bukkit.SoundCategory.PLAYERS, 0.7f, 1f);
          p.sendMessage(Component.text("New title: " + d.name() + " (" + d.how() + "). ", NamedTextColor.GOLD)
            .append(Component.text("[Wear it]", NamedTextColor.YELLOW).clickEvent(ClickEvent.runCommand("/titles set " + d.id()))));
        }
      }
    }
  }

  /** Puts the chosen title in front of the player's name. */
  void apply(Player p) {
    Rpg.Profile pr = rpg.profile(p.getUniqueId());
    Def d = pr.title == null ? null : def(pr.title);
    if (d == null || !has(p, pr, d)) {
      p.setDisplayName(p.getName());
      return;
    }
    p.setDisplayName("§8[§6" + d.name() + "§8] §r" + p.getName());
  }

  @EventHandler
  public void onJoin(PlayerJoinEvent event) {
    Player p = event.getPlayer();
    Bukkit.getScheduler().runTaskLater(rpg.plugin, () -> {
      if (p.isOnline()) {
        apply(p);
      }
    }, 15L);
  }

  BasicCommand command() {
    return new BasicCommand() {
      @Override
      public void execute(CommandSourceStack source, String[] args) {
        if (!(source.getSender() instanceof Player p)) {
          return;
        }
        Rpg.Profile pr = rpg.profile(p.getUniqueId());
        if (args.length >= 1 && args[0].equalsIgnoreCase("off")) {
          pr.title = null;
          pr.dirty = true;
          apply(p);
          Rpg.msg(p, "Title hidden.", NamedTextColor.GRAY);
          return;
        }
        if (args.length >= 2 && args[0].equalsIgnoreCase("set")) {
          Def d = def(args[1]);
          if (d == null || !has(p, pr, d)) {
            Rpg.msg(p, "You haven't earned that title yet.", NamedTextColor.RED);
            return;
          }
          pr.title = d.id();
          pr.dirty = true;
          apply(p);
          Rpg.msg(p, "You are now known as " + d.name() + ".", NamedTextColor.GOLD);
          return;
        }
        int earned = 0;
        p.sendMessage(Component.text("Titles (click one to wear it):", NamedTextColor.GOLD));
        for (Def d : defs) {
          boolean got = has(p, pr, d);
          if (got) {
            earned++;
            boolean wearing = d.id().equals(pr.title);
            p.sendMessage(Component.text((wearing ? " ▶ " : " • ") + d.name(), wearing ? NamedTextColor.YELLOW : NamedTextColor.GREEN)
              .clickEvent(ClickEvent.runCommand("/titles set " + d.id()))
              .hoverEvent(HoverEvent.showText(Component.text(d.how(), NamedTextColor.GRAY))));
          } else {
            p.sendMessage(Component.text(" • ??? ", NamedTextColor.DARK_GRAY)
              .append(Component.text("(" + d.how() + ")", NamedTextColor.GRAY)));
          }
        }
        p.sendMessage(Component.text(earned + "/" + defs.size() + " earned. /titles off hides yours.", NamedTextColor.GRAY));
      }

      @Override
      public java.util.Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (args.length <= 1) {
          return List.of("set", "off");
        }
        List<String> out = new ArrayList<>();
        if (args[0].equalsIgnoreCase("set") && source.getSender() instanceof Player p) {
          Rpg.Profile pr = rpg.profile(p.getUniqueId());
          for (Def d : defs) {
            if (has(p, pr, d)) {
              out.add(d.id());
            }
          }
        }
        return out;
      }
    };
  }
}
