package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.RecipeChoice;
import org.bukkit.inventory.ShapedRecipe;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.util.Vector;

/**
 * 1.5.0 Spirit Wards: craftable defenses. Place one and it works on every monster within 7 blocks, forever.
 * Frost slows, Flame burns, Gale throws them back. 8 per player.
 */
final class Wards implements Listener {
  enum Kind {
    FROST("ward_frost", Material.BLUE_ICE, Material.SNOWBALL, "§bFrost Ward", "Slows every monster within 7 blocks."),
    FLAME("ward_flame", Material.MAGMA_BLOCK, Material.BLAZE_POWDER, "§6Flame Ward", "Sets monsters within 7 blocks on fire."),
    GALE("ward_gale", Material.CHISELED_QUARTZ_BLOCK, Material.FEATHER, "§fGale Ward", "Throws monsters out of a 7 block circle.");

    final String id;
    final Material block;
    final Material ingredient;
    final String name;
    final String what;

    Kind(String id, Material block, Material ingredient, String name, String what) {
      this.id = id;
      this.block = block;
      this.ingredient = ingredient;
      this.name = name;
      this.what = what;
    }

    static Kind byId(String id) {
      for (Kind k : values()) {
        if (k.id.equals(id)) {
          return k;
        }
      }
      return null;
    }
  }

  record Ward(Kind kind, UUID owner, String world, int x, int y, int z) {
  }

  static final double RADIUS = 7;
  private final Rpg rpg;
  private final File file;
  private final int perPlayer;
  private final Map<String, Ward> wards = new HashMap<>();
  private final NamespacedKey idKey;
  private int ticks;

  Wards(Rpg rpg) {
    this.rpg = rpg;
    this.file = new File(rpg.plugin.getDataFolder(), "wards.yml");
    this.perPlayer = rpg.plugin.getConfig().getInt("wards.per-player", 8);
    this.idKey = new NamespacedKey(rpg.plugin, "frontier_item");
    load();
    for (Kind k : Kind.values()) {
      try {
        ShapedRecipe recipe = new ShapedRecipe(new NamespacedKey(rpg.plugin, k.id), item(k));
        recipe.shape(" S ", "IBI", " I ");
        recipe.setIngredient('S', new RecipeChoice.ExactChoice(Items.shard()));
        recipe.setIngredient('I', k.ingredient);
        recipe.setIngredient('B', k.block);
        Bukkit.addRecipe(recipe);
      } catch (Throwable t) {
        // already registered (reload) or recipe API changed: wards just can't be crafted
      }
    }
    Bukkit.getScheduler().runTaskTimer(rpg.plugin, this::tick, 60L, 10L);
  }

  /** The ward item. No custom model: it looks like its block. */
  ItemStack item(Kind k) {
    ItemStack item = new ItemStack(k.block);
    ItemMeta meta = item.getItemMeta();
    meta.setDisplayName(k.name);
    meta.setLore(List.of("§7" + k.what, "§7Place it. Only hurts monsters.", "§8Spirit Ward (" + perPlayer + " per player)"));
    meta.getPersistentDataContainer().set(idKey, PersistentDataType.STRING, k.id);
    item.setItemMeta(meta);
    return item;
  }

  private static String key(Block b) {
    return b.getWorld().getName() + "," + b.getX() + "," + b.getY() + "," + b.getZ();
  }

  boolean isWard(Block b) {
    return !wards.isEmpty() && wards.containsKey(key(b));
  }

  private int count(UUID owner) {
    int n = 0;
    for (Ward w : wards.values()) {
      if (w.owner().equals(owner)) {
        n++;
      }
    }
    return n;
  }

  @EventHandler(ignoreCancelled = true, priority = EventPriority.HIGH)
  public void onPlace(BlockPlaceEvent event) {
    Kind k = Kind.byId(String.valueOf(Items.id(event.getItemInHand())));
    if (k == null) {
      return;
    }
    Player p = event.getPlayer();
    if (count(p.getUniqueId()) >= perPlayer) {
      event.setCancelled(true);
      Rpg.msg(p, "You already have " + perPlayer + " Spirit Wards placed. Break one to move it.", NamedTextColor.RED);
      return;
    }
    Block b = event.getBlockPlaced();
    wards.put(key(b), new Ward(k, p.getUniqueId(), b.getWorld().getName(), b.getX(), b.getY(), b.getZ()));
    save();
    Rpg.msg(p, k.name.substring(2) + " placed (" + count(p.getUniqueId()) + "/" + perPlayer + "). " + k.what, NamedTextColor.AQUA);
    Sfx.at(b.getLocation().add(0.5, 0.5, 0.5), "ward.place", org.bukkit.SoundCategory.BLOCKS, 0.6f, 1f);
  }

  @EventHandler(ignoreCancelled = true)
  public void onBreak(BlockBreakEvent event) {
    Ward w = wards.remove(key(event.getBlock()));
    if (w == null) {
      return;
    }
    save();
    event.setDropItems(false);
    event.getBlock().getWorld().dropItemNaturally(event.getBlock().getLocation().add(0.5, 0.5, 0.5), item(w.kind()));
  }

  // ======================================================================= effects

  private static boolean monster(Entity e) {
    if (e instanceof Player || !(e instanceof LivingEntity) || e.isDead()) {
      return false;
    }
    var tags = e.getScoreboardTags();
    return e instanceof org.bukkit.entity.Enemy || tags.contains("frontier_mob") || tags.contains("frontier_boss");
  }

  private void tick() {
    if (wards.isEmpty()) {
      return;
    }
    ticks++;
    boolean second = ticks % 2 == 0;
    for (Ward w : new ArrayList<>(wards.values())) {
      World world = Bukkit.getWorld(w.world());
      if (world == null || !world.isChunkLoaded(w.x() >> 4, w.z() >> 4)) {
        continue;
      }
      Block b = world.getBlockAt(w.x(), w.y(), w.z());
      if (b.getType() != w.kind().block) {
        wards.remove(key(b)); // replaced or blown up some other way
        save();
        continue;
      }
      Location c = new Location(world, w.x() + 0.5, w.y() + 0.5, w.z() + 0.5);
      if (second) {
        ring(c, w.kind());
      }
      Player owner = Bukkit.getPlayer(w.owner());
      for (Entity e : world.getNearbyEntities(c, RADIUS, 4, RADIUS)) {
        if (!monster(e) || e.getLocation().distanceSquared(c) > RADIUS * RADIUS) {
          continue;
        }
        LivingEntity le = (LivingEntity) e;
        boolean big = e.getScoreboardTags().contains("frontier_boss") || e.getScoreboardTags().contains("frontier_keeper");
        switch (w.kind()) {
          case FROST -> {
            le.addPotionEffect(new PotionEffect(PotionEffectType.SLOWNESS, 30, big ? 0 : 2));
            le.setFreezeTicks(100); // shivering, below the 140 where freezing starts to hurt
            if (second) {
              world.spawnParticle(Particle.SNOWFLAKE, le.getLocation().add(0, 1, 0), 4, 0.3, 0.5, 0.3, 0.01);
            }
          }
          case FLAME -> {
            le.setFireTicks(60);
            boolean credit = owner != null && owner.getWorld().equals(world) && owner.getLocation().distanceSquared(c) < 64 * 64;
            double dmg = big ? 0.75 : 1.5;
            if (credit) {
              le.damage(dmg, owner); // the owner gets the kill (and its rewards, and its grudge)
            } else {
              le.damage(dmg);
            }
          }
          case GALE -> {
            if (second) {
              Vector away = le.getLocation().toVector().subtract(c.toVector()).setY(0);
              if (away.lengthSquared() < 0.01) {
                away = new Vector(1, 0, 0);
              }
              Vector push = away.normalize().multiply(big ? 0.35 : 0.9);
              push.setY(big ? 0.15 : 0.35);
              le.setVelocity(push);
              world.spawnParticle(Particle.CLOUD, le.getLocation().add(0, 0.5, 0), 5, 0.2, 0.2, 0.2, 0.02);
            }
          }
        }
      }
    }
  }

  private static void ring(Location c, Kind k) {
    Particle p = k == Kind.FROST ? Particle.SNOWFLAKE : k == Kind.FLAME ? Particle.FLAME : Particle.CLOUD;
    World w = c.getWorld();
    for (int i = 0; i < 16; i++) {
      double a = Math.PI * 2 * i / 16;
      w.spawnParticle(p, c.clone().add(Math.cos(a) * RADIUS, 0.2, Math.sin(a) * RADIUS), 1, 0, 0, 0, 0);
    }
    w.spawnParticle(p, c.clone().add(0, 0.8, 0), 3, 0.15, 0.2, 0.15, 0.01);
  }

  // ======================================================================= saving

  private void save() {
    YamlConfiguration y = new YamlConfiguration();
    int i = 0;
    for (Ward w : wards.values()) {
      String k = "wards." + i++;
      y.set(k + ".kind", w.kind().id);
      y.set(k + ".owner", w.owner().toString());
      y.set(k + ".world", w.world());
      y.set(k + ".x", w.x());
      y.set(k + ".y", w.y());
      y.set(k + ".z", w.z());
    }
    try {
      y.save(file);
    } catch (IOException e) {
      rpg.plugin.getLogger().warning("Could not save wards: " + e);
    }
  }

  private void load() {
    if (!file.isFile()) {
      return;
    }
    YamlConfiguration y = YamlConfiguration.loadConfiguration(file);
    var sec = y.getConfigurationSection("wards");
    if (sec == null) {
      return;
    }
    for (String k : sec.getKeys(false)) {
      try {
        var s = sec.getConfigurationSection(k);
        Kind kind = Kind.byId(s.getString("kind"));
        if (kind == null) {
          continue;
        }
        Ward w = new Ward(kind, UUID.fromString(s.getString("owner")), s.getString("world"), s.getInt("x"), s.getInt("y"), s.getInt("z"));
        wards.put(w.world() + "," + w.x() + "," + w.y() + "," + w.z(), w);
      } catch (Exception e) {
        rpg.plugin.getLogger().warning("Skipping a broken ward entry: " + e);
      }
    }
  }
}
