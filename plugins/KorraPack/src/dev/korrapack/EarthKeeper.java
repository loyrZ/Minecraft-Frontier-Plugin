package dev.korrapack;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;

import me.moros.bending.api.ability.Ability;
import me.moros.bending.api.ability.common.Pillar;
import me.moros.bending.api.game.AbilityManager;
import me.moros.bending.api.game.Game;
import me.moros.bending.api.platform.Direction;
import me.moros.bending.api.platform.block.Block;
import me.moros.bending.api.registry.Registries;
import me.moros.bending.api.temporal.TempBlock;
import me.moros.bending.api.user.User;
import me.moros.bending.api.util.Tasker;
import me.moros.bending.api.util.material.EarthMaterials;
import net.kyori.adventure.key.Key;

/**
 * Makes the earth moved by Bending's Collapse and RaiseEarth permanent, so it never reverts
 * and can be mined normally (ores drop like normal blocks).
 */
final class EarthKeeper {
  private static final Logger LOG = Logger.getLogger("KorraPack");
  private static final Set<String> KEEP = Set.of("collapse", "raiseearth");

  private final Game game;
  private final Map<Ability, List<Pillar>> tracked = new IdentityHashMap<>();
  private boolean warned;

  EarthKeeper(Game game) {
    this.game = game;
  }

  void start() {
    Tasker.sync().repeat(this::tick, 1);
  }

  private void tick() {
    try {
      Set<Key> worlds = new HashSet<>();
      for (User user : Registries.BENDERS) {
        worlds.add(user.worldKey());
      }
      Set<Ability> alive = java.util.Collections.newSetFromMap(new IdentityHashMap<>());
      for (Key world : worlds) {
        AbilityManager manager = game.abilityManager(world);
        manager.instances().filter(a -> KEEP.contains(a.description().key().value())).forEach(a -> {
          alive.add(a);
          List<Pillar> list = tracked.computeIfAbsent(a, k -> new ArrayList<>());
          for (Pillar p : pillars(a)) {
            if (!list.contains(p)) {
              list.add(p);
            }
          }
        });
      }
      tracked.entrySet().removeIf(e -> {
        if (alive.contains(e.getKey())) {
          return false;
        }
        e.getValue().forEach(this::makePermanent);
        return true;
      });
    } catch (Exception e) {
      if (!warned) {
        warned = true;
        LOG.warning("Permanent earth stopped working: " + e);
      }
    }
  }

  @SuppressWarnings("unchecked")
  private static Iterable<Pillar> pillars(Ability ability) {
    try {
      Field f = ability.getClass().getDeclaredField("pillars");
      f.setAccessible(true);
      Object value = f.get(ability);
      if (value instanceof Iterable<?> it) {
        List<Pillar> out = new ArrayList<>();
        for (Object o : it) {
          if (o instanceof Pillar p) {
            out.add(p);
          }
        }
        return out;
      }
    } catch (ReflectiveOperationException ignored) {
    }
    return List.of();
  }

  private void makePermanent(Pillar pillar) {
    int length = intField(pillar, "length", 6);
    Direction dir = dirField(pillar);
    Collection<Block> heads = new ArrayList<>(pillar.pillarBlocks());
    heads.add(pillar.origin());
    Set<Block> touched = new HashSet<>();
    for (Block head : heads) {
      for (int k = -length - 2; k <= length + 2; k++) {
        touched.add(head.offset(dir.blockX() * k, dir.blockY() * k, dir.blockZ() * k));
      }
    }
    for (Block b : touched) {
      TempBlock.MANAGER.get(b).ifPresent(tb -> {
        if (b.type().isAir() || EarthMaterials.isEarthOrSand(b) || EarthMaterials.isMetalBendable(b)
          || b.type().key().value().endsWith("_ore")) {
          tb.removeWithoutReverting();
        }
      });
    }
  }

  private static int intField(Object o, String name, int fallback) {
    try {
      Field f = o.getClass().getDeclaredField(name);
      f.setAccessible(true);
      return f.getInt(o);
    } catch (ReflectiveOperationException e) {
      try {
        Field f = Pillar.class.getDeclaredField(name);
        f.setAccessible(true);
        return f.getInt(o);
      } catch (ReflectiveOperationException e2) {
        return fallback;
      }
    }
  }

  private static Direction dirField(Pillar p) {
    try {
      Field f = Pillar.class.getDeclaredField("direction");
      f.setAccessible(true);
      Object v = f.get(p);
      if (v instanceof Direction d) {
        return d;
      }
    } catch (ReflectiveOperationException ignored) {
    }
    return Direction.UP;
  }
}
