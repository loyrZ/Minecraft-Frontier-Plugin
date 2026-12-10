// Recovered from the compiled BendingBooks 1.0.2 core (the original source file was lost).
// It rebuilds to the same classes and methods. Cleanups welcome.
package dev.bendingbooks;

import io.papermc.paper.command.brigadier.BasicCommand;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.registry.Registries;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;

final class BooksCommand implements BasicCommand {
    private static final String ADMIN = "bendingbooks.admin";
    private final BendingBooksPlugin plugin;

    BooksCommand(BendingBooksPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void execute(CommandSourceStack source, String[] args) {
        CommandSender sender = source.getSender();
        if (this.plugin.pool() == null) {
            sender.sendMessage(Component.text("BendingBooks is still starting up.", NamedTextColor.RED));
        } else {
            String sub = args.length == 0 ? "info" : args[0].toLowerCase(Locale.ROOT);
            switch (sub) {
                case "give":
                    this.give(sender, args);
                    break;
                case "reset":
                    this.reset(sender, args);
                    break;
                case "reload":
                    if (requireAdmin(sender)) {
                        this.plugin.reloadSettings();
                        sender.sendMessage(Component.text("BendingBooks config reloaded.", NamedTextColor.GREEN));
                    }
                    break;
                default:
                    this.info(sender);
            }
        }
    }

    private void info(CommandSender sender) {
        if (!(sender instanceof Player player)) {
            sender.sendMessage(Component.text("Usage: /bendingbooks give|reset|reload", NamedTextColor.GRAY));
        } else {
            Element element = BendingBooksPlugin.elementOf(BendingBooksPlugin.user(player));
            if (element == null) {
                player.sendMessage(Component.text("You haven't chosen an element. Use /bending choose <element>.", NamedTextColor.YELLOW));
            } else {
                Progression progression = this.plugin.progression();
                List<AbilityDescription> known = this.plugin.knownForLevel(player.getUniqueId(), element);
                int level = progression.levelFor(known.size());
                int total = this.plugin.pool().learnable(element).size() + (this.plugin.pool().starter(element) == null ? 0 : 1);
                String name = BendingBooksPlugin.elementName(element);
                player.sendMessage(Component.text("— " + name + "bending —", element.color()));
                player.sendMessage(
                    Component.text("Level: " + progression.levelName(level) + " (" + level + "/" + progression.maxLevel() + ")", NamedTextColor.WHITE)
                );
                player.sendMessage(Component.text("Abilities known: " + known.size() + "/" + total, NamedTextColor.WHITE));
                if (level < progression.maxLevel()) {
                    int more = progression.abilitiesNeeded(level + 1) - known.size();
                    player.sendMessage(Component.text("Learn " + more + " more to become " + progression.levelName(level + 1) + ".", NamedTextColor.GRAY));
                }

                List<String> names = new ArrayList();

                for (AbilityDescription desc : known) {
                    names.add(BendingBooksPlugin.plainName(desc));
                }

                player.sendMessage(Component.text("Known: " + String.join(", ", names), NamedTextColor.GRAY));
            }
        }
    }

    private void give(CommandSender sender, String[] args) {
        if (requireAdmin(sender)) {
            if (args.length < 3) {
                sender.sendMessage(Component.text("Usage: /bendingbooks give <player> <ability>", NamedTextColor.RED));
            } else {
                Player target = Bukkit.getPlayerExact(args[1]);
                AbilityDescription desc = Registries.ABILITIES.fromString(args[2]);
                if (target == null) {
                    sender.sendMessage(Component.text("That player isn't online.", NamedTextColor.RED));
                } else if (desc != null && this.plugin.pool().isManaged(desc)) {
                    target.getInventory()
                        .addItem(this.plugin.createBook(desc))
                        .values()
                        .forEach(left -> target.getWorld().dropItemNaturally(target.getLocation(), left));
                    sender.sendMessage(Component.text("Gave " + target.getName() + " a " + BendingBooksPlugin.plainName(desc) + " book.", NamedTextColor.GREEN));
                } else {
                    sender.sendMessage(Component.text("No learnable ability called '" + args[2] + "'.", NamedTextColor.RED));
                }
            }
        }
    }

    private void reset(CommandSender sender, String[] args) {
        if (requireAdmin(sender)) {
            if (args.length < 2) {
                sender.sendMessage(Component.text("Usage: /bendingbooks reset <player>", NamedTextColor.RED));
            } else {
                Player target = Bukkit.getPlayerExact(args[1]);
                if (target == null) {
                    sender.sendMessage(Component.text("That player isn't online.", NamedTextColor.RED));
                } else {
                    this.plugin.forgetAll(target);
                    sender.sendMessage(Component.text(target.getName() + " forgot every learned ability.", NamedTextColor.GREEN));
                }
            }
        }
    }

    private static boolean requireAdmin(CommandSender sender) {
        if (sender.hasPermission("bendingbooks.admin")) {
            return true;
        }

        sender.sendMessage(Component.text("You don't have permission to do that.", NamedTextColor.RED));
        return false;
    }

    @Override
    public Collection<String> suggest(CommandSourceStack source, String[] args) {
        if (!source.getSender().hasPermission("bendingbooks.admin")) {
            return List.of();
        }

        if (args.length <= 1) {
            return filter(List.of("give", "reset", "reload"), args.length == 0 ? "" : args[0]);
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        if (args.length != 2 || !sub.equals("give") && !sub.equals("reset")) {
            if (args.length == 3 && sub.equals("give") && this.plugin.pool() != null) {
                List<String> names = new ArrayList();
                this.plugin.pool().managed().forEach(desc -> names.add(desc.key().value()));
                return filter(names, args[2]);
            } else {
                return List.of();
            }
        } else {
            List<String> players = new ArrayList();
            Bukkit.getOnlinePlayers().forEach(p -> players.add(p.getName()));
            return filter(players, args[1]);
        }
    }

    private static List<String> filter(List<String> options, String typed) {
        String lower = typed.toLowerCase(Locale.ROOT);
        return options.stream().filter(o -> o.toLowerCase(Locale.ROOT).startsWith(lower)).toList();
    }
}
