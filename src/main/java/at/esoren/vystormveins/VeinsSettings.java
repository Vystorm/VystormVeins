package at.esoren.vystormveins;

import at.esoren.vystormveins.config.YamlCheck;
import at.esoren.vystormveins.generation.NaturalReplacement;
import at.esoren.vystormveins.language.Guides;
import at.esoren.vystormveins.mining.DeepVeins;
import at.esoren.vystormveins.mining.MiningSafety;
import at.esoren.vystormveins.mining.VeinMining;
import at.esoren.vystormveins.oremap.OreMap;
import at.esoren.vystormveins.prospecting.Prospecting;
import at.esoren.vystormveins.regrowth.Regrowth;

import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;

/** Loads and validates feature settings and prepares configuration-dependent guides on the server thread only. Internal, not API. */
public final class VeinsSettings {
    private final VeinsRuntime runtime;

    VeinsSettings(VeinsRuntime runtime) { this.runtime = runtime; }

    volatile Settings settings;
    /** Every feature switch as read from config.yml; null (= defaults) until then and in tests that mock the plugin. */
    volatile Feature.Switches switches;
    volatile Prospecting.Options prospecting = Prospecting.Options.DEFAULTS;
    volatile VeinMining.Options veinMining = VeinMining.Options.DEFAULTS;
    volatile OreMap.Options oreMap = OreMap.Options.DEFAULTS;
    volatile MiningSafety.Options miningSafety = MiningSafety.Options.DEFAULTS;
    boolean recovery;
    /** Why the last start or reload left the plugin off; /vveins reload names it while the plugin stays off. */
    String recoveryReason = "";

    boolean load() {
        try {
            var file = new java.io.File(runtime.owner.getDataFolder(), "config.yml");
            var config = new YamlConfiguration();
            config.load(file);
            var validated = readConfigFile(file, bundledConfig());
            Settings.read(validated);
            DeepVeins.Options.read(validated);
            // switches added since 1.22.0 come into an existing config.yml with their comments (Core's merge stays off)
            boolean added = Feature.addMissingKeys(config, bundledConfig());
            if (MiningSafety.migrate(config) | added) config.save(file);
            runtime.owner.reloadConfig();
            miningSafety = MiningSafety.Options.read(config);
        } catch (Exception invalid) {
            // the file is not changed; ore generation stays off rather than running with settings the admin did not write
            recoveryReason = reason(invalid);
            runtime.owner.getLogger().severe("config.yml could not be loaded (" + recoveryReason + "). The file was not changed; fix it and run /vveins reload.");
            recovery = true;
            return false;
        }
        try {
            settings = Settings.read(runtime.owner.getConfig());
        } catch (RuntimeException error) {
            recoveryReason = reason(error);
            runtime.owner.getLogger().severe("Invalid deposits: " + error.getMessage());
            recovery = true;
            return false;
        }
        recovery = false;
        runtime.ticks().now(() -> warnConfiguration(settings));
        Settings.warnRanges(runtime.owner.getConfig(), runtime.owner.getLogger()::warning);
        return true;
    }

    void readFeatures() {
        for (String preset : List.of("rare-large", "frequent-small", "mixed")) {
            String path = "presets/" + preset + ".yml";
            if (!new java.io.File(runtime.owner.getDataFolder(), path).exists()) runtime.owner.saveResource(path, false);
        }
        try {
            prospecting = Prospecting.Options.read(runtime.owner.getConfig());
        } catch (RuntimeException error) {
            prospecting = Prospecting.Options.INVALID;
            runtime.owner.getLogger().warning("Rod and ore map suspended until config reload: " + error.getMessage());
        }
        try {
            veinMining = VeinMining.Options.read(runtime.owner.getConfig());
        } catch (RuntimeException error) {
            runtime.owner.getLogger().warning("Invalid vein-mining settings, vein mining stays off: " + error.getMessage());
        }
        oreMap = OreMap.Options.read(runtime.owner.getConfig());
        if (prospecting == Prospecting.Options.INVALID) oreMap = new OreMap.Options(false, oreMap.depth(), oreMap.cooldownMillis());
        switches = Feature.Switches.read(runtime.owner.getConfig());
    }

    void warnConfiguration(Settings snapshot) {
        var worlds = runtime.owner.getServer().getWorlds().stream().map(World::getName).toList();
        if (!worlds.isEmpty() && java.util.Collections.disjoint(worlds, snapshot.worlds()))
            runtime.owner.getLogger().warning("No configured generation world is loaded. Available worlds: " + worlds);
        Set<String> replacements = new TreeSet<>();
        for (String material : snapshot.replaceNatural()) replacements.add(Prospecting.family(material, Set.of(material)));
        Set<String> withoutRule = new TreeSet<>(NaturalReplacement.familyNames());
        Set<String> generatedFamilies = new HashSet<>();
        for (var rule : snapshot.rules()) {
            generatedFamilies.add(Prospecting.family(rule.ore(), Set.of(rule.ore())));
            if (rule.deepOre() != null) generatedFamilies.add(Prospecting.family(rule.deepOre(), Set.of(rule.deepOre())));
        }
        withoutRule.removeAll(generatedFamilies);
        replacements.removeAll(generatedFamilies);
        withoutRule.removeAll(replacements);
        if (!withoutRule.isEmpty()) runtime.owner.getLogger().info("Enabling vanilla replacement for these ore families would remove them without a matching deposit: " + withoutRule);
        if (!replacements.isEmpty()) runtime.owner.getLogger().warning("Vanilla ores removed without a matching deposit: " + replacements);
    }

    /** The config.yml in the jar (defaults and their comments). */
    YamlConfiguration bundledConfig() {
        YamlConfiguration defaults = new YamlConfiguration();
        try (var in = runtime.owner.getResource("config.yml")) {
            if (in != null) defaults.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception unreadable) {
            runtime.owner.getLogger().warning("Bundled config.yml unreadable: " + unreadable);
        }
        return defaults;
    }

    public java.io.InputStream getResource(String name) {
        var original = runtime.owner.bundledResource(name);
        if (original == null) return null;
        if (name.equals("setup.yml") && runtime.owner.getServer() != null) {
            var worlds = runtime.owner.getServer().getWorlds().stream().map(World::getName).toList();
            // Core asks for setup.yml before it writes a fresh config.yml (Core 0.84.0: gameplay features off): read the file as it
            // is now instead of runtime.owner.getConfig(), which would cache the jar defaults (1.26.0).
            var file = new java.io.File(runtime.owner.getDataFolder(), "config.yml");
            List<String> configured = (file.isFile() ? YamlConfiguration.loadConfiguration(file) : bundledConfig()).getStringList("worlds");
            return worlds.isEmpty() ? original : Guides.setup(original, worlds, configured);
        }
        if (settings == null || !name.matches("tutorial(?:_[a-z_]+)?\\.yml")) return original;
        String locale = name.equals("tutorial.yml") ? "en" : name.substring(9, name.length() - 4);
        try (var language = runtime.owner.bundledResource("lang/" + locale + ".yml")) {
            if (language == null) return original;
            var words = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(language, java.nio.charset.StandardCharsets.UTF_8));
            return Guides.tutorial(original, words, prospecting, veinMining, oreMap.enabled(), runtime.on(Feature.JOURNAL));
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    void status(CommandSender sender) {
        runtime.guarded(sender, () -> {
            runtime.say(sender, "status", settings.worlds(), settings.rules().size(), runtime.generation.generated(), runtime.generation.placed());
            Regrowth tracker = runtime.regrowth();
            if (tracker == null || !tracker.enabled()) runtime.say(sender, "status-regrowth-off");
            else {
                int[] veins = tracker.counts();
                runtime.say(sender, "status-regrowth", veins[0], veins[1], veins[2], tracker.maxCells());
            }
            runtime.say(sender, prospecting.enabled() ? "status-prospecting" : "status-prospecting-off",
                    prospecting.item().getKey().getKey(), prospecting.radius());
            if (prospecting.enabled() && !prospecting.hidden().isEmpty())
                runtime.say(sender, "status-prospecting-hidden", String.join(", ", prospecting.hidden().stream()
                        .map(family -> runtime.oreName(sender, family)).sorted().toList()));
            if (veinMining.enabled()) runtime.say(sender, "status-veinmine", veinMining.maxBlocks(),
                    runtime.word(sender, veinMining.sneak() ? "status-sneak" : "status-no-sneak"));
            else runtime.say(sender, "status-veinmine-off");
            runtime.say(sender, miningSafety.enabled() ? "status-safety-on" : "status-safety-off");
            if (!oreMap.enabled()) runtime.say(sender, "status-map-off");
            else if (runtime.oreMapMenu() == null) runtime.say(sender, "status-map-no-core");
            else runtime.say(sender, "status-map", oreMap.depth());
            if (runtime.claimsEnabled()) runtime.say(sender, "status-claims", runtime.claimMinutes(), runtime.claimMaxBlocks());
            else runtime.say(sender, "status-claims-off");
            DeepVeins.Options deep = runtime.deepOptions();
            if (deepVeinsActive(deep, settings)) runtime.say(sender, "status-deep", deep.players(), deep.radius(), deep.maxY());
            else runtime.say(sender, "status-deep-off");
        });
    }
    boolean reload(CommandSender sender) {
        Settings validated;
        Prospecting.Options nextProspecting;
        VeinMining.Options nextVeinMining;
        OreMap.Options nextOreMap;
        MiningSafety.Options nextSafety;
        Feature.Switches nextSwitches;
        try {
            YamlConfiguration next = readConfigFile(new java.io.File(runtime.owner.getDataFolder(), "config.yml"), bundledConfig());
            validated = Settings.read(next);
            DeepVeins.Options.read(next);
            nextProspecting = Prospecting.Options.read(next);
            nextVeinMining = VeinMining.Options.read(next);
            nextOreMap = OreMap.Options.read(next);
            nextSafety = MiningSafety.Options.read(next);
            nextSwitches = Feature.Switches.read(next);
            Settings.warnRanges(next, runtime.owner.getLogger()::warning);
            warnConfiguration(validated);
        } catch (Exception invalid) {
            runtime.owner.getLogger().severe("config.yml not reloaded (the file was not changed), previous settings stay active: " + reason(invalid));
            runtime.say(sender, "reload-failed", reason(invalid));
            return false;
        }
        settings = validated;
        prospecting = nextProspecting;
        veinMining = nextVeinMining;
        oreMap = nextOreMap;
        miningSafety = nextSafety;
        switches = nextSwitches;
        return true;
    }

    /**
     * config.yml as /vveins reload reads it, the same way the start reads {@link VeinsPlugin#getConfig()}: Bukkit gives that one
     * the jar's config.yml as defaults, so a config without a {@code deep-veins} section (from before 1.18.0) generates
     * deep veins with the jar's values. Only that section falls back here: a missing {@code deposits} section is still
     * rejected, and a missing {@code vein-mining} or {@code ore-map} section still means off (their switches are read
     * with an explicit default, which Bukkit takes before the defaults section, at start as on reload).
     * Internal, not API.
     */
    public static YamlConfiguration readConfigFile(java.io.File file, YamlConfiguration bundled) throws Exception {
        YamlConfiguration next = new YamlConfiguration();
        next.load(file);
        YamlConfiguration defaults = new YamlConfiguration();
        org.bukkit.configuration.ConfigurationSection deep = bundled.getConfigurationSection("deep-veins");
        if (deep != null) for (String key : deep.getKeys(true))
            if (!deep.isConfigurationSection(key)) defaults.set("deep-veins." + key, deep.get(key));
        next.setDefaults(defaults);
        return next;
    }

    /** /vveins status says "on" only while the deep-vein generation rule really is in the active settings. Internal, not API. */
    public static boolean deepVeinsActive(DeepVeins.Options deep, Settings settings) {
        return deep != null && deep.enabled() && settings != null
                && settings.rules().stream().anyMatch(rule -> rule.id().equals(DeepVeins.DEPOSIT));
    }

    /** Short, single-line reason for a rejected reload, safe to show in chat. Internal, not API. */
    public static String reason(Throwable failure) {
        // a YAML error: line and column of the problem (SnakeYAML's first line names only what it was parsing)
        if (failure instanceof org.bukkit.configuration.InvalidConfigurationException) return YamlCheck.describe(failure);
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return failure.getClass().getSimpleName();
        String line = message.strip().lines().findFirst().orElse(message).strip();
        return line.length() > 160 ? line.substring(0, 157) + "..." : line;
    }
}
