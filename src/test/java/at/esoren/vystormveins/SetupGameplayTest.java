package at.esoren.vystormveins;

import Vystorm.vystorm_core._uiMethods.settings.SetupDefinition;
import Vystorm.vystorm_core._uiMethods.settings.SetupDefinition.Target;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Fresh installs start with every gameplay switch off (Core 0.84.0 reads the "gameplay" section of setup.yml). */
class SetupGameplayTest {
    static final Path RESOURCES = Path.of("src/main/resources");
    static final List<String> LANGUAGES = List.of("en", "de", "fr", "it", "pt_br", "ru", "zh_cn");

    /** Everything that changes how the game plays. */
    static final List<String> GAMEPLAY = List.of(
            "generation.enabled", "deep-veins.enabled", "replace_natural.coal", "replace_natural.iron", "replace_natural.copper",
            "replace_natural.gold", "replace_natural.redstone", "replace_natural.lapis", "replace_natural.diamond",
            "replace_natural.emerald", "replace_natural.nether_gold", "replace_natural.nether_quartz",
            "replace_natural.ancient_debris", "vein-mining.enabled", "prospecting.enabled", "claims.enabled",
            "regrowth.master", "regrowth.enabled");

    /** Booleans that stay as shipped: menus, info, comfort and refinements of a gameplay switch. */
    static final List<String> NOT_GAMEPLAY = List.of(
            "regrowth.warning-sound", "claims.allow-party", "prospecting.sneak", "prospecting.particles", "vein-mining.sneak",
            "vein-mining.respect-regrowth", "vein-mining.protect-tool", "vein-mining.collect-drops", "ore-map.enabled",
            "mining-safety.enabled", "mining-safety.lava", "mining-safety.water", "mining-safety.falling-blocks",
            "chunk-preview.enabled", "mining-journal.enabled", "rankings.enabled", "tutorial.enabled");

    /** Without Core the plugin writes the same values itself (fresh install only). */
    @Test void standaloneInstallMatchesWhatCoreWrites(@org.junit.jupiter.api.io.TempDir Path folder) throws Exception {
        Path config = folder.resolve("config.yml");
        java.nio.file.Files.copy(RESOURCES.resolve("config.yml"), config);
        java.util.Map<String, Object> values;
        try (var reader = java.nio.file.Files.newBufferedReader(RESOURCES.resolve("setup.yml"))) {
            values = StandaloneSetup.inertValues(reader);
        }
        var core = gameplay().inertValues();
        assertEquals(core.size(), values.size());
        for (var e : core.entrySet()) assertEquals(e.getValue(), values.get(e.getKey().path()), e.getKey().path());
        var off = StandaloneSetup.apply(config.toFile(), values);
        assertTrue(off.contains("generation.enabled") && off.contains("vein-mining.enabled"), off.toString());
        var written = YamlConfiguration.loadConfiguration(config.toFile());
        for (String path : GAMEPLAY) assertFalse(written.getBoolean(path, true), path);
        assertTrue(written.getBoolean("ore-map.enabled"), "menus and info stay on");
        assertTrue(java.nio.file.Files.readString(config).contains("# The generation itself"), "comments kept");
    }

    static SetupDefinition.Gameplay gameplay() throws Exception {
        return SetupDefinition.fromResources(RESOURCES).gameplay();
    }

    @Test void declaresEveryGameplaySwitch() throws Exception {
        var gameplay = gameplay();
        assertFalse(gameplay.groups().isEmpty());
        for (String path : GAMEPLAY)
            assertTrue(gameplay.switches().contains(new Target("config.yml", path)), path);
        assertEquals(GAMEPLAY.size(), gameplay.switches().size(), "no switch outside the list");
    }

    @Test void freshInstallHasEverySwitchOff() throws Exception {
        var inert = gameplay().inertValues();
        for (String path : GAMEPLAY) assertEquals(false, inert.get(new Target("config.yml", path)), path);
    }

    @Test void everyBooleanOfTheShippedConfigIsDecided() {
        var config = YamlConfiguration.loadConfiguration(RESOURCES.resolve("config.yml").toFile());
        Set<String> decided = new HashSet<>(GAMEPLAY);
        decided.addAll(NOT_GAMEPLAY);
        for (String key : config.getKeys(true))
            if (config.isBoolean(key)) assertTrue(decided.contains(key), "new boolean, decide gameplay or not: " + key);
        for (String key : NOT_GAMEPLAY) assertTrue(config.isBoolean(key), "stale entry: " + key);
    }

    @Test void groupsAndPresetsAreComplete() throws Exception {
        var gameplay = gameplay();
        Set<String> ids = new HashSet<>();
        for (var group : gameplay.groups()) {
            assertTrue(ids.add(group.id()), group.id());
            for (String lang : LANGUAGES) {
                assertFalse(group.label().getOrDefault(lang, "").isBlank(), group.id() + " label " + lang);
                assertFalse(group.description().getOrDefault(lang, "").isBlank(), group.id() + " description " + lang);
            }
        }
        assertTrue(gameplay.groups().stream().anyMatch(SetupDefinition.Group::recommended));
        assertFalse(gameplay.presets().isEmpty());
        for (var preset : gameplay.presets()) {
            for (String lang : LANGUAGES) assertFalse(preset.label().getOrDefault(lang, "").isBlank(), preset.id() + " " + lang);
            for (String group : preset.groups()) assertTrue(ids.contains(group), preset.id() + " -> " + group);
        }
        assertEquals(Set.of("vein-mining", "prospecting", "claims"), Set.copyOf(gameplay.preset("mining").groups()));
    }
}
