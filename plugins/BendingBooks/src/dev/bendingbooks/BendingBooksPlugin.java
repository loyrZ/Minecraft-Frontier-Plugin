// Recovered from the compiled BendingBooks 1.0.2 core (the original source file was lost).
// It rebuilds to the same classes and methods. Cleanups welcome.
package dev.bendingbooks;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import me.moros.bending.api.GameProvider;
import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.ability.SequenceStep;
import me.moros.bending.api.ability.AbilityDescription.Sequence;
import me.moros.bending.api.ability.element.Element;
import me.moros.bending.api.event.BindChangeEvent;
import me.moros.bending.api.event.ElementChangeEvent;
import me.moros.bending.api.event.EventBus;
import me.moros.bending.api.event.UserRegisterEvent;
import me.moros.bending.api.event.BindChangeEvent.Multi;
import me.moros.bending.api.event.BindChangeEvent.Single;
import me.moros.bending.api.event.ElementChangeEvent.ElementAction;
import me.moros.bending.api.registry.Registries;
import me.moros.bending.api.user.User;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import net.kyori.adventure.translation.GlobalTranslator;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Sound;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.PermissionAttachment;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;

public final class BendingBooksPlugin extends JavaPlugin implements Listener {
    private final Map<UUID, PermissionAttachment> attachments = new HashMap();
    private NamespacedKey bookKey;
    private PlayerData data;
    private AbilityPool pool;
    private Progression progression;
    private double bookChance;
    private boolean combosNeedParts;
    private boolean bendingHooked;

    public void onEnable() {
        DupeGuard.install(this);
        this.saveDefaultConfig();
        this.bookKey = new NamespacedKey(this, "ability");
        this.data = new PlayerData(this.getDataFolder(), this.getLogger());
        this.getServer().getPluginManager().registerEvents(this, this);
        this.getLifecycleManager()
            .registerEventHandler(
                LifecycleEvents.COMMANDS,
                event -> event.registrar().register("bendingbooks", "Your bending level and learned abilities.", List.of("bbooks"), new BooksCommand(this))
            );
        Bukkit.getScheduler().runTask(this, () -> {
            this.reloadSettings();
            this.hookBending();
            Bukkit.getOnlinePlayers().forEach(this::refresh);
        });
    }

    public void onDisable() {
        this.attachments.values().forEach(PermissionAttachment::remove);
        this.attachments.clear();
    }

    void reloadSettings() {
        this.reloadConfig();
        FileConfiguration config = this.getConfig();
        this.bookChance = clamp(config.getDouble("book-chance", 0.33333334F));
        this.combosNeedParts = config.getBoolean("combos-need-parts", true);
        Map<Element, String> starters = new EnumMap(Element.class);

        for (Element element : Element.values()) {
            starters.put(element, config.getString("starter-abilities." + element.name().toLowerCase(Locale.ROOT)));
        }

        this.pool = new AbilityPool(starters, config.getBoolean("free-passives", true), this.getLogger());
        this.progression = new Progression(config, this.getLogger());
        this.getLogger().info("Loaded " + this.pool.managed().size() + " Bending abilities.");

        for (Element element : Element.values()) {
            int[] perTier = new int[this.progression.maxLevel() + 1];
            this.pool.learnable(element).forEach(desc -> perTier[this.progression.tierOf(desc)]++);
            StringBuilder tiers = new StringBuilder();

            for (int tier = 1; tier <= this.progression.maxLevel(); tier++) {
                tiers.append(tier == 1 ? "" : ", ").append(this.progression.levelName(tier)).append(' ').append(perTier[tier]);
            }

            AbilityDescription starter = this.pool.starter(element);
            this.getLogger().info(elementName(element) + ": starter " + (starter == null ? "none" : plainName(starter)) + ", books by level: " + tiers);
        }

        List<String> unlocked = new ArrayList();

        for (AbilityDescription desc : this.pool.managed()) {
            if (desc.permissions().isEmpty()) {
                unlocked.add(plainName(desc));
            }
        }

        if (!unlocked.isEmpty()) {
            this.getLogger().warning("These abilities have no permission in Bending, so they can't be locked: " + unlocked);
        }

        Bukkit.getOnlinePlayers().forEach(this::refresh);
    }

    private void hookBending() {
        if (!this.bendingHooked) {
            EventBus bus = GameProvider.get().eventBus();
            bus.subscribe(ElementChangeEvent.class, this::onElementChange);
            bus.subscribe(BindChangeEvent.class, this::onBindChange);
            bus.subscribe(UserRegisterEvent.class, event -> {
                UUID id = event.user().uuid();
                Bukkit.getScheduler().runTask(this, () -> {
                    Player player = Bukkit.getPlayer(id);
                    if (player != null) {
                        this.refresh(player);
                    }
                });
            });
            this.bendingHooked = true;
        }
    }

    static User user(Player player) {
        return Registries.BENDERS.get(player.getUniqueId());
    }

    static Element elementOf(User user) {
        return user != null && !user.elements().isEmpty() ? (Element)user.elements().iterator().next() : null;
    }

    boolean knows(UUID id, AbilityDescription desc) {
        return this.pool.isFree(desc) || this.data.learned(id).contains(desc.key().asString());
    }

    List<AbilityDescription> knownForLevel(UUID id, Element element) {
        List<AbilityDescription> list = new ArrayList();
        AbilityDescription starter = this.pool.starter(element);
        if (starter != null) {
            list.add(starter);
        }

        for (AbilityDescription desc : this.pool.learnable(element)) {
            if (this.data.learned(id).contains(desc.key().asString())) {
                list.add(desc);
            }
        }

        return list;
    }

    int level(UUID id, Element element) {
        return element == null ? 0 : this.progression.levelFor(this.knownForLevel(id, element).size());
    }

    private boolean partsKnown(UUID id, AbilityDescription desc) {
        if (desc instanceof Sequence sequence) {
            for (SequenceStep step : sequence.steps()) {
                if (!this.knows(id, step.ability())) {
                    return false;
                }
            }

            return true;
        } else {
            return true;
        }
    }

    void refresh(Player player) {
        if (this.pool != null && player.isOnline()) {
            PermissionAttachment attachment = (PermissionAttachment)this.attachments.computeIfAbsent(player.getUniqueId(), k -> player.addAttachment(this));

            for (AbilityDescription desc : this.pool.managed()) {
                boolean allowed = this.knows(player.getUniqueId(), desc);

                for (String permission : desc.permissions()) {
                    attachment.setPermission(permission, allowed);
                }
            }

            User user = user(player);
            if (user != null) {
                this.clearBendingPermissionCache(user);
            }
        }
    }

    private void clearBendingPermissionCache(User user) {
        try {
            for (Class<?> type = user.getClass(); type != null; type = type.getSuperclass()) {
                try {
                    Field field = type.getDeclaredField("permissionCache");
                    field.setAccessible(true);
                    Object cache = field.get(user);
                    Class<?> cacheType = Class.forName("com.github.benmanes.caffeine.cache.Cache", false, cache.getClass().getClassLoader());
                    Method invalidateAll = cacheType.getMethod("invalidateAll", new Class[0]);
                    invalidateAll.invoke(cache, new Object[0]);
                    return;
                } catch (NoSuchFieldException ignored) {
                }
            }
        } catch (ReflectiveOperationException | RuntimeException var8) {
        }
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        this.refresh(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        PermissionAttachment attachment = (PermissionAttachment)this.attachments.remove(event.getPlayer().getUniqueId());
        if (attachment != null) {
            attachment.remove();
        }

        this.data.unload(event.getPlayer().getUniqueId());
    }

    private void onElementChange(ElementChangeEvent event) {
        Player player = Bukkit.getPlayer(event.user().uuid());
        if (player != null && this.pool != null) {
            Set<Element> before = EnumSet.noneOf(Element.class);
            before.addAll(event.user().elements());
            if (event.type() == ElementAction.ADD && !before.isEmpty() && !player.hasPermission("bendingbooks.multielement")) {
                event.cancelled(true);
                player.sendMessage(
                    Component.text(
                        "You can only bend one element. Use /bending choose to switch, but you will forget every ability you learned.", NamedTextColor.RED
                    )
                );
            } else {
                Bukkit.getScheduler().runTask(this, () -> {
                    if (DupeGuard.firstThisTick(player)) {
                        this.afterElementChange(player, before);
                    }
                });
            }
        }
    }

    private void afterElementChange(Player player, Set<Element> before) {
        User user = user(player);
        if (user != null && player.isOnline()) {
            UUID id = player.getUniqueId();
            Set<Element> after = EnumSet.noneOf(Element.class);
            after.addAll(user.elements());
            Set<Element> lost = EnumSet.noneOf(Element.class);

            for (Element element : before) {
                if (!after.contains(element)) {
                    lost.add(element);
                }
            }

            if (!lost.isEmpty()) {
                int forgotten = this.data.forget(id, key -> {
                    AbilityDescription desc = Registries.ABILITIES.get(Key.key(key));
                    return desc == null || lost.contains(AbilityPool.elementOf(desc));
                });
                if (forgotten > 0) {
                    player.sendMessage(Component.text("You switched elements and forgot the " + forgotten + " abilities you had learned.", NamedTextColor.RED));
                }
            }

            this.refresh(player);

            for (int slot = 1; slot <= 9; slot++) {
                AbilityDescription bound = user.boundAbility(slot);
                if (bound != null && this.pool.isManaged(bound) && (!this.knows(id, bound) || !after.contains(AbilityPool.elementOf(bound)))) {
                    user.clearSlot(slot);
                }
            }

            for (Element element : after) {
                if (!before.contains(element)) {
                    this.welcome(player, user, element);
                }
            }
        }
    }

    private void welcome(Player player, User user, Element element) {
        AbilityDescription starter = this.pool.starter(element);
        if (starter != null) {
            this.autoBind(user, starter);
        }

        player.sendMessage(
            Component.text()
                .append(Component.text("You are now a " + elementName(element) + "bender! ", element.color()))
                .append(
                    Component.text(
                        "You start as a "
                            + this.progression.levelName(this.level(player.getUniqueId(), element))
                            + (starter == null ? "." : " and know " + plainName(starter) + "."),
                        NamedTextColor.GRAY
                    )
                )
                .build()
        );
        player.sendMessage(
            Component.text(
                "Loot chests around the world can hold " + elementName(element) + " books that teach new abilities. Check your progress with /bendingbooks.",
                NamedTextColor.GRAY
            )
        );
    }

    private void onBindChange(BindChangeEvent event) {
        Player player = Bukkit.getPlayer(event.user().uuid());
        if (player != null && this.pool != null) {
            List<AbilityDescription> wanted = new ArrayList();
            if (event instanceof Single single && single.ability() != null) {
                wanted.add(single.ability());
            } else if (event instanceof Multi multi) {
                for (AbilityDescription desc : multi.preset().abilities()) {
                    if (desc != null) {
                        wanted.add(desc);
                    }
                }
            }

            for (AbilityDescription desc : wanted) {
                if (this.pool.isManaged(desc) && !this.knows(player.getUniqueId(), desc)) {
                    event.cancelled(true);
                    player.sendMessage(Component.text("You haven't learned " + plainName(desc) + " yet. Find its book in a loot chest.", NamedTextColor.RED));
                    return;
                }
            }
        }
    }

    private void autoBind(User user, AbilityDescription desc) {
        if (desc.canBind()) {
            for (int slot = 1; slot <= 9; slot++) {
                if (desc.equals(user.boundAbility(slot))) {
                    return;
                }
            }

            for (int slot = 1; slot <= 9; slot++) {
                if (user.boundAbility(slot) == null) {
                    user.bindAbility(slot, desc);
                    return;
                }
            }
        }
    }

    @EventHandler(ignoreCancelled = true)
    public void onLootGenerate(LootGenerateEvent event) {
        if (this.pool != null && !event.isPlugin() && event.getInventoryHolder() != null && event.getEntity() instanceof Player player) {
            Element element = elementOf(user(player));
            if (element != null) {
                ThreadLocalRandom random = ThreadLocalRandom.current();
                if (!(random.nextDouble() >= this.bookChance)) {
                    AbilityDescription desc = this.rollBook(player, element, random);
                    if (desc != null) {
                        event.getLoot().add(this.createBook(desc));
                        player.sendMessage(Component.text("You sense a " + elementName(element) + " book in this chest...", element.color()));
                    }
                }
            }
        }
    }

    private AbilityDescription rollBook(Player player, Element element, ThreadLocalRandom random) {
        UUID id = player.getUniqueId();
        int level = this.level(id, element);
        Set<String> carried = new HashSet();
        this.collectBooks(player.getInventory(), carried);
        this.collectBooks(player.getEnderChest(), carried);
        List<AbilityDescription> fresh = new ArrayList();

        for (AbilityDescription desc : this.pool.learnable(element)) {
            if (!this.knows(id, desc)
                && !carried.contains(desc.key().asString())
                && this.progression.tierOf(desc) <= level
                && (!this.combosNeedParts || this.partsKnown(id, desc))) {
                fresh.add(desc);
            }
        }

        return fresh.isEmpty() ? null : (AbilityDescription)fresh.get(random.nextInt(fresh.size()));
    }

    private void collectBooks(Inventory inventory, Set<String> into) {
        for (ItemStack item : inventory.getContents()) {
            if (item != null && item.getType() == Material.BOOK && item.hasItemMeta()) {
                String key = item.getItemMeta().getPersistentDataContainer().get(this.bookKey, PersistentDataType.STRING);
                if (key != null) {
                    into.add(key);
                }
            }
        }
    }

    ItemStack createBook(AbilityDescription desc) {
        Element element = AbilityPool.elementOf(desc);
        TextColor color = element == null ? NamedTextColor.WHITE : element.color();
        int tier = this.progression.tierOf(desc);
        ItemStack item = new ItemStack(Material.BOOK);
        item.editMeta(
            meta -> {
                meta.displayName(Component.text(plainName(desc) + " Book", color).decoration(TextDecoration.ITALIC, false));
                meta.lore(
                    List.of(
                        (TextComponent)Component.text(elementName(element) + "bending", color).decoration(TextDecoration.ITALIC, false),
                        (TextComponent)Component.text("Level needed: " + this.progression.levelName(tier) + " (" + tier + ")", NamedTextColor.GRAY)
                            .decoration(TextDecoration.ITALIC, false),
                        Component.text("Right-click to learn this ability.", NamedTextColor.DARK_GRAY)
                    )
                );
                meta.setEnchantmentGlintOverride(true);
                meta.getPersistentDataContainer().set(this.bookKey, PersistentDataType.STRING, desc.key().asString());
            }
        );
        return item;
    }

    @EventHandler
    public void onReadBook(PlayerInteractEvent event) {
        if (event.getAction() == Action.RIGHT_CLICK_AIR || event.getAction() == Action.RIGHT_CLICK_BLOCK) {
            ItemStack item = event.getItem();
            if (item != null && item.hasItemMeta()) {
                String key = item.getItemMeta().getPersistentDataContainer().get(this.bookKey, PersistentDataType.STRING);
                if (key != null && this.pool != null) {
                    event.setCancelled(true);
                    Player player = event.getPlayer();
                    UUID id = player.getUniqueId();
                    AbilityDescription desc = Registries.ABILITIES.get(Key.key(key));
                    if (desc == null) {
                        player.sendMessage(Component.text("The ability in this book no longer exists.", NamedTextColor.RED));
                    } else {
                        User user = user(player);
                        Element element = AbilityPool.elementOf(desc);
                        if (elementOf(user) == null) {
                            player.sendMessage(Component.text("Choose an element first with /bending choose.", NamedTextColor.RED));
                        } else if (element == null || !user.hasElement(element)) {
                            player.sendMessage(Component.text("Only a " + elementName(element) + "bender can read this book.", NamedTextColor.RED));
                        } else if (this.knows(id, desc)) {
                            player.sendMessage(Component.text("You already know " + plainName(desc) + ".", NamedTextColor.YELLOW));
                        } else {
                            int levelBefore = this.level(id, element);
                            int tier = this.progression.tierOf(desc);
                            if (tier > levelBefore) {
                                int more = this.progression.abilitiesNeeded(tier) - this.knownForLevel(id, element).size();
                                player.sendMessage(
                                    Component.text(
                                        "This book is too advanced. You need to be "
                                            + this.progression.levelName(tier)
                                            + " (learn "
                                            + more
                                            + " more "
                                            + (more == 1 ? "ability" : "abilities")
                                            + ").",
                                        NamedTextColor.RED
                                    )
                                );
                            } else if (this.combosNeedParts && !this.partsKnown(id, desc)) {
                                player.sendMessage(
                                    Component.text(
                                        "You need to know every move in " + plainName(desc) + " before you can learn this combo.", NamedTextColor.RED
                                    )
                                );
                            } else {
                                item.setAmount(item.getAmount() - 1);
                                this.teach(player, desc);
                            }
                        }
                    }
                }
            }
        }
    }

    void teach(Player player, AbilityDescription desc) {
        UUID id = player.getUniqueId();
        Element element = AbilityPool.elementOf(desc);
        int levelBefore = this.level(id, element);
        if (this.data.learn(id, desc.key().asString())) {
            this.refresh(player);
            User user = user(player);
            if (user != null) {
                this.autoBind(user, desc);
            }

            player.sendMessage(Component.text("You learned " + plainName(desc) + "!", element.color()));
            player.playSound(player.getLocation(), Sound.ENTITY_PLAYER_LEVELUP, 0.7F, 1.2F);
            int levelAfter = this.level(id, element);
            if (levelAfter > levelBefore) {
                String name = this.progression.levelName(levelAfter);
                player.showTitle(
                    Title.title(Component.text(name, element.color()), Component.text(elementName(element) + "bending level up", NamedTextColor.GRAY))
                );
                player.sendMessage(
                    Component.text(
                        "You are now a"
                            + (startsWithVowel(name) ? "n " : " ")
                            + name
                            + " "
                            + elementName(element)
                            + "bender. Stronger books can now appear in chests.",
                        element.color()
                    )
                );
            }
        }
    }

    void forgetAll(Player player) {
        this.data.clear(player.getUniqueId());
        this.refresh(player);
        User user = user(player);
        if (user != null) {
            for (int slot = 1; slot <= 9; slot++) {
                AbilityDescription bound = user.boundAbility(slot);
                if (bound != null && this.pool.isManaged(bound) && !this.knows(player.getUniqueId(), bound)) {
                    user.clearSlot(slot);
                }
            }
        }
    }

    AbilityPool pool() {
        return this.pool;
    }

    Progression progression() {
        return this.progression;
    }

    static String plainName(AbilityDescription desc) {
        String name = PlainTextComponentSerializer.plainText().serialize(GlobalTranslator.render(desc.displayName(), Locale.US));
        if (name.isBlank() || name.startsWith("bending.")) {
            name = desc.key().value();
        }

        return name;
    }

    static String elementName(Element element) {
        if (element == null) {
            return "Unknown";
        }

        String lower = element.name().toLowerCase(Locale.ROOT);
        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    private static boolean startsWithVowel(String text) {
        return !text.isEmpty() && "AEIOUaeiou".indexOf(text.charAt(0)) >= 0;
    }

    private static double clamp(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }
}
