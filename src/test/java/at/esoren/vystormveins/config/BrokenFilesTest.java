package at.esoren.vystormveins.config;

import at.esoren.vystormveins.RuntimeFixture;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.VeinsSettings;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A config.yml with a YAML error is never saved over; /vveins reload names line and column and keeps the settings. Any thread. */
class BrokenFilesTest {
    static final String BROKEN = "deposits:\n  copper:\n    size: 8\n broken here\nworlds:\n  - world\n";

    @TempDir Path folder;
    final List<LogRecord> logged = new ArrayList<>();

    @Test void givenBrokenConfig_whenReloaded_thenTheFileStaysAndTheAnswerNamesLineAndColumn() throws Exception {
        Path file = folder.resolve("config.yml");
        Files.writeString(file, BROKEN, StandardCharsets.UTF_8);
        byte[] before = Files.readAllBytes(file);
        VeinsRuntime plugin = RuntimeFixture.create(CALLS_REAL_METHODS);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override public void publish(LogRecord record) { logged.add(record); }
            @Override public void flush() { }
            @Override public void close() { }
        });
        YamlConfiguration messages = new YamlConfiguration();
        messages.set("messages.reload-failed", "Configuration invalid, the previous settings stay active: {0}");
        doReturn(folder.toFile()).when(plugin.owner).getDataFolder();
        doReturn(logger).when(plugin.owner).getLogger();
        doReturn(messages).when(plugin.owner).getConfig();
        doReturn(null).when(plugin.owner).getResource("config.yml");
        doNothing().when(plugin.owner).reloadConfig();
        doNothing().when(plugin.owner).saveConfig();
        CommandSender admin = mock(CommandSender.class);
        plugin.reloadCommand(admin);
        verify(admin).sendMessage(argThat((String text) -> text.matches(".*stay active: line 4, column \\d+: .+")));
        verify(plugin.owner, never()).reloadConfig();
        verify(plugin.owner, never()).saveConfig();
        assertArrayEquals(before, Files.readAllBytes(file));
        List<LogRecord> severe = logged.stream().filter(r -> r.getLevel() == Level.SEVERE).toList();
        assertEquals(1, severe.size());
        assertTrue(severe.getFirst().getMessage().contains("line 4, column"), severe.getFirst().getMessage());
    }

    /** A plugin that started with a broken config.yml and is off ("recovery"), lang files from the jar. */
    private VeinsRuntime offPlugin() throws Exception {
        Files.writeString(folder.resolve("config.yml"), BROKEN, StandardCharsets.UTF_8);
        VeinsRuntime plugin = RuntimeFixture.create(CALLS_REAL_METHODS);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        doReturn(folder.toFile()).when(plugin.owner).getDataFolder();
        doReturn(logger).when(plugin.owner).getLogger();
        doAnswer(call -> getClass().getClassLoader().getResourceAsStream(call.<String>getArgument(0))).when(plugin.owner).getResource(anyString());
        var recovery = VeinsSettings.class.getDeclaredField("recovery");
        recovery.setAccessible(true);
        recovery.setBoolean(plugin.config, true);
        var reason = VeinsSettings.class.getDeclaredField("recoveryReason");
        reason.setAccessible(true);
        reason.set(plugin.config, "");
        return plugin;
    }

    @Test void givenPluginOffByBrokenConfig_whenReloadStillFails_thenTheAnswerNamesTheProblemInChat() throws Exception {
        VeinsRuntime plugin = offPlugin();
        CommandSender admin = mock(CommandSender.class);
        when(admin.hasPermission("vystormveins.admin")).thenReturn(true);
        org.bukkit.command.Command vveins = mock(org.bukkit.command.Command.class);
        when(vveins.getName()).thenReturn("vveins");
        assertTrue(plugin.onCommand(admin, vveins, "vveins", new String[] {"reload"}));
        // before 1.26.2: a raw English "Check the configuration error in the server log." without the problem
        verify(admin).sendMessage(argThat((String text) -> text.matches(".*still has an error, ore veins stay off: line 4, column \\d+: .+")));
        verify(plugin.owner, never()).getConfig();
    }

    @Test void givenPluginOffByBrokenConfig_whenAPlayerRunsACommand_thenHeHearsWhyInHisLanguage() throws Exception {
        VeinsRuntime plugin = offPlugin();
        org.bukkit.entity.Player player = mock(org.bukkit.entity.Player.class);
        when(player.getLocale()).thenReturn("de_de");
        org.bukkit.command.Command veinmap = mock(org.bukkit.command.Command.class);
        when(veinmap.getName()).thenReturn("veinmap");
        assertTrue(plugin.onCommand(player, veinmap, "veinmap", new String[0]));
        // before 1.26.2 the command answered nothing at all
        verify(player).sendMessage(argThat((String text) -> text.contains("Vystorm Veins ist pausiert") && text.contains("/vveins reload")));
        verify(plugin.owner, never()).getConfig();
    }

    @Test void givenBrokenYaml_whenDescribed_thenLineColumnAndProblemAreNamed() throws Exception {
        Path file = folder.resolve("x.yml");
        Files.writeString(file, BROKEN, StandardCharsets.UTF_8);
        assertTrue(YamlCheck.problem(file.toFile()).matches("line 4, column \\d+: .+"), YamlCheck.problem(file.toFile()));
    }
}
