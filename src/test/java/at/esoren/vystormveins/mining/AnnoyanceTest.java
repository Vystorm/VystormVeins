package at.esoren.vystormveins.mining;

import at.esoren.vystormveins.RuntimeFixture;
import at.esoren.vystormveins.Settings;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.command.DensityPreset;
import at.esoren.vystormveins.generation.CoreOrigins;
import at.esoren.vystormveins.generation.Generation;
import at.esoren.vystormveins.core.Fired;
import at.esoren.vystormveins.journal.MiningJournalTest;
import at.esoren.vystormveins.journal.storage.MinedTotals;
import at.esoren.vystormveins.language.Guides;
import at.esoren.vystormveins.language.VeinsTexts;
import at.esoren.vystormveins.oremap.OreMap;
import at.esoren.vystormveins.oremap.menu.OreMapMenu;
import at.esoren.vystormveins.prospecting.Prospecting;
import at.esoren.vystormveins.regrowth.Regrowth;

import java.util.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/** Tests annoyance behavior. Any thread. */
class AnnoyanceTest {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void initiatingStrikeProtectsBothSeedsAndTools(boolean seed) {
        var plugin = RuntimeFixture.create();
        var player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(java.util.UUID.nameUUIDFromBytes("Annoyance".getBytes()));
        var block = mock(Block.class);
        var inventory = mock(PlayerInventory.class);
        var tool = mock(ItemStack.class);
        var saved = MiningJournalTest.data(new HashMap<>());
        when(player.getPersistentDataContainer()).thenReturn(saved);
        when(player.getInventory()).thenReturn(inventory);
        when(player.isSneaking()).thenReturn(true);
        when(player.getGameMode()).thenReturn(org.bukkit.GameMode.SURVIVAL);
        when(player.hasPermission("vystormveins.veinmine")).thenReturn(true);
        when(inventory.getItemInMainHand()).thenReturn(tool);
        when(block.isPreferredTool(tool)).thenReturn(true);
        when(block.getType()).thenReturn(Material.IRON_ORE);
        when(plugin.veinMining()).thenReturn(new VeinMining.Options(true, true, 32, true, true, Set.of(), true));
        var regrowth = mock(Regrowth.class);
        when(plugin.regrowth()).thenReturn(regrowth);
        when(regrowth.lastSeed(block)).thenReturn(seed);
        var damage = mock(org.bukkit.inventory.meta.Damageable.class);
        when(tool.getItemMeta()).thenReturn(damage);
        when(damage.hasMaxDamage()).thenReturn(true);
        when(damage.getMaxDamage()).thenReturn(10);
        when(damage.getDamage()).thenReturn(9);
        var event = new BlockBreakEvent(block, player);
        Fired.withCore(plugin.owner, new VeinMiner(plugin)::handleGuard).fire(event);
        assertTrue(event.isCancelled());
        verify(plugin).say(player, "guard-override");
    }

    @Test void givenBundledLocales_whenSendingChat_thenPrefixKeepsColourAndTrailingSpace() {
        var plugin = mock(org.bukkit.plugin.java.JavaPlugin.class);
        when(plugin.getResource(anyString())).thenAnswer(i -> getClass().getResourceAsStream("/" + i.getArgument(0)));
        var texts = VeinsTexts.bundledOnly(plugin);
        for (String locale : List.of("en", "de", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el")) {
            var player = mock(Player.class);
            when(player.getLocale()).thenReturn(locale);
            texts.say(player, "test-message");
            verify(player).sendMessage("\u00a78[VystormVeins] test-message");
        }
    }

    @Test void standaloneLocalesKeepOverridesAndEnglishFallback() {
        var plugin = mock(org.bukkit.plugin.java.JavaPlugin.class);
        var cfg = new YamlConfiguration();
        when(plugin.getConfig()).thenReturn(cfg);
        when(plugin.getResource(anyString())).thenAnswer(i -> getClass().getResourceAsStream("/" + i.getArgument(0)));
        var player = mock(Player.class);
        var texts = new VeinsTexts(plugin, null);
        when(player.getLocale()).thenReturn("fr_FR", "xx_XX");
        assertEquals("Quartz du Nether", texts.word(player, "ore-names.nether_quartz"));
        assertEquals("Nether Quartz", texts.word(player, "ore-names.nether_quartz"));
        cfg.set("ore-names.nether_quartz", "Crystal");
        assertEquals("Crystal", texts.word(player, "ore-names.nether_quartz"));
    }

    @Test void feedbackDefaultsCanBeChangedIndependentlyAndSurviveAPlayerReload() {
        var saved = new HashMap<org.bukkit.NamespacedKey,Object>();
        var first = mock(Player.class);
        var later = mock(Player.class);
        var data = MiningJournalTest.data(saved);
        when(first.getPersistentDataContainer()).thenReturn(data);
        when(later.getPersistentDataContainer()).thenReturn(data);
        assertTrue(VeinsRuntime.feedback(first, "sound"));
        assertTrue(VeinsRuntime.feedback(first, "trail"));
        assertFalse(VeinsRuntime.feedback(first, "details"));
        var plugin = RuntimeFixture.create(CALLS_REAL_METHODS);
        plugin.setFeedback(first, "sound", false);
        assertFalse(VeinsRuntime.feedback(later, "sound"));
        assertTrue(VeinsRuntime.feedback(later, "trail"));
        assertTrue(VeinsRuntime.feedback(later, "rewards"));
    }

    @Test void mapCurrentChunkFollowsThePlayerAcrossNegativeCoordinates() {
        Player player = mock(Player.class);
        when(player.getLocation()).thenReturn(new org.bukkit.Location(null, 0, 0, 0),
                new org.bukkit.Location(null, -1, 0, -17));
        var target = new OreMap.Tile(-1, -2, true, Map.of());
        assertFalse(OreMapMenu.here(player, target));
        assertTrue(OreMapMenu.here(player, target));
    }

    @Test void newlyPopulatedChunksRememberOnlyGeneratedDeepCores() {
        var world = mock(World.class);
        UUID id = UUID.randomUUID();
        when(world.getUID()).thenReturn(id);
        var chunk = mock(org.bukkit.Chunk.class);
        when(chunk.getWorld()).thenReturn(world);
        var data = MiningJournalTest.data(new HashMap<>());
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        var block = mock(Block.class);
        when(block.getChunk()).thenReturn(chunk);
        assertTrue(CoreOrigins.eligible(block), "legacy chunks retain the released team rule");
        var origins = new CoreOrigins();
        origins.generated(id, 0, 0, List.of(new Generation.OreCell(1, -50, 2, "minecraft:ancient_debris", "deep-vein")));
        origins.populated(chunk);
        assertFalse(CoreOrigins.eligible(block));
        when(block.getX()).thenReturn(1);
        when(block.getY()).thenReturn(-50);
        when(block.getZ()).thenReturn(2);
        assertTrue(CoreOrigins.eligible(block));
        CoreOrigins.forget(block);
        assertFalse(CoreOrigins.eligible(block));
    }

    @Test void tutorialUsesConfiguredItemAndMiningLimit() throws Exception {
        var words = YamlConfiguration.loadConfiguration(new java.io.File("src/main/resources/lang/en.yml"));
        var rod = new Prospecting.Options(true, Material.STICK, false, 8, 0, false, 1, Set.of());
        var mining = new VeinMining.Options(true, false, 7, true, true, Set.of(), false);
        try (var stream = Guides.tutorial(getClass().getResourceAsStream("/tutorial_en.yml"), words, rod, mining, false, false)) {
            var guide = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(stream));
            var pages = guide.getMapList("pages");
            assertEquals(2, pages.size());
            assertTrue(pages.get(0).get("text").toString().contains("STICK"));
            assertFalse(pages.get(0).get("text").toString().contains("Sneak"));
            assertTrue(pages.get(1).get("text").toString().contains("7"));
        }
    }

    @Test void densityOverlayPreservesWorldsAndIndependentOverrides() {
        var current = new YamlConfiguration();
        var preset = new YamlConfiguration();
        current.set("worlds", List.of("build"));
        current.set("deposits.iron.regrowth.enabled", false);
        preset.set("worlds", List.of("world"));
        preset.set("prospecting.enabled", false);
        preset.set("deposits.iron.size", 24);
        preset.set("replace_natural.iron", true);
        assertEquals(2, DensityPreset.overlay(current, preset).size());
        assertEquals(List.of("build"), current.getStringList("worlds"));
        assertTrue(current.isBoolean("deposits.iron.regrowth.enabled"));
        assertFalse(current.contains("prospecting"));
        assertTrue(DensityPreset.overlay(current, preset).isEmpty());
    }

    @Test void optInRebalanceRecordsAcceptanceOnlyOnce() {
        var config = new YamlConfiguration();
        config.set("deep-veins.vein.size", 48);
        config.set("deep-veins.vein.chance", 0.02);
        assertFalse(DensityPreset.rebalance(config).isEmpty());
        config.set("deep-veins.vein.size", 48);
        config.set("deep-veins.vein.chance", 0.02);
        assertTrue(DensityPreset.rebalance(config).isEmpty());
        assertEquals(48, config.getInt("deep-veins.vein.size"));
    }

    @Test void correctedRankingCanGoDownWithoutChangingNormalMonotonicUpdates() {
        var totals = new MinedTotals(state -> {});
        UUID player = UUID.randomUUID();
        totals.update(player, "Miner", 64);
        totals.update(player, "Miner", 4);
        assertEquals(64, totals.mined(player));
        totals.reconcile(player, "Miner", 4);
        assertEquals(4, totals.top(1).getFirst().mined());
    }

    @Test void invalidHiddenListAndCoreEntryIdentifyTheFailingSetting() {
        var config = new YamlConfiguration();
        config.set("prospecting.hidden-ores", "ancient_debris");
        assertTrue(assertThrows(IllegalArgumentException.class, () -> Prospecting.Options.read(config))
                .getMessage().contains("prospecting.hidden-ores"));
        config.set("deep-veins.core-blocks", List.of("missing-material"));
        assertTrue(assertThrows(IllegalArgumentException.class, () -> DeepVeins.Options.read(config))
                .getMessage().contains("deep-veins.core-blocks: unknown core block missing-material"));
    }

    @Test void adjustedSettingsNameThePathAndEffectiveValue() {
        var config = new YamlConfiguration();
        config.set("deep-veins.players", 333);
        var warnings = new ArrayList<String>();
        Settings.warnRanges(config, warnings::add);
        assertEquals(1, warnings.size());
        assertTrue(warnings.getFirst().contains("deep-veins.players = 333"));
        assertTrue(warnings.getFirst().endsWith("16"));
    }

    @Test void setupOffersDetectedWorldWithoutChangingExistingDefault() throws Exception {
        try (var stream = Guides.setup(getClass().getResourceAsStream("/setup.yml"), List.of("custom"), List.of("existing"))) {
            String source = new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            var config = YamlConfiguration.loadConfiguration(new java.io.File("src/main/resources/config.yml"));
            var definition = Vystorm.vystorm_core._uiMethods.settings.SetupDefinition.parse(source, target -> config.get(target.path()), secret -> false);
            assertEquals(List.of("existing"), definition.recommended().get(
                    new Vystorm.vystorm_core._uiMethods.settings.SetupDefinition.Target("config.yml", "worlds")));
            var json = com.google.gson.JsonParser.parseString(source).getAsJsonObject();
            var items = json.getAsJsonArray("questions");
            var question = items.get(items.size()-1).getAsJsonObject();
            assertEquals("keep", question.get("recommended").getAsString());
            var selected = question.getAsJsonArray("options").get(1).getAsJsonObject().getAsJsonObject("set");
            assertEquals("custom", selected.getAsJsonArray("config.yml:worlds").get(0).getAsString());
        }
    }
}
