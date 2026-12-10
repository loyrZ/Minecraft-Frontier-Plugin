package dev.bendingbooks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.user.User;
import net.kyori.adventure.inventory.Book;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;

/**
 * /guide opens a book. Page 1 reads your progress and tells you what to do next.
 * The rest explain each system. /guide &lt;item&gt; says how to get or craft an item.
 */
final class Guide {
  private final Rpg rpg;

  /** item name (lowercase, any words that match) -> how to get it */
  static final Map<String, String> ITEMS = new LinkedHashMap<>();

  static {
    ITEMS.put("spirit forge", "Craft it: top row Crying Obsidian, Spirit Core, Crying Obsidian. Middle: Echo Shard, Anvil, Echo Shard. "
      + "Bottom: Crying Obsidian, empty, Crying Obsidian. Place it anywhere, then right-click it holding a tome or enchanted gear.");
    ITEMS.put("spirit core", "Rare drop: every player near a boss when it dies has a 30% chance. World bosses and the Hollow Sovereign always drop one. "
      + "Dungeon keepers have a small chance.");
    ITEMS.put("spirit shard", "Monsters past 1000 blocks drop them (2%, 4% past 2500). Every dungeon keeper and boss drops a few for each fighter.");
    ITEMS.put("bending tome", "Enchant tomes. Monsters drop them, dungeons and quests give them, Enchanter villagers sell them. "
      + "Drop one onto gear in your inventory or use an anvil. Two of the same enchant and level combine into the next level.");
    ITEMS.put("ability book", "Books teach new bending moves. Chests always have one for you. Monsters sometimes drop them and bosses give everyone one. "
      + "Past the safe zone you find higher tiers: Adept past 300 blocks, Expert past 1000, Master past 2500.");
    ITEMS.put("magic tome", "Teaches a MagicAbilities power (use it holding a blaze rod). From bosses, dungeon keepers, raids, world bosses, "
      + "high-ring quests and Mystic villagers.");
    ITEMS.put("coins", "Monsters drop them, quests and dungeons pay them. Spend at villagers, shrines (fast travel), the Spirit Forge and on bounties.");
    ITEMS.put("water bottle", "Water moves pull from any water within range, no need to look at it. With no water around, a water bottle gets poured instead. Fill glass bottles at any water.");
    ITEMS.put("blaze rod", "Your magic wand. Hold it to use MagicAbilities (bending is off while you hold it). Drops from Ember Wisps and Ember Lords.");
    ITEMS.put("ender pearl", "Every enderman drops exactly one.");
    ITEMS.put("dragon egg", "Kill the dragon, then try to push the egg with a piston... bring friends.");
    ITEMS.put("reckoning", "Kill too many monsters too fast and the dead rise for revenge: as many as you killed, and more each time. "
      + "Only monster types you've killed come back. They never despawn and know where you are. Teleporters blink to you, diggers tunnel, "
      + "jumpers leap, the rest camp outside. Then risen bosses. /reckoning shows how angry they are. Stop killing for a while to calm them.");
    ITEMS.put("haven beacon", "The beacon in the safe zone. While it burns, spawn is protected. Part of every Reckoning attacks it. "
      + "If it falls: PvP, monsters and digging in spawn until 20 Spirit Shards relight it (right-click it, everyone can chip in).");
    ITEMS.put("spirit ward", "Craft: Spirit Shard on top, ward block in the middle, its ingredient left, right and below. "
      + "Frost Ward = Blue Ice + Snowballs (slows). Flame Ward = Magma Block + Blaze Powder (burns). Gale Ward = Chiseled Quartz + Feathers (throws back). "
      + "7 block radius, monsters only, 8 per player.");
    ITEMS.put("right click", "Every bending move has a second mode: empty hand, right-click a block or a mob. "
      + "Blasts charge (next hit +75%), shields burst outward, movement moves dash, grabs pull (or grapple you to the block), "
      + "healers heal who you click, earth raises a pillar or opens a pit, ice freezes water. Costs stamina like the move; movement moves use their cooldown. "
      + "Air Blast, Air Burst, Tornado, Earth Armor, Earth Line, Earth Shot, Heat Control, Bloodbending and Healing Waters keep Bending's own right-click mode switch.");
    ITEMS.put("titles", "Earned by playing (zones, bosses, Reckonings, bounties, mastery). /titles to pick the one shown before your name.");
    ITEMS.put("death", "You keep most of your items: a random 20% of your stacks drop. Outside the safe zone you also lose 10% of your coins.");
    ITEMS.put("shrine", "Stone platforms with a lodestone, about one every 480 blocks. Right-click the lodestone to unlock fast travel.");
  }

  Guide(Rpg rpg) {
    this.rpg = rpg;
  }

  BasicCommand command() {
    return new BasicCommand() {
      @Override
      public void execute(CommandSourceStack source, String[] args) {
        if (!(source.getSender() instanceof Player p)) {
          return;
        }
        if (args.length > 0) {
          item(p, String.join(" ", args).toLowerCase(Locale.ROOT));
          return;
        }
        p.openBook(book(p));
      }

      @Override
      public java.util.Collection<String> suggest(CommandSourceStack source, String[] args) {
        List<String> out = new ArrayList<>();
        for (String k : ITEMS.keySet()) {
          out.add(k.replace(' ', '-'));
        }
        return out;
      }
    };
  }

  private void item(Player p, String query) {
    String q = query.replace('-', ' ').replace('_', ' ').trim();
    for (Map.Entry<String, String> e : ITEMS.entrySet()) {
      if (e.getKey().contains(q) || q.contains(e.getKey())) {
        p.sendMessage(Component.text(cap(e.getKey()) + ": ", NamedTextColor.GOLD).append(Component.text(e.getValue(), NamedTextColor.YELLOW)));
        return;
      }
    }
    p.sendMessage(Component.text("No guide entry for '" + query + "'. Try: " + String.join(", ", ITEMS.keySet()), NamedTextColor.GRAY));
  }

  private static String cap(String s) {
    return Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  // ======================================================================= the book

  /** A book page holds about 200 characters; longer sections continue on the next page. */
  private static final int BUDGET = 190;

  private static List<Component> pages(String title, List<String> lines, String bullet) {
    List<Component> out = new ArrayList<>();
    Component c = Component.text(title + "\n\n", NamedTextColor.DARK_PURPLE);
    int used = title.length() + 4;
    for (String l : lines) {
      String text = bullet + l + "\n\n";
      if (used + text.length() > BUDGET && used > title.length() + 4) {
        out.add(c);
        c = Component.text(title + " (cont.)\n\n", NamedTextColor.DARK_PURPLE);
        used = title.length() + 12;
      }
      c = c.append(Component.text(text, NamedTextColor.BLACK));
      used += text.length();
    }
    out.add(c);
    return out;
  }

  private static List<Component> page(String title, String... lines) {
    return pages(title, List.of(lines), "");
  }

  private Book book(Player p) {
    List<Component> pages = new ArrayList<>();
    pages.addAll(nextSteps(p));
    pages.addAll(page("Zones", "The safe zone (-300 to 300 around 0,0): no PvP, and monsters there die in one hit while the Haven Beacon burns. Novice books.",
      "Past it: Outskirts, then the Wilds (1000+), then the Deadlands (2500+). Harder monsters, better loot, PvP on."));
    pages.addAll(page("Bending", "Stamina: moves cost it, holding a move drains it. Movement moves use a 5s cooldown instead.",
      "Element level 1-10 grows by bending monsters. Higher = more damage, range and speed.",
      "F on slot 9 flips to your 2nd hotbar page."));
    pages.addAll(page("Second modes", "Empty hand, right-click a block or mob: your move's second mode.",
      "Blasts charge up, shields burst, movement dashes, grabs pull, healers heal, earth raises or sinks, ice freezes.",
      "Doors and chests still open normally. /guide right click"));
    pages.addAll(page("Water sources", "Water moves don't need you to look at water: any water within the move's range flows to you.",
      "No water around? A water bottle gets poured instead. The hover (double jump, hold) costs stamina."));
    pages.addAll(page("Element weather", "Fire: strong at noon, weak in rain.", "Water: strong at night, strongest on full moons.",
      "Earth: strong underground.", "Air: strong high up (Y 120+).", "Sozin's Comet: Saturdays 8-10pm PT, fire x3."));
    pages.addAll(page("Books & tomes", "Ability books teach moves (/guide ability book).",
      "Enchant tomes power up gear (/guide bending tome).", "Spirit Forge rerolls or empowers enchants (/guide spirit forge)."));
    pages.addAll(page("Villagers", "Quest Givers: daily quests, turn in gather quests there.", "Enchanters: tomes for coins.",
      "Mystics: Magic Tomes. Further out = better stock, higher prices."));
    pages.addAll(page("Dungeons & bosses", "Walk into a temple, mineshaft, monument, fortress... and its keeper wakes up. Keepers hit too hard to solo.",
      "Bosses need 2+ players, heal when left alone and copy your healing. Keep the pressure on."));
    pages.addAll(page("Skeleton bolts", "Skeletons fire slow bolts.", "Fire burns them, earth and water block them, air sends them back."));
    pages.addAll(page("PvP & bounties", "PvP is on outside the safe zone. Party members can't hurt each other.",
      "/bounty place <player> <coins> puts a price on someone. Whoever kills them outside the safe zone collects it.",
      "Nobody can see how many coins you have."));
    pages.addAll(page("The Reckoning", "Every kill angers the dead. Kill too many too fast and they rise for revenge.",
      "As many as you killed come back, and more every time. Only monsters you've killed rise.",
      "They never despawn. Diggers tunnel, teleporters blink, jumpers leap, the rest camp you. Obsidian stops diggers.",
      "Then their bosses. Die 3 times and they claim you. /reckoning"));
    pages.addAll(page("Haven Beacon", "The beacon in the safe zone keeps spawn safe. Part of every Reckoning attacks it.",
      "If it falls: PvP, monsters and digging in spawn. 20 Spirit Shards relight it.",
      "Spirit Wards (Frost, Flame, Gale) help hold a base: /guide spirit ward"));
    pages.addAll(page("Death", "You keep most of your stuff: a random 20% of your item stacks drop where you die.",
      "Outside the safe zone you also lose 10% of your coins."));
    pages.addAll(page("Events", "Spirit Night: full moons, spirits everywhere, 1.5x coins.", "Fire Nation raids hit a gate of the safe zone.",
      "World bosses are announced 10 minutes ahead.", "The End holds a secret after the dragon falls."));
    pages.addAll(page("Commands", "/guide  /guide <item>", "/coins  /pay", "/adventure", "/party  /p", "/quests", "/bounty", "/reckoning  /titles"));
    return Book.book(Component.text("Frontier Guide"), Component.text("The Frontier"), pages);
  }

  /** The "what now" pages: built from the player's real progress. */
  private List<Component> nextSteps(Player p) {
    List<String> todo = new ArrayList<>();
    User user = BendingBooksPlugin.user(p);
    Element element = user == null ? null : BendingBooksPlugin.elementOf(user);
    Rpg.Profile pr = rpg.profile(p.getUniqueId());
    int ring = rpg.frontier.ring(p.getLocation());
    int adv = Rpg.advLevel(pr.advXp);
    BendingBooksPlugin plugin = rpg.plugin;
    if (element == null) {
      todo.add("Choose your element. Ask an admin or use the bending menu.");
    } else {
      int mastery = plugin.level(p.getUniqueId(), element);
      int elementLevel = Frontier.level(p.getUniqueId(), element);
      if (mastery <= 1) {
        todo.add("Open chests inside the safe zone: each one has an ability book for you.");
      } else if (mastery == 2) {
        todo.add("Head past 300 blocks: Adept books are out there.");
      } else if (mastery == 3) {
        todo.add("Push past 1000 blocks for Expert books. Bring a squad.");
      } else {
        todo.add("Master books wait past 2500 blocks and on bosses.");
      }
      if (elementLevel < 3) {
        todo.add("Bend at monsters to raise your " + BendingBooksPlugin.elementName(element) + " level (now " + elementLevel + "/10).");
      }
      if (element == Element.WATER && !p.getInventory().contains(org.bukkit.Material.POTION)) {
        todo.add("Carry water bottles: you can bend from them anywhere.");
      }
    }
    if (adv < 5) {
      todo.add("Adventurer level " + adv + "/30: kill monsters past the safe zone for more hearts.");
    }
    if (pr.shrines.isEmpty()) {
      todo.add("Find a shrine (stone platform with a lodestone) to unlock fast travel.");
    }
    if (pr.quests.isEmpty()) {
      todo.add("Talk to a Quest Giver villager (yellow name) for daily quests.");
    }
    if (rpg.enchants.summary(p.getUniqueId()).equals("none")) {
      todo.add(pr.coins >= 100 ? "You can afford a bending tome: visit an Enchanter villager." : "Get your first bending tome from monsters, quests or dungeons.");
    }
    if (Items.count(p, Items.CORE) > 0) {
      todo.add("You have a Spirit Core: craft a Spirit Forge (/guide spirit forge).");
    } else if (Items.count(p, Items.SHARD) > 0) {
      todo.add("Spirit Shards power the Spirit Forge. A boss can drop the Spirit Core to craft one.");
    }
    if (!rpg.parties.inParty(p)) {
      todo.add("Bosses need 2+ players: /party invite <friend>.");
    }
    if (ring == 0 && adv >= 5) {
      todo.add("You're ready for the wilds. Look for temples and mineshafts: they're dungeons now.");
    }
    if (pr.grudge >= 75) {
      todo.add("The dead are restless (/reckoning). A Reckoning is close: build defenses, place Spirit Wards, call your party.");
    }
    if (SafeBeacon.down()) {
      todo.add("The Haven Beacon is dark! Bring Spirit Shards to it and right-click to relight it.");
    } else if (Items.count(p, Items.SHARD) >= 1 && pr.stat("reckonings") == 0 && adv >= 8) {
      todo.add("Spirit Shards also craft Spirit Wards for your base (/guide spirit ward).");
    }
    if (pr.titlesSeen.size() > 0 && pr.title == null) {
      todo.add("You've earned a title. /titles to wear it.");
    }
    if (rpg.events.spiritNight()) {
      todo.add("It's Spirit Night: coins are worth 1.5x tonight.");
    }
    String weather = Weather.describe(p, element);
    if (!weather.isEmpty()) {
      todo.add("Right now: " + weather);
    }
    return pages("What to do next", todo, "\u2022 ");
  }
}
