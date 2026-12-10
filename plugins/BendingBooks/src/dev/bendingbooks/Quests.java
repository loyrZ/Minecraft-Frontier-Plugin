package dev.bendingbooks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import io.papermc.paper.command.brigadier.BasicCommand;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.Listener;
import org.bukkit.inventory.ItemStack;

/**
 * Villager quests. Quest givers offer 3 quests a day, scaled to how far out their village is.
 * Hunts, bosses, dungeons and shrines complete on their own; gather quests are turned in at any quest giver.
 */
final class Quests implements Listener {
  static final int MAX_ACTIVE = 3;

  enum Type { HUNT, GATHER, DUNGEON, BOSS, SHRINE }

  static final String[][] MOBS = {
    {"Lost Wanderer", "Pebble Slinger", "Thicket Spider", "Ember Imp", "Gust Urchin"},
    {"Road Bandit", "Rogue Firebender", "Tide Scout", "Mud Crawler", "Gust Sprite", "Frost Wraith"},
    {"Fire Nation Soldier", "Earthshaker", "Tide Witch", "Windcaller", "Spirit Wolf"},
    {"Combustion Assassin", "Ash Brute", "Lightning Sage", "Dark Spirit", "Ice Titan"}
  };
  private static final Object[][][] GATHER = {
    {{Material.LEATHER, 8}, {Material.STRING, 12}, {Material.COAL, 16}, {Material.WHEAT, 32}, {Material.BREAD, 12}},
    {{Material.IRON_INGOT, 12}, {Material.CLAY_BALL, 16}, {Material.EMERALD, 4}, {Material.FEATHER, 16}, {Material.COPPER_INGOT, 24}},
    {{Material.GOLD_INGOT, 10}, {Material.BLAZE_ROD, 4}, {Material.ENDER_PEARL, 4}, {Material.DIAMOND, 2}, {Material.SLIME_BALL, 8}},
    {{Material.DIAMOND, 5}, {Material.NETHERITE_SCRAP, 1}, {Material.GHAST_TEAR, 4}, {Material.ECHO_SHARD, 2}, {Material.BLUE_ICE, 16}}
  };
  private static final int[] COINS = {25, 60, 150, 350};
  private static final int[] ADV_XP = {60, 150, 350, 700};
  private static final int[] BEND_XP = {40, 100, 220, 450};
  private static final double[] BOOK_CHANCE = {0.35, 0.5, 0.75, 1.0};

  /** type|target|need|have|ring */
  static final class Quest {
    Type type;
    String target;
    int need;
    int have;
    int ring;

    static Quest parse(String s) {
      String[] p = s.split("\\|");
      Quest q = new Quest();
      q.type = Type.valueOf(p[0]);
      q.target = p[1];
      q.need = Integer.parseInt(p[2]);
      q.have = Integer.parseInt(p[3]);
      q.ring = Integer.parseInt(p[4]);
      return q;
    }

    String save() {
      return type + "|" + target + "|" + need + "|" + have + "|" + ring;
    }

    String id() {
      return type + "|" + target + "|" + need + "|" + ring;
    }

    String title() {
      return switch (type) {
        case HUNT -> "Hunt " + need + " " + target;
        case GATHER -> "Bring " + need + " " + pretty(target);
        case DUNGEON -> "Clear " + (need == 1 ? "a dungeon" : need + " dungeons");
        case BOSS -> "Slay a boss";
        case SHRINE -> "Discover " + (need == 1 ? "a new shrine" : need + " new shrines");
      };
    }

    double weight() {
      return switch (type) {
        case HUNT, GATHER -> 1;
        case SHRINE -> 0.8;
        case DUNGEON -> 1.6;
        case BOSS -> 2.5;
      };
    }

    String rewardText() {
      return (int) (COINS[ring] * weight()) + " coins, " + (int) (ADV_XP[ring] * weight()) + " adventure XP, "
        + (int) (BEND_XP[ring] * weight()) + " bending XP"
        + (type == Type.DUNGEON || type == Type.BOSS ? ", a bending tome" : ", " + (int) (BOOK_CHANCE[ring] * 100) + "% tome chance");
    }
  }

  static String pretty(String material) {
    String s = material.toLowerCase(java.util.Locale.ROOT).replace('_', ' ');
    return s;
  }

  private final Rpg rpg;
  private final Map<UUID, BossBar> bars = new HashMap<>();

  Quests(Rpg rpg) {
    this.rpg = rpg;
  }

  /** The 3 quests a giver offers today. Same villager + same day = same offers. */
  static List<Quest> offers(UUID giver, int ring, long day) {
    Random rnd = new Random(giver.getMostSignificantBits() ^ giver.getLeastSignificantBits() ^ (day * 31L));
    List<Quest> out = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      Quest q = new Quest();
      q.ring = ring;
      int roll = rnd.nextInt(100);
      if (roll < 45) {
        q.type = Type.HUNT;
        String[] pool = MOBS[ring];
        q.target = pool[rnd.nextInt(pool.length)];
        q.need = 6 + 3 * ring + rnd.nextInt(5 + ring * 2);
      } else if (roll < 70) {
        q.type = Type.GATHER;
        Object[] g = GATHER[ring][rnd.nextInt(GATHER[ring].length)];
        q.target = ((Material) g[0]).name();
        q.need = (int) g[1];
      } else if (roll < 82) {
        q.type = Type.SHRINE;
        q.target = "shrine";
        q.need = 1;
      } else if (roll < 94 || ring < 2) {
        q.type = ring == 0 ? Type.SHRINE : Type.DUNGEON;
        q.target = q.type == Type.SHRINE ? "shrine" : "dungeon";
        q.need = 1;
      } else {
        q.type = Type.BOSS;
        q.target = "boss";
        q.need = 1;
      }
      boolean dupe = false;
      for (Quest o : out) {
        dupe |= o.id().equals(q.id());
      }
      if (!dupe) {
        out.add(q);
      }
    }
    return out;
  }

  List<Quest> active(Player p) {
    List<Quest> out = new ArrayList<>();
    for (String s : rpg.profile(p.getUniqueId()).quests) {
      try {
        out.add(Quest.parse(s));
      } catch (Exception ignored) {
      }
    }
    return out;
  }

  private void store(Player p, List<Quest> list) {
    Rpg.Profile pr = rpg.profile(p.getUniqueId());
    pr.quests.clear();
    for (Quest q : list) {
      pr.quests.add(q.save());
    }
    pr.dirty = true;
    refreshBar(p);
  }

  /** Returns a message for the player. */
  String accept(Player p, Quest q) {
    List<Quest> list = active(p);
    for (Quest a : list) {
      if (a.id().equals(q.id())) {
        return "You already have that quest.";
      }
    }
    if (list.size() >= MAX_ACTIVE) {
      return "You can only have " + MAX_ACTIVE + " quests at a time. /quests abandon <number> to drop one.";
    }
    Quest copy = Quest.parse(q.save());
    copy.have = 0;
    list.add(copy);
    store(p, list);
    return "Quest accepted: " + copy.title();
  }

  // ======================================================================= progress

  void onKill(Player p, String mobName, boolean boss) {
    progress(p, q -> (q.type == Type.HUNT && q.target.equalsIgnoreCase(mobName)) || (boss && q.type == Type.BOSS));
  }

  void onDungeonCleared(Player p) {
    progress(p, q -> q.type == Type.DUNGEON);
  }

  void onShrine(Player p) {
    progress(p, q -> q.type == Type.SHRINE);
  }

  private void progress(Player p, java.util.function.Predicate<Quest> match) {
    List<Quest> list = active(p);
    boolean changed = false;
    List<Quest> done = new ArrayList<>();
    for (Quest q : list) {
      if (match.test(q) && q.have < q.need) {
        q.have++;
        changed = true;
        if (q.have >= q.need) {
          done.add(q);
        }
      }
    }
    if (!changed) {
      return;
    }
    list.removeAll(done);
    store(p, list);
    for (Quest q : done) {
      reward(p, q);
    }
  }

  /** Gather quests: hands in items at a quest giver. Returns how many quests were completed. */
  int turnIn(Player p) {
    List<Quest> list = active(p);
    List<Quest> done = new ArrayList<>();
    for (Quest q : list) {
      if (q.type != Type.GATHER) {
        continue;
      }
      ItemStack want = new ItemStack(Material.valueOf(q.target));
      if (p.getInventory().containsAtLeast(want, q.need)) {
        ItemStack take = want.clone();
        take.setAmount(q.need);
        p.getInventory().removeItem(take);
        done.add(q);
      }
    }
    if (!done.isEmpty()) {
      list.removeAll(done);
      store(p, list);
      for (Quest q : done) {
        reward(p, q);
      }
    }
    return done.size();
  }

  private void reward(Player p, Quest q) {
    double w = q.weight();
    rpg.addCoins(p, Math.round(COINS[q.ring] * w));
    rpg.addAdvXp(p, (int) (ADV_XP[q.ring] * w));
    rpg.frontier.grantBendingXp(p, (int) (BEND_XP[q.ring] * w));
    p.showTitle(net.kyori.adventure.title.Title.title(Component.text("Quest complete!", NamedTextColor.GOLD),
      Component.text(q.title(), NamedTextColor.YELLOW),
      net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(200), java.time.Duration.ofSeconds(2), java.time.Duration.ofMillis(500))));
    Sfx.play(p, "ui.title", org.bukkit.SoundCategory.PLAYERS, 0.6f, 1.1f);
    boolean big = q.type == Type.DUNGEON || q.type == Type.BOSS;
    if (big || java.util.concurrent.ThreadLocalRandom.current().nextDouble() < BOOK_CHANCE[q.ring]) {
      give(p, rpg.enchants.book(q.ring, big ? 1 : 0));
      Rpg.msg(p, "You received a bending tome!", NamedTextColor.LIGHT_PURPLE);
    }
    double tome = q.type == Type.BOSS && q.ring >= 3 ? 0.10 : q.type == Type.DUNGEON && q.ring >= 2 ? 0.04 : 0;
    if (java.util.concurrent.ThreadLocalRandom.current().nextDouble() < tome) {
      give(p, Npcs.tome(Npcs.rollTomeRarity(q.ring)));
      Rpg.msg(p, "You received a Magic Tome!", NamedTextColor.DARK_PURPLE);
    }
  }

  static void give(Player p, ItemStack item) {
    for (ItemStack left : p.getInventory().addItem(item).values()) {
      p.getWorld().dropItemNaturally(p.getLocation(), left);
    }
  }

  // ======================================================================= display

  void refreshBar(Player p) {
    List<Quest> list = active(p);
    BossBar bar = bars.get(p.getUniqueId());
    if (list.isEmpty()) {
      if (bar != null) {
        p.hideBossBar(bar);
      }
      return;
    }
    Quest q = list.get(0);
    String text = "Quest: " + q.title() + "  " + (q.type == Type.GATHER ? "(turn in at a quest giver)" : q.have + "/" + q.need)
      + (list.size() > 1 ? "   +" + (list.size() - 1) + " more (/quests)" : "");
    float progress = q.type == Type.GATHER ? 0f : Math.min(1f, q.have / (float) q.need);
    if (bar == null) {
      bar = BossBar.bossBar(Component.text(text, NamedTextColor.YELLOW), progress, BossBar.Color.YELLOW, BossBar.Overlay.NOTCHED_10);
      bars.put(p.getUniqueId(), bar);
    } else {
      bar.name(Component.text(text, NamedTextColor.YELLOW));
      bar.progress(progress);
    }
    p.showBossBar(bar);
  }

  BasicCommand command() {
    return (source, args) -> {
      if (!(source.getSender() instanceof Player p)) {
        return;
      }
      List<Quest> list = active(p);
      if (args.length >= 2 && args[0].equalsIgnoreCase("abandon")) {
        try {
          int i = Integer.parseInt(args[1]) - 1;
          Quest q = list.remove(i);
          store(p, list);
          Rpg.msg(p, "Abandoned: " + q.title(), NamedTextColor.GRAY);
        } catch (Exception e) {
          Rpg.msg(p, "Usage: /quests abandon <number>", NamedTextColor.GRAY);
        }
        return;
      }
      if (list.isEmpty()) {
        Rpg.msg(p, "No active quests. Look for villagers named Quest Giver.", NamedTextColor.GRAY);
        return;
      }
      for (int i = 0; i < list.size(); i++) {
        Quest q = list.get(i);
        Rpg.msg(p, (i + 1) + ". " + q.title() + (q.type == Type.GATHER ? "" : "  " + q.have + "/" + q.need), NamedTextColor.YELLOW);
        Rpg.msg(p, "   Reward: " + q.rewardText(), NamedTextColor.GRAY);
      }
      Rpg.msg(p, "/quests abandon <number> to drop one.", NamedTextColor.DARK_GRAY);
    };
  }
}
