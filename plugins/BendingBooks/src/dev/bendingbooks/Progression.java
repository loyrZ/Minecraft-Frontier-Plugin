// Recovered from the compiled BendingBooks 1.0.2 core (the original source file was lost).
// It rebuilds to the same classes and methods. Cleanups welcome.
package dev.bendingbooks;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Logger;
import me.moros.bending.api.ability.AbilityDescription;
import me.moros.bending.api.registry.Registries;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;

final class Progression {
    private static final int DEFAULT_TIER = 2;
    private final List<Progression.Level> levels = new ArrayList();
    private final Map<AbilityDescription, Integer> tiers = new HashMap();

    Progression(FileConfiguration config, Logger log) {
        for (Map<?, ?> entry : config.getMapList("levels")) {
            Object name = entry.get("name");
            if (name != null && entry.get("abilities-needed") instanceof Number n) {
                this.levels.add(new Progression.Level(name.toString(), n.intValue()));
            }
        }

        if (this.levels.isEmpty()) {
            this.levels.add(new Progression.Level("Novice", 1));
            this.levels.add(new Progression.Level("Adept", 3));
            this.levels.add(new Progression.Level("Expert", 6));
            this.levels.add(new Progression.Level("Master", 9));
        }

        this.levels.sort((a, b) -> Integer.compare(a.abilitiesNeeded(), b.abilitiesNeeded()));
        ConfigurationSection section = config.getConfigurationSection("ability-tiers");
        if (section != null) {
            for (String name : section.getKeys(false)) {
                AbilityDescription desc = Registries.ABILITIES.fromString(name);
                if (desc == null) {
                    log.warning("ability-tiers: no Bending ability called '" + name + "', skipping it.");
                } else {
                    this.tiers.put(desc, section.getInt(name, 2));
                }
            }
        }
    }

    int tierOf(AbilityDescription desc) {
        int tier = (Integer)this.tiers.getOrDefault(desc, 2);
        return Math.max(1, Math.min(this.levels.size(), tier));
    }

    int levelFor(int knownAbilities) {
        int level = 0;

        for (int i = 0; i < this.levels.size(); i++) {
            if (knownAbilities >= ((Progression.Level)this.levels.get(i)).abilitiesNeeded()) {
                level = i + 1;
            }
        }

        return level;
    }

    int maxLevel() {
        return this.levels.size();
    }

    String levelName(int level) {
        return level >= 1 && level <= this.levels.size() ? ((Progression.Level)this.levels.get(level - 1)).name() : "Unranked";
    }

    int abilitiesNeeded(int level) {
        return ((Progression.Level)this.levels.get(Math.max(0, Math.min(this.levels.size(), level) - 1))).abilitiesNeeded();
    }

    record Level(String name, int abilitiesNeeded) {
    }
}
