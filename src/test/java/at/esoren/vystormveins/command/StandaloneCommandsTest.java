package at.esoren.vystormveins.command;

import at.esoren.vystormveins.VeinsRuntime;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;

/**
 * The plain Bukkit commands VystormVeins uses without Vystorm Core. Also run by {@code test1206} on the Paper 1.20.6
 * API without Core on the classpath, so nothing here may need Core. Any thread.
 */
class StandaloneCommandsTest {
    private final VeinsRuntime runtime = mock(VeinsRuntime.class);
    private final StandaloneCommands commands = new StandaloneCommands(runtime);

    private static Command command(String name) {
        Command command = mock(Command.class);
        when(command.getName()).thenReturn(name);
        return command;
    }

    private static Player player(String... permissions) {
        Player player = mock(Player.class);
        when(player.hasPermission(anyString())).thenAnswer(call -> List.of(permissions).contains((String) call.getArgument(0)));
        return player;
    }

    @Test void claimCommandNeedsItsPermissionAndKnowsOnlyRelease() {
        Player stranger = player();
        assertTrue(commands.onCommand(stranger, command("veinclaim"), "veinclaim", new String[0]));
        verify(runtime).say(stranger, "denied");
        verify(runtime, never()).claimCommand(any(), anyBoolean());

        Player miner = player("vystormveins.claim");
        commands.onCommand(miner, command("veinclaim"), "veinclaim", new String[] {"release"});
        verify(runtime).claimCommand(miner, true);
        commands.onCommand(miner, command("veinclaim"), "claim", new String[] {"typo"});
        verify(runtime).say(miner, "command-usage", "/claim [release]");
    }

    @Test void adminCommandsAreDeniedToPlayersAndRunForAdmins() {
        Player stranger = player();
        commands.onCommand(stranger, command("vveins"), "vveins", new String[] {"reload"});
        verify(runtime).say(stranger, "denied");
        verify(runtime, never()).reloadCommand(any());

        CommandSender admin = player("vystormveins.admin");
        commands.onCommand(admin, command("vveins"), "vveins", new String[] {"reload"});
        verify(runtime).reloadCommand(admin);
        commands.onCommand(admin, command("vveins"), "vveins", new String[0]);
        verify(runtime).status(admin);
    }

    @Test void tabCompletionOffersOnlyWhatTheSenderMayUse() {
        assertEquals(List.of(), commands.onTabComplete(player(), command("vveins"), "vveins", new String[] {""}));
        assertEquals(List.of("status", "reload"), commands.onTabComplete(player("vystormveins.admin"), command("vveins"), "vveins", new String[] {""}));
        assertEquals(List.of("rare-large"), commands.onTabComplete(player("vystormveins.admin"), command("veinpreset"), "veinpreset", new String[] {"rare"}));
        assertEquals(List.of(), commands.onTabComplete(player(), command("veinpreset"), "veinpreset", new String[] {""}));
        assertEquals(List.of("sound"), commands.onTabComplete(player(), command("veinfeedback"), "veinfeedback", new String[] {"so"}));
    }

    @Test void brokenConfigAllowsOnlyTheAdminReload() {
        when(runtime.recovering()).thenReturn(true);
        CommandSender admin = player("vystormveins.admin");
        commands.onCommand(admin, command("vveins"), "vveins", new String[] {"reload"});
        verify(runtime).retryStart(admin);
        assertEquals(List.of("reload"), commands.onTabComplete(admin, command("vveins"), "vveins", new String[] {"re"}));
        assertEquals(List.of(), commands.onTabComplete(admin, command("veinclaim"), "veinclaim", new String[] {"re"}));
    }
}
