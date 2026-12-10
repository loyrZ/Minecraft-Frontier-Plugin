package dev.bendingbooks;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.registry.Registries;
import me.moros.bending.api.user.User;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;

/**
 * Two pages of binds (all 9 slots each). While holding slot 9, press F (swap hands) or right-click the air
 * to flip pages. Slot 9 is a normal bending slot again.
 */
final class Pages implements Listener {
  private static final int SLOTS = 9;

  private static final class Book {
    int page = 1;
    final String[] other = new String[SLOTS];
  }

  private final BendingBooksPlugin plugin;
  private final File folder;
  private final Map<UUID, Book> books = new HashMap<>();
  private final Map<UUID, Long> lastFlip = new HashMap<>();

  Pages(BendingBooksPlugin plugin) {
    this.plugin = plugin;
    this.folder = new File(plugin.getDataFolder(), "pages");
    folder.mkdirs();
  }

  @EventHandler(priority = EventPriority.LOW)
  public void onSwap(PlayerSwapHandItemsEvent event) {
    Player p = event.getPlayer();
    if (p.getInventory().getHeldItemSlot() != 8) {
      return;
    }
    event.setCancelled(true);
    flip(p);
  }

  @EventHandler(priority = EventPriority.LOW)
  public void onRightClick(PlayerInteractEvent event) {
    if (event.getAction() != Action.RIGHT_CLICK_AIR || event.getHand() != EquipmentSlot.HAND) {
      return;
    }
    Player p = event.getPlayer();
    if (p.getInventory().getHeldItemSlot() == 8) {
      flip(p);
    }
  }

  @EventHandler
  public void onQuit(PlayerQuitEvent event) {
    books.remove(event.getPlayer().getUniqueId());
  }

  private void flip(Player p) {
    long now = System.currentTimeMillis();
    Long last = lastFlip.put(p.getUniqueId(), now);
    if (last != null && now - last < 250) {
      return; // F and right-click can both fire for one press
    }
    User user = BendingBooksPlugin.user(p);
    if (user == null) {
      return;
    }
    Book book = book(p.getUniqueId());
    String[] current = new String[SLOTS];
    for (int i = 0; i < SLOTS; i++) {
      AbilityDescription d = user.boundAbility(i + 1);
      current[i] = d == null ? null : d.key().value();
    }
    for (int i = 0; i < SLOTS; i++) {
      AbilityDescription d = book.other[i] == null ? null : Registries.ABILITIES.fromString(book.other[i]);
      if (d != null && canUse(user, d)) {
        user.bindAbility(i + 1, d);
      } else {
        user.clearSlot(i + 1);
      }
    }
    System.arraycopy(current, 0, book.other, 0, SLOTS);
    book.page = book.page == 1 ? 2 : 1;
    p.sendActionBar(Component.text("Bending page " + book.page + "  (F or right-click on slot 9 to flip)", NamedTextColor.AQUA));
    save(p.getUniqueId(), book);
  }

  private static boolean canUse(User user, AbilityDescription d) {
    for (Element e : d.elements()) {
      if (user.hasElement(e)) {
        return true;
      }
    }
    return false;
  }

  private Book book(UUID uuid) {
    return books.computeIfAbsent(uuid, id -> {
      Book b = new Book();
      File file = new File(folder, id + ".txt");
      // KorraPack 2.0 kept 8-slot pages in the Bending folder; pick those up once.
      File old = new File(plugin.getDataFolder().getParentFile(), "Bending/addons/korrapack-pages/" + id + ".txt");
      File from = file.isFile() ? file : old.isFile() ? old : null;
      if (from != null) {
        try {
          List<String> lines = Files.readAllLines(from.toPath(), StandardCharsets.UTF_8);
          if (!lines.isEmpty()) {
            b.page = Integer.parseInt(lines.get(0).trim());
          }
          for (int i = 0; i < SLOTS && i + 1 < lines.size(); i++) {
            String v = lines.get(i + 1).trim();
            b.other[i] = v.isEmpty() ? null : v;
          }
        } catch (Exception e) {
          plugin.getLogger().warning("Could not read bind pages for " + id + ": " + e);
        }
      }
      return b;
    });
  }

  private void save(UUID uuid, Book b) {
    List<String> lines = new ArrayList<>();
    lines.add(String.valueOf(b.page));
    for (String s : b.other) {
      lines.add(s == null ? "" : s);
    }
    try {
      Files.write(new File(folder, uuid + ".txt").toPath(), lines, StandardCharsets.UTF_8);
    } catch (Exception e) {
      plugin.getLogger().warning("Could not save bind pages for " + uuid + ": " + e);
    }
  }
}
