package dev.bendingbooks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.util.Vector;
import me.moros.bending.api.ability.element.Element;

/**
 * Boss fights in phases. On top of their MythicMobs skills and real bending:
 * - 66% health: phase 2. Calls in adds (more players = more adds) and fires its ultimate.
 * - 33% health: enraged. More adds, and the ultimate repeats every 20 seconds.
 * Ultimates are telegraphed 1.5s ahead so a squad can react: spread out, pull back, or heal up.
 * Bosses also take 85% less damage unless 2+ players are fighting them (see Rpg.onHit).
 */
final class Bosses {
  enum Theme { EARTH, FIRE, WATER, AIR, SPIRIT }

  private static final class State {
    int phase = 1;
    long nextUlt;
    long lastHit = System.currentTimeMillis();
    Element element;
    boolean dressed;
  }

  private final Rpg rpg;
  private final Map<UUID, State> states = new HashMap<>();

  Bosses(Rpg rpg) {
    this.rpg = rpg;
  }

  static Theme theme(String name) {
    String n = name.toLowerCase(java.util.Locale.ROOT);
    if (n.contains("terra") || n.contains("pharaoh")) {
      return Theme.EARTH;
    }
    if (n.contains("phoenix") || n.contains("ember") || n.contains("warchief") || n.contains("commander")) {
      return Theme.FIRE;
    }
    if (n.contains("tide") || n.contains("drowned") || n.contains("vine")) {
      return Theme.WATER;
    }
    if (n.contains("storm") || n.contains("djinn")) {
      return Theme.AIR;
    }
    return Theme.SPIRIT;
  }

  private static String[] adds(Theme t) {
    return switch (t) {
      case EARTH -> new String[]{"Frontier_MudCrawler", "Frontier_Earthshaker"};
      case FIRE -> new String[]{"Frontier_FireSoldier", "Frontier_RogueFirebender"};
      case WATER -> new String[]{"Frontier_Riptide", "Frontier_TideScout"};
      case AIR -> new String[]{"Frontier_GustSprite", "Frontier_Windcaller"};
      case SPIRIT -> new String[]{"Frontier_DarkSpirit", "Frontier_LostSpirit"};
    };
  }

  private static String ultName(Theme t) {
    return switch (t) {
      case EARTH -> "Shockwave";
      case FIRE -> "Firestorm";
      case WATER -> "Riptide";
      case AIR -> "Cyclone";
      case SPIRIT -> "Soul Drain";
    };
  }

  private static String hint(Theme t) {
    return switch (t) {
      case EARTH -> "Get off the ground or get away!";
      case FIRE -> "Spread out!";
      case WATER -> "Brace yourselves, it's pulling you in!";
      case AIR -> "Find cover or prepare to fall!";
      case SPIRIT -> "Back away or it feeds on you!";
    };
  }

  void hitBy(UUID boss) {
    State s = states.get(boss);
    if (s != null) {
      s.lastHit = System.currentTimeMillis();
    }
  }

  private static double max(LivingEntity e) {
    AttributeInstance a = e.getAttribute(Attribute.MAX_HEALTH);
    return a == null ? 20 : a.getValue();
  }

  private static void heal(LivingEntity e, double amount) {
    if (!e.isDead() && amount > 0) {
      e.setHealth(Math.min(max(e), e.getHealth() + amount));
    }
  }

  /** A player healed: any boss that has them as its closest player heals the same share of its health (max 10%). */
  void mirrorHeal(Player p, double amount) {
    double share = Math.min(0.10, amount / Math.max(1, max(p)));
    for (Entity e : p.getNearbyEntities(40, 20, 40)) {
      if (!(e instanceof LivingEntity boss) || !states.containsKey(e.getUniqueId())) {
        continue;
      }
      Player closest = null;
      double best = Double.MAX_VALUE;
      for (Entity o : boss.getNearbyEntities(40, 20, 40)) {
        if (o instanceof Player op) {
          double d = op.getLocation().distanceSquared(boss.getLocation());
          if (d < best) {
            best = d;
            closest = op;
          }
        }
      }
      if (p.equals(closest)) {
        heal(boss, max(boss) * share);
        boss.getWorld().spawnParticle(Particle.HEART, boss.getEyeLocation(), 3, 0.4, 0.4, 0.4, 0);
        if (ThreadLocalRandom.current().nextDouble() < 0.25) {
          p.sendActionBar(Component.text(Frontier.plainName(boss) + " mirrors your healing!", NamedTextColor.RED));
        }
      }
    }
  }

  /** Sovereign: its own element barely hurts it, the counter hurts a lot. */
  double sovereignMultiplier(UUID boss, Element attack) {
    State s = states.get(boss);
    if (s == null || s.element == null || attack == null) {
      return 1;
    }
    if (attack == s.element) {
      return 0.3;
    }
    return attack == counter(s.element) ? 1.6 : 1;
  }

  /** Water douses fire, earth dams water, air erodes earth, fire eats air. */
  static Element counter(Element e) {
    return switch (e) {
      case FIRE -> Element.WATER;
      case WATER -> Element.EARTH;
      case EARTH -> Element.AIR;
      case AIR -> Element.FIRE;
    };
  }

  private static Theme themeOf(Element e) {
    return switch (e) {
      case FIRE -> Theme.FIRE;
      case WATER -> Theme.WATER;
      case EARTH -> Theme.EARTH;
      case AIR -> Theme.AIR;
    };
  }

  /** Bosses wear a crown from the resource pack (they still look fine without it). */
  private void dress(LivingEntity boss, Theme theme, boolean sovereign) {
    try {
      org.bukkit.inventory.ItemStack crown = new org.bukkit.inventory.ItemStack(org.bukkit.Material.PAPER);
      org.bukkit.inventory.meta.ItemMeta meta = crown.getItemMeta();
      Items.model(meta, sovereign ? "crown_sovereign" : "crown_" + theme.name().toLowerCase(java.util.Locale.ROOT));
      crown.setItemMeta(meta);
      boss.getEquipment().setHelmet(crown);
      boss.getEquipment().setHelmetDropChance(0f);
    } catch (Throwable ignored) {
    }
    if (sovereign) {
      try {
        AttributeInstance scale = boss.getAttribute(Attribute.SCALE);
        if (scale != null) {
          scale.setBaseValue(2.5);
        }
      } catch (Throwable ignored) {
      }
    }
  }

  /** Every second, for each boss with players near it. */
  void tick(LivingEntity boss, List<Player> near) {
    if (boss.isDead()) {
      states.remove(boss.getUniqueId());
      return;
    }
    State s = states.computeIfAbsent(boss.getUniqueId(), k -> new State());
    double pct = boss.getHealth() / max(boss);
    String name = Frontier.plainName(boss);
    Theme theme = theme(name);
    long now = System.currentTimeMillis();
    boolean sovereign = boss.getScoreboardTags().contains(SpiritWorld.TAG);
    if (!s.dressed) {
      s.dressed = true;
      dress(boss, theme, sovereign);
    }
    // Left alone, bosses recover 3% a second.
    if (now - s.lastHit > 5000 && pct < 1) {
      heal(boss, max(boss) * 0.03);
      if (now - s.lastHit < 7000) {
        for (Player p : near) {
          p.sendActionBar(Component.text(name + " is recovering. Keep the pressure on!", NamedTextColor.YELLOW));
        }
      }
    }
    if (sovereign) {
      Element want = pct > 0.75 ? Element.FIRE : pct > 0.5 ? Element.WATER : pct > 0.25 ? Element.EARTH : Element.AIR;
      if (want != s.element) {
        s.element = want;
        for (Player p : near) {
          p.showTitle(net.kyori.adventure.title.Title.title(Component.text("The Sovereign turns to " + BendingBooksPlugin.elementName(want), NamedTextColor.DARK_PURPLE),
            Component.text(BendingBooksPlugin.elementName(counter(want)) + "benders, now!", NamedTextColor.YELLOW),
            net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(200), java.time.Duration.ofSeconds(2), java.time.Duration.ofMillis(500))));
        }
        callAdds(boss, themeOf(want), near.size());
        telegraph(boss, themeOf(want), near);
        s.nextUlt = now + 18_000;
      } else if (now >= s.nextUlt) {
        telegraph(boss, themeOf(want), near);
        s.nextUlt = now + 18_000;
      }
      return;
    }
    if (s.phase == 1 && pct <= 0.66) {
      s.phase = 2;
      announce(near, name + " grows furious!", NamedTextColor.GOLD);
      callAdds(boss, theme, near.size());
      telegraph(boss, theme, near);
      s.nextUlt = now + 30_000;
    } else if (s.phase == 2 && pct <= 0.33) {
      s.phase = 3;
      announce(near, name + " is ENRAGED!", NamedTextColor.RED);
      callAdds(boss, theme, near.size() + 1);
      telegraph(boss, theme, near);
      s.nextUlt = now + 20_000;
    } else if (s.phase >= 2 && now >= s.nextUlt) {
      telegraph(boss, theme, near);
      s.nextUlt = now + (s.phase == 3 ? 20_000 : 35_000);
    }
  }

  void forget(UUID boss) {
    states.remove(boss);
  }

  private static void announce(List<Player> near, String text, NamedTextColor color) {
    for (Player p : near) {
      p.sendMessage(Component.text(text, color));
    }
  }

  private void callAdds(LivingEntity boss, Theme theme, int count) {
    String[] pool = adds(theme);
    int level = rpg.frontier.mobLevel(boss.getLocation()) + 1;
    for (int i = 0; i < count; i++) {
      Location at = boss.getLocation().clone().add(ThreadLocalRandom.current().nextDouble(-5, 5), 0.5, ThreadLocalRandom.current().nextDouble(-5, 5));
      rpg.frontier.spawnMythic(pool[ThreadLocalRandom.current().nextInt(pool.length)], level, at, "boss_add");
    }
  }

  /** Warn, then hit 1.5 seconds later. */
  private void telegraph(LivingEntity boss, Theme theme, List<Player> near) {
    String name = Frontier.plainName(boss);
    for (Player p : near) {
      p.showTitle(net.kyori.adventure.title.Title.title(Component.text(name + ": " + ultName(theme), NamedTextColor.RED),
        Component.text(hint(theme), NamedTextColor.YELLOW),
        net.kyori.adventure.title.Title.Times.times(java.time.Duration.ofMillis(100), java.time.Duration.ofMillis(1500), java.time.Duration.ofMillis(300))));
      p.playSound(boss.getLocation(), "entity.warden.sonic_charge", 1f, 1f);
    }
    Bukkit.getScheduler().runTaskLater(rpg.plugin, () -> ultimate(boss, theme), 30L);
  }

  private void ultimate(LivingEntity boss, Theme theme) {
    if (boss.isDead()) {
      return;
    }
    Location c = boss.getLocation();
    List<Player> hit = new ArrayList<>();
    double radius = switch (theme) {
      case WATER -> 18;
      case AIR -> 12;
      case FIRE -> 9;
      default -> 10;
    };
    for (Entity e : boss.getNearbyEntities(radius, 8, radius)) {
      if (e instanceof Player p && !p.isDead()) {
        hit.add(p);
      }
    }
    for (Player p : boss.getWorld().getPlayers()) {
      if (p.getLocation().distanceSquared(c) < 48 * 48) {
        Particle particle = switch (theme) {
          case EARTH -> Particle.CAMPFIRE_COSY_SMOKE;
          case FIRE -> Particle.FLAME;
          case WATER -> Particle.SPLASH;
          case AIR -> Particle.CLOUD;
          case SPIRIT -> Particle.SOUL;
        };
        p.spawnParticle(particle, c, 200, radius / 2, 1.5, radius / 2, 0.05);
      }
    }
    for (Player p : hit) {
      Vector away = p.getLocation().toVector().subtract(c.toVector());
      if (away.lengthSquared() < 0.01) {
        away = new Vector(0.1, 0, 0.1);
      }
      away.normalize();
      switch (theme) {
        case EARTH -> {
          p.damage(6, boss);
          p.setVelocity(away.multiply(1.3).setY(0.9));
        }
        case FIRE -> {
          p.damage(5, boss);
          p.setFireTicks(120);
        }
        case WATER -> {
          p.damage(4, boss);
          p.setVelocity(away.multiply(-1.4).setY(0.4));
        }
        case AIR -> {
          p.damage(3, boss);
          p.setVelocity(new Vector(0, 1.7, 0));
        }
        case SPIRIT -> {
          p.damage(6, boss);
          AttributeInstance max = boss.getAttribute(Attribute.MAX_HEALTH);
          boss.setHealth(Math.min(max == null ? boss.getHealth() : max.getValue(), boss.getHealth() + 8));
        }
      }
    }
  }
}
