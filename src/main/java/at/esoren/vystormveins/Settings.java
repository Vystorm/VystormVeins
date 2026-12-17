package at.esoren.vystormveins;

import at.esoren.vystormveins.generation.NaturalReplacement;
import at.esoren.vystormveins.mining.DeepVeins;

import at.esoren.vystormveins.engine.VeinRule;
import java.util.*;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.configuration.ConfigurationSection;

/** Validated configuration snapshot; swaps happen only after complete validation. Server thread only. */
public record Settings(Set<String> worlds, Set<String> replaceNatural, List<VeinRule> rules) {
    public Settings { worlds = Set.copyOf(worlds); replaceNatural = Set.copyOf(replaceNatural); rules = List.copyOf(rules); }
    /** Compatibility constructor for callers predating per-ore replacement. */
    public Settings(Set<String> worlds, boolean replaceVanilla, List<VeinRule> rules) {
        this(worlds, replaceVanilla ? NaturalReplacement.legacyAll() : Set.of(), rules);
    }
    public boolean replaceVanilla() { return !replaceNatural.isEmpty(); }
    public static Settings read(ConfigurationSection config) {
        List<VeinRule> rules = new ArrayList<>();
        ConfigurationSection section = Objects.requireNonNull(config.getConfigurationSection("deposits"), "deposits missing");
        if (section.getKeys(false).size() > 32) throw new IllegalArgumentException("Maximum 32 deposits");
        for (String id : section.getKeys(false)) {
            try { rules.add(readRule(section, id)); }
            catch (RuntimeException invalid) { throw new IllegalArgumentException("deposits." + id + ": " + invalid.getMessage(), invalid); }
        }
        try { DeepVeins.addRule(config, rules, Settings::material); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("deep-veins.vein: " + invalid.getMessage(), invalid); }
        return new Settings(new HashSet<>(config.getStringList("worlds")), NaturalReplacement.read(config), rules);
    }
    private static VeinRule readRule(ConfigurationSection section, String id) {
        ConfigurationSection s = Objects.requireNonNull(section.getConfigurationSection(id), "expected a deposit section");
        String ore = material(s.getString("ore", ""));
        String deep = s.contains("deep-ore") ? material(s.getString("deep-ore", "")) : null;
        Set<String> hosts = new HashSet<>();
        for (String value : s.getStringList("hosts")) hosts.add(material(value));
        if (hosts.isEmpty()) throw new IllegalArgumentException(id + ": hosts must not be empty");
        Set<String> biomes = new HashSet<>();
        for (String value : s.getStringList("biomes")) {
            NamespacedKey key = NamespacedKey.fromString(value);
            if (key == null || Registry.BIOME.get(key) == null) throw new IllegalArgumentException("Unknown biome " + value);
            biomes.add(key.toString());
        }
        return new VeinRule(id, ore, deep, hosts, biomes, s.getInt("min-y", -64), s.getInt("max-y", 192),
                s.getInt("attempts", 3), s.getInt("size", 32), s.getDouble("chance", 1));
    }

    /** Internal, not API. */
    public static void warnRanges(ConfigurationSection config, java.util.function.Consumer<String> warn) {
        range(config, "claims.minutes", 1, 240, warn);
        range(config, "claims.max-blocks", 1, 512, warn);
        range(config, "deep-veins.players", 1, 16, warn);
        range(config, "deep-veins.radius", 2, 48, warn);
        range(config, "deep-veins.xp-per-block", 0, 1000, warn);
        range(config, "ore-map.depth", 1, 32, warn);
        range(config, "ore-map.cooldown-seconds", 0, 3600, warn);
        range(config, "prospecting.radius", 2, 16, warn);
        range(config, "prospecting.cooldown-seconds", 0, 3600, warn);
        range(config, "prospecting.max-lines", 1, 11, warn);
        range(config, "vein-mining.max-blocks", 1, 128, warn);
        range(config, "regrowth.max-tracked-blocks", 100, 1000000, warn);
        range(config, "regrowth.interval-seconds", 1, 86400, warn);
        var deposits = config.getConfigurationSection("deposits");
        if (deposits != null) for (String id : deposits.getKeys(false)) {
            String prefix = "deposits." + id + ".regrowth.";
            range(config, prefix + "interval-seconds", 1, 86400, warn);
            if (config.contains(prefix + "enabled")) warn.accept(prefix + "enabled = " + config.getBoolean(prefix + "enabled")
                    + " (master " + config.getBoolean("regrowth.master", true) + ")");
        }
    }

    private static void range(ConfigurationSection config, String path, int min, int max,
                              java.util.function.Consumer<String> warn) {
        if (!config.contains(path)) return;
        long value = config.getLong(path);
        if (value < min || value > max) warn.accept(path + " = " + value + " is outside " + min + ".." + max
                + "; effective value " + Math.clamp(value, min, max));
    }

    private static String material(String name) {
        Material material = Material.matchMaterial(name);
        if (material == null || !material.isBlock() || material.isAir()) throw new IllegalArgumentException("Invalid block " + name);
        return material.getKey().toString();
    }
}
