package at.esoren.vystormveins;

import java.io.File;
import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;

/**
 * Fresh install without Vystorm Core 0.84.0 (1.26.0): Core normally writes the new config.yml with every gameplay
 * switch of setup.yml's {@code gameplay} section off and lets the admin choose in the setup. Veins also runs without
 * Core, so it does the same itself: every {@code config.yml} switch listed there is written {@code false} (and every
 * {@code inert} value set) right after {@code saveDefaultConfig()}. Existing configs are never touched.
 */
final class StandaloneSetup {
    private StandaloneSetup() {}

    /** The config.yml values a fresh install gets: declared switches false, inert targets set. Other files are left out. */
    static Map<String, Object> inertValues(Reader setupYml) throws IOException, InvalidConfigurationException {
        var setup = new YamlConfiguration();
        setup.load(setupYml);
        Map<String, Object> values = new LinkedHashMap<>();
        for (Map<?, ?> group : setup.getMapList("gameplay.groups")) {
            if (group.get("switches") instanceof List<?> switches)
                for (Object target : switches) {
                    String path = configPath(String.valueOf(target));
                    if (path != null) values.put(path, false);
                }
            if (group.get("inert") instanceof Map<?, ?> inert) putInert(inert, values);
        }
        var top = setup.getConfigurationSection("gameplay.inert");
        if (top != null) putInert(top.getValues(false), values);
        return values;
    }

    private static void putInert(Map<?, ?> inert, Map<String, Object> values) {
        for (var entry : inert.entrySet()) {
            String path = configPath(String.valueOf(entry.getKey()));
            if (path != null) values.put(path, entry.getValue());
        }
    }

    private static String configPath(String target) {
        int colon = target.indexOf(':');
        if (colon < 0) return target;
        return target.substring(0, colon).equals("config.yml") ? target.substring(colon + 1) : null;
    }

    /**
     * Writes the values into the freshly saved config file (comments kept); only keys the file already has.
     * @return the switches that were on and are now off
     */
    static List<String> apply(File config, Map<String, Object> values) throws IOException, InvalidConfigurationException {
        var yaml = new YamlConfiguration();
        yaml.load(config);
        List<String> switchedOff = new ArrayList<>();
        for (var entry : values.entrySet()) {
            if (!yaml.contains(entry.getKey(), true)) continue;
            Object before = yaml.get(entry.getKey());
            if (Boolean.TRUE.equals(before) && Boolean.FALSE.equals(entry.getValue())) switchedOff.add(entry.getKey());
            yaml.set(entry.getKey(), entry.getValue());
        }
        yaml.save(config);
        return switchedOff;
    }
}
