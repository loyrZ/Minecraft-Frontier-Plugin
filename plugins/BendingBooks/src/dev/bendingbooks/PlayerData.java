// Recovered from the compiled BendingBooks 1.0.2 core (the original source file was lost).
// It rebuilds to the same classes and methods. Cleanups welcome.
package dev.bendingbooks;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.bukkit.configuration.file.YamlConfiguration;

final class PlayerData {
    private final File folder;
    private final Logger log;
    private final Map<UUID, Set<String>> cache = new ConcurrentHashMap();

    PlayerData(File dataFolder, Logger log) {
        this.folder = new File(dataFolder, "players");
        this.log = log;
        this.folder.mkdirs();
    }

    Set<String> learned(UUID id) {
        return (Set<String>)this.cache.computeIfAbsent(id, this::load);
    }

    boolean learn(UUID id, String abilityKey) {
        boolean added = this.learned(id).add(abilityKey);
        if (added) {
            this.save(id);
        }

        return added;
    }

    void clear(UUID id) {
        DupeGuard.clearOffered(id);
        this.learned(id).clear();
        this.save(id);
    }

    int forget(UUID id, Predicate<String> which) {
        DupeGuard.forgetOffered(id, which);
        Set<String> set = this.learned(id);
        int before = set.size();
        set.removeIf(which);
        int removed = before - set.size();
        if (removed > 0) {
            this.save(id);
        }

        return removed;
    }

    void unload(UUID id) {
        this.cache.remove(id);
    }

    private Set<String> load(UUID id) {
        File file = new File(this.folder, id + ".yml");
        Set<String> set = ConcurrentHashMap.newKeySet();
        if (file.exists()) {
            set.addAll(YamlConfiguration.loadConfiguration(file).getStringList("learned"));
        }

        return set;
    }

    private void save(UUID id) {
        YamlConfiguration yaml = new YamlConfiguration();
        yaml.set("learned", new ArrayList(new HashSet(this.learned(id))));

        try {
            yaml.save(new File(this.folder, id + ".yml"));
        } catch (IOException e) {
            this.log.log(Level.WARNING, "Could not save learned abilities for " + id, e);
        }
    }
}
