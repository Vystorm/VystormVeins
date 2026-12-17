package at.esoren.vystormveins.command;

import at.esoren.vystormveins.Feature;
import at.esoren.vystormveins.RuntimeFixture;
import at.esoren.vystormveins.Settings;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.VeinsSettings;
import at.esoren.vystormveins.claims.MiningClaims;
import at.esoren.vystormveins.claims.internal.ReleasePrompt;
import at.esoren.vystormveins.generation.GenerationService;
import at.esoren.vystormveins.mining.DeepVeins;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;

/** Tests veins command behavior. Any thread. */
class VeinsCommandTest {
    @Test void worldChangeInvalidatesOnlyTheTravellingPlayersPreview() throws Exception {
        VeinsRuntime plugin = RuntimeFixture.create(CALLS_REAL_METHODS);
        var player = mock(org.bukkit.entity.Player.class);
        var id = java.util.UUID.randomUUID(); var other = java.util.UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        var previews = new java.util.HashMap<java.util.UUID,Object>(); previews.put(id, new Object()); previews.put(other, new Object());
        var field = GenerationService.class.getDeclaredField("previews"); field.setAccessible(true); field.set(plugin.generation, previews);
        plugin.changedWorld(new org.bukkit.event.player.PlayerChangedWorldEvent(player, mock(org.bukkit.World.class)));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Set.of(other), previews.keySet());
        verify(player, never()).getWorld();
    }

    @Test void cancelIsPlayerOnlyAndDoesNotAccessWorldState() {
        VeinsRuntime plugin=RuntimeFixture.create(CALLS_REAL_METHODS);
        CommandSender sender=mock(CommandSender.class);
        when(sender.hasPermission("vystormveins.admin")).thenReturn(true);
        YamlConfiguration config=new YamlConfiguration();
        config.set("messages.player-only","player only");
        doReturn(config).when(plugin.owner).getConfig();
        assertTrue(plugin.onCommand(sender,null,"vveins",new String[]{"cancel"}));
        verify(sender).sendMessage("[VystormVeins] player only");
        verify(plugin.owner,never()).getServer();
    }

    @Test void surplusApplyArgumentsShowUsageWithoutAccessingWorldState() {
        VeinsRuntime plugin=RuntimeFixture.create(CALLS_REAL_METHODS);
        CommandSender sender=mock(CommandSender.class);
        when(sender.hasPermission("vystormveins.admin")).thenReturn(true);
        YamlConfiguration config=new YamlConfiguration();
        config.set("messages.usage","usage");
        doReturn(config).when(plugin.owner).getConfig();

        assertTrue(plugin.onCommand(sender,null,"vveins",new String[]{"apply","typo"}));

        verify(sender).sendMessage("[VystormVeins] usage");
        verify(plugin.owner,never()).getServer();
    }

    @Test void consoleCompletesOnlyStatusAndReload() {
        var sender = mock(CommandSender.class);
        when(sender.hasPermission("vystormveins.admin")).thenReturn(true);
        assertEquals(java.util.List.of("status", "reload"), plugin(new YamlConfiguration())
                .onTabComplete(sender, null, "vveins", new String[]{""}));
    }

    @Test void claimAliasDispatchAndCompletionAreIndependentOfAdminPermission() {
        var plugin = RuntimeFixture.create(CALLS_REAL_METHODS);
        var player = mock(org.bukkit.entity.Player.class);
        var command = mock(org.bukkit.command.Command.class);
        when(command.getName()).thenReturn("veinclaim");
        when(player.hasPermission("vystormveins.claim")).thenReturn(true);
        doNothing().when(plugin).claimCommand(eq(player), anyBoolean());
        doNothing().when(plugin).say(eq(player), anyString(), any(Object[].class));

        plugin.onCommand(player, command, "schuerfrecht", new String[]{});
        plugin.onCommand(player, command, "schuerfrecht", new String[]{"RELEASE"});
        plugin.onCommand(player, command, "schuerfrecht", new String[]{"reload"});
        verify(plugin).claimCommand(player, false);
        verify(plugin).claimCommand(player, true);
        verify(plugin).say(player, "command-usage", "/schuerfrecht [release]");
        verify(plugin, never()).reloadCommand(any());
        assertEquals(java.util.List.of("release"), plugin.onTabComplete(player, command, "schuerfrecht", new String[]{"re"}));
        assertTrue(plugin.onTabComplete(player, command, "schuerfrecht", new String[]{"release", ""}).isEmpty());
    }

    @Test void surplusMapAndJournalArgumentsShowTheEnteredAlias() {
        var config = new YamlConfiguration();
        config.set("messages.command-usage", "Usage: {0}");
        var plugin = plugin(config);
        var sender = mock(CommandSender.class);
        var command = mock(org.bukkit.command.Command.class);
        for (String name : java.util.List.of("veinjournal", "veinmap")) {
            when(command.getName()).thenReturn(name);
            String label = name.equals("veinmap") ? "erzkarte" : name;
            plugin.onCommand(sender, command, label, new String[]{"typo"});
            verify(sender).sendMessage("[VystormVeins] Usage: /" + label);
        }
        verify(plugin, never()).veinMap(any());
        verify(plugin, never()).journal(any());
    }

    @Test void claimConfirmationRequiresTheSameDisplayedClaimWithinFifteenSeconds() throws Exception {
        var plugin = plugin(new YamlConfiguration());
        var id = java.util.UUID.randomUUID();
        var player = admin(id);
        when(player.hasPermission("vystormveins.claim")).thenReturn(true);
        var claims = new MiningClaims();
        var world = java.util.UUID.randomUUID();
        var first = claims.claim(id, "miner", world, "iron", java.util.List.of(1L), 0, Long.MAX_VALUE).claim();
        var field = VeinsRuntime.class.getDeclaredField("claims");
        field.setAccessible(true);
        field.set(plugin, claims);
        doReturn("Iron").when(plugin).oreName(player, "iron");
        plugin.claimCommand(player, true);
        assertSame(first, plugin.claimOf(id).orElseThrow());
        var second = claims.claim(id, "miner", world, "iron", java.util.List.of(1L), 0, Long.MAX_VALUE).claim();
        plugin.claimCommand(player, true);
        assertSame(second, plugin.claimOf(id).orElseThrow());
        assertFalse(ReleasePrompt.arm(second, 100).matches(second, 15100));
        plugin.releaseClaim(player, first);
        assertSame(second, plugin.claimOf(id).orElseThrow());
        plugin.claimCommand(player, true);
        assertTrue(plugin.claimOf(id).isEmpty());
    }

    @Test void previewButtonsCanOnlyFinishTheirOwnPendingPreview() throws Exception {
        var plugin = plugin(new YamlConfiguration());
        var id = java.util.UUID.randomUUID();
        var player = admin(id);
        var current = new GenerationService.Preview(id, 4, 9, null, Long.MAX_VALUE);
        var stale = new GenerationService.Preview(id, 4, 9, null, Long.MAX_VALUE);
        previews(plugin, new java.util.HashMap<>(java.util.Map.of(id, current)));
        doNothing().when(plugin).apply(player);
        doNothing().when(plugin).cancel(player);
        plugin.finishPreview(player, stale, true);
        plugin.finishPreview(player, stale, false);
        verify(plugin, never()).apply(player);
        verify(plugin, never()).cancel(player);
        plugin.finishPreview(player, current, true);
        plugin.finishPreview(player, current, false);
        verify(plugin).apply(player);
        verify(plugin).cancel(player);
    }

    @Test void disabledPreviewOrGenerationHidesChunkActionsFromAdminUsageAndCompletion() throws Exception {
        var config = new YamlConfiguration();
        config.set("messages.usage", "/{0} {1}");
        var plugin = plugin(config);
        var player = admin(java.util.UUID.randomUUID());
        for (Feature disabled : java.util.List.of(Feature.GENERATION, Feature.CHUNK_PREVIEW)) {
            var field = VeinsSettings.class.getDeclaredField("switches");
            field.setAccessible(true);
            field.set(plugin.config, Feature.Switches.without(disabled));
            assertEquals(java.util.List.of("status", "reload"), plugin.onTabComplete(player, null, "vveins", new String[]{""}));
            plugin.onCommand(player, null, "vveins", new String[]{"typo"});
        }
        verify(player, times(2)).sendMessage("[VystormVeins] /vveins status | reload");
    }

    private static VeinsRuntime plugin(YamlConfiguration config) {
        VeinsRuntime plugin=RuntimeFixture.create(CALLS_REAL_METHODS);
        doReturn(config).when(plugin.owner).getConfig();
        return plugin;
    }

    private static org.bukkit.entity.Player admin(java.util.UUID id) {
        var player=mock(org.bukkit.entity.Player.class);
        when(player.hasPermission("vystormveins.admin")).thenReturn(true);
        when(player.getUniqueId()).thenReturn(id);
        return player;
    }

    private static void previews(VeinsRuntime plugin, java.util.Map<java.util.UUID,Object> previews) throws Exception {
        var field=GenerationService.class.getDeclaredField("previews"); field.setAccessible(true); field.set(plugin.generation,previews);
    }

    @Test void invalidReloadKeepsPreviousSettingsAndShowsTheReason(@org.junit.jupiter.api.io.TempDir java.nio.file.Path folder) throws Exception {
        java.nio.file.Files.writeString(folder.resolve("config.yml"),"worlds: [world]\n");
        YamlConfiguration config=new YamlConfiguration();
        config.set("messages.reload-failed","rejected: {0}");
        VeinsRuntime plugin=plugin(config);
        doReturn(folder.toFile()).when(plugin.owner).getDataFolder();
        doReturn(java.util.logging.Logger.getAnonymousLogger()).when(plugin.owner).getLogger();
        Settings previous=new Settings(java.util.Set.of("world"),java.util.Set.of(),java.util.List.of());
        var field=VeinsSettings.class.getDeclaredField("settings"); field.setAccessible(true); field.set(plugin.config,previous);
        CommandSender sender=mock(CommandSender.class);
        when(sender.hasPermission("vystormveins.admin")).thenReturn(true);

        assertTrue(plugin.onCommand(sender,null,"vveins",new String[]{"reload"}));

        verify(sender).sendMessage("[VystormVeins] rejected: deposits missing");
        assertSame(previous,field.get(plugin.config));
        verify(plugin.owner,never()).reloadConfig();
    }

    @Test void reloadReasonIsOneShortLine() {
        assertEquals("first line",VeinsSettings.reason(new IllegalArgumentException("  first line \n second line")));
        assertEquals("NullPointerException",VeinsSettings.reason(new NullPointerException()));
        assertEquals(160,VeinsSettings.reason(new IllegalStateException("x".repeat(500))).length());
    }

    @Test void cancelWithoutPendingPreviewSaysSo() throws Exception {
        YamlConfiguration config=new YamlConfiguration();
        config.set("messages.no-preview","none");
        config.set("messages.cancelled","cancelled");
        VeinsRuntime plugin=plugin(config);
        var id=java.util.UUID.randomUUID(); var player=admin(id);
        var pending=new java.util.HashMap<java.util.UUID,Object>(); previews(plugin,pending);

        plugin.onCommand(player,null,"vveins",new String[]{"cancel"});
        verify(player).sendMessage("[VystormVeins] none");

        pending.put(id,new Object());
        plugin.onCommand(player,null,"vveins",new String[]{"cancel"});
        verify(player).sendMessage("[VystormVeins] cancelled");
        assertTrue(pending.isEmpty());
    }

    @Test void expiredPreviewIsReportedWithoutTouchingTheWorld() throws Exception {
        YamlConfiguration config=new YamlConfiguration();
        config.set("messages.preview-expired","expired");
        VeinsRuntime plugin=plugin(config);
        var id=java.util.UUID.randomUUID(); var player=admin(id);
        Class<?> type=Class.forName("at.esoren.vystormveins.generation.GenerationService$Preview");
        var constructor=type.getDeclaredConstructor(java.util.UUID.class,int.class,int.class,Settings.class,long.class);
        constructor.setAccessible(true);
        var pending=new java.util.HashMap<java.util.UUID,Object>();
        pending.put(id,constructor.newInstance(java.util.UUID.randomUUID(),0,0,null,System.nanoTime()-1));
        previews(plugin,pending);

        assertTrue(plugin.onCommand(player,null,"vveins",new String[]{"apply"}));

        verify(player).sendMessage("[VystormVeins] expired");
        verify(player,never()).getWorld();
        assertTrue(pending.isEmpty());
    }

    @Test void statusReportsClampedClaimSettings() {
        YamlConfiguration config=new YamlConfiguration();
        VeinsRuntime plugin=plugin(config);
        assertEquals(20, plugin.claimMinutes());
        assertEquals(128, plugin.claimMaxBlocks());
        config.set("claims.minutes", 9999); config.set("claims.max-blocks", 0);
        assertEquals(240, plugin.claimMinutes());
        assertEquals(1, plugin.claimMaxBlocks());
        DeepVeins.Options deep = DeepVeins.Options.read(config);
        assertTrue(deep.enabled());
        assertEquals(3, deep.players());
        assertEquals(12, deep.radius());
        assertEquals(-40, deep.maxY());
    }
}
