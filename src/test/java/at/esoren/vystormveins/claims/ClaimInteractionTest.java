package at.esoren.vystormveins.claims;

import at.esoren.vystormveins.RuntimeFixture;
import at.esoren.vystormveins.core.VeinsFlags;
import at.esoren.vystormveins.prospecting.Prospecting;

import java.util.*;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Tests claim interaction behavior. Any thread. */
class ClaimInteractionTest {
    @Test void standingRodClickConfirmsOnlyTheSameTargetAndRespectsEachAreaBoundary() throws Exception {
        var plugin = RuntimeFixture.create(CALLS_REAL_METHODS);
        var claims = new MiningClaims();
        var options = new Prospecting.Options(true, Material.STICK, false, 8, 0, false, 1, Set.of());
        for (var entry : Map.of("claims", (Object)claims, "prospecting", options).entrySet()) {
            Object target = entry.getKey().equals("claims") ? plugin : plugin.config;
            var field = target.getClass().getDeclaredField(entry.getKey());
            field.setAccessible(true);
            field.set(target, entry.getValue());
        }
        doReturn(new YamlConfiguration()).when(plugin.owner).getConfig();
        doReturn(true).when(plugin).claimsEnabled();
        doReturn(Set.of()).when(plugin).depositOres();
        doReturn("Iron").when(plugin).oreName(any(), anyString());
        doNothing().when(plugin).say(any(), anyString(), any(Object[].class));
        var player = mock(Player.class);
        UUID id = UUID.randomUUID(), worldId = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.hasPermission(anyString())).thenReturn(true);
        var world = mock(World.class);
        when(world.getUID()).thenReturn(worldId);
        when(world.getMaxHeight()).thenReturn(1);
        when(world.isChunkLoaded(anyInt(), anyInt())).thenReturn(true);
        var origin = ore(world, 1);
        var border = ore(world, 2);
        var stone = mock(Block.class);
        when(stone.getType()).thenReturn(Material.STONE);
        when(world.getBlockAt(anyInt(), anyInt(), anyInt())).thenReturn(stone);
        when(world.getBlockAt(2, 0, 0)).thenReturn(border);
        doReturn(false).when(plugin).denied(any(), any(), any(), anyBoolean());
        Location restricted = border.getLocation();
        doReturn(true).when(plugin).denied(VeinsFlags.Key.MINING_CLAIMS, player, restricted, false);
        var rod = mock(ItemStack.class);
        when(rod.getType()).thenReturn(Material.STICK);
        var event = mock(PlayerInteractEvent.class);
        when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(event.getHand()).thenReturn(EquipmentSlot.HAND);
        when(event.getPlayer()).thenReturn(player);
        when(event.getItem()).thenReturn(rod);
        when(event.getClickedBlock()).thenReturn(origin);
        var old = claims.claim(id, "Miner", worldId, "iron", List.of(42L), 0, Long.MAX_VALUE).claim();
        plugin.prospect(event);
        verify(plugin, never()).denied(eq(VeinsFlags.Key.PROSPECTING), any(), any(), anyBoolean());
        plugin.claimVein(event);
        assertSame(old, claims.of(id, System.currentTimeMillis()).orElseThrow());
        plugin.claimVein(event);
        assertEquals(Set.of(MiningClaims.key(1,0,0)), claims.of(id, System.currentTimeMillis()).orElseThrow().blocks());
    }

    private Block ore(World world, int x) {
        Block block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getLocation()).thenReturn(new Location(world, x, 0, 0));
        when(block.getX()).thenReturn(x);
        when(block.getType()).thenReturn(Material.IRON_ORE);
        return block;
    }
}
