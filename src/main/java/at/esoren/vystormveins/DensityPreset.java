package at.esoren.vystormveins;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.bukkit.configuration.file.YamlConfiguration;

final class DensityPreset {
    static final List<String> NAMES = List.of("mixed", "rare-large", "frequent-small", "deep-rebalance");

    static List<String> rebalance(YamlConfiguration config) {
        if (config.getInt("migrations.deep-vein-rebalance") >= 1 || !DeepVeins.migrateDefaults(config)) return List.of();
        config.set("migrations.deep-vein-rebalance", 1);
        return List.of("deep-veins.vein.size  48 → 24", "deep-veins.vein.chance  0.02 → 0.01", "migrations.deep-vein-rebalance  → 1");
    }

    static List<String> overlay(YamlConfiguration config, YamlConfiguration preset) {
        List<String> changes = new ArrayList<>();
        for (String root : List.of("deposits", "replace_natural")) {
            var section = Objects.requireNonNull(preset.getConfigurationSection(root), root);
            for (String key : section.getKeys(true)) {
                if (section.isConfigurationSection(key) || key.contains(".regrowth.")) continue;
                String path = root + "." + key;
                Object before = config.get(path), after = section.get(key);
                if (Objects.equals(before, after)) continue;
                changes.add(path + "  " + before + " → " + after);
                config.set(path, after);
            }
        }
        return changes;
    }
}
