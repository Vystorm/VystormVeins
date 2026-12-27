package at.esoren.vystormveins.core;

import at.esoren.vystormveins.RuntimeFixture;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.VeinsSettings;
import at.esoren.vystormveins.prospecting.Prospecting;

import Vystorm.vystorm_core.CoreApi;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Tests veins flags behavior. Any thread. */
class VeinsFlagsTest {
    @Test void absentCapabilityAllowsEveryActionWithoutUsingCoreServices() {
        try (var core = mockStatic(CoreApi.class)) {
            VeinsFlags flags = new CoreLink(null).flags(null);
            core.verify(() -> CoreApi.has("area-flags"));
            for (var key : VeinsFlags.Key.values()) {
                assertFalse(flags.denied(key, null, null, true));
                assertFalse(flags.denied(key, null, null, false));
            }
            assertFalse(flags.regrowthDenied(null));
        }
    }

    @Test void everyBundleHasExactlyTheRegisteredLabelsAndDescriptions() throws Exception {
        Set<String> keys = new HashSet<>();
        for (var key : VeinsFlags.Key.values()) {
            keys.add(key.id);
            keys.add(key.id + "-desc");
        }
        for (String lang : List.of("de", "en", "fr", "es", "it", "pt_br", "ru", "zh_cn", "nl", "pl", "id", "ja", "ko", "tr", "vi", "el")) {
            try (var reader = new InputStreamReader(getClass().getResourceAsStream("/lang/" + lang + ".yml"), StandardCharsets.UTF_8)) {
                var section = YamlConfiguration.loadConfiguration(reader).getConfigurationSection("area-flag");
                assertEquals(keys, section.getKeys(false), lang);
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = VeinsFlags.Key.class, names = {"MINING_CLAIMS", "PROSPECTING"})
    void deniedRodActionReturnsBeforeConsumingTheClickOrStartingWork(VeinsFlags.Key key) throws Exception {
        VeinsRuntime plugin = RuntimeFixture.create(CALLS_REAL_METHODS);
        var options = VeinsSettings.class.getDeclaredField("prospecting");
        options.setAccessible(true);
        options.set(plugin.config, Prospecting.Options.DEFAULTS);
        doReturn(true).when(plugin).claimsEnabled();
        Player player = mock(Player.class);
        when(player.hasPermission(anyString())).thenReturn(true);
        when(player.isSneaking()).thenReturn(key == VeinsFlags.Key.PROSPECTING);
        Block block = mock(Block.class);
        World world = mock(World.class);
        Location at = new Location(world, 12, -19, 5);
        when(block.getWorld()).thenReturn(world);
        when(block.getType()).thenReturn(Material.IRON_ORE);
        when(block.getLocation()).thenReturn(at);
        var rod = mock(ItemStack.class);
        when(rod.getType()).thenReturn(Prospecting.Options.DEFAULTS.item());
        var click = mock(PlayerInteractEvent.class);
        when(click.getPlayer()).thenReturn(player);
        when(click.getHand()).thenReturn(EquipmentSlot.HAND);
        when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(click.getClickedBlock()).thenReturn(block);
        when(click.getItem()).thenReturn(rod);
        doReturn(true).when(plugin).denied(key, player, at, true);
        if (key == VeinsFlags.Key.MINING_CLAIMS) plugin.claimVein(click);
        else plugin.prospect(click);
        verify(plugin).denied(key, player, at, true);
        verify(click, never()).setCancelled(true);
        verifyNoInteractions(world);
        verify(player, never()).getUniqueId();
    }
}
