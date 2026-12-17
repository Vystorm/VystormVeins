package at.esoren.vystormveins.mining;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.util.List;
import java.util.Set;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.junit.jupiter.api.Test;

/** Block cap per permission (1.27.0): vystormveins.veinmine.max.N. Any thread. */
class VeinCapTest {
    @Test void withoutACapPermissionTheConfiguredMaximumCounts() {
        assertEquals(32, VeinMining.cap(List.of("vystormveins.veinmine", "other.node"), 32));
    }

    @Test void theHighestCapWinsAndIsClamped() {
        assertEquals(64, VeinMining.cap(List.of("vystormveins.veinmine.max.8", "vystormveins.veinmine.max.64"), 32));
        assertEquals(8, VeinMining.cap(List.of("vystormveins.veinmine.max.8"), 32), "a smaller cap for a group also works");
        assertEquals(128, VeinMining.cap(List.of("vystormveins.veinmine.max.5000"), 32));
        assertEquals(1, VeinMining.cap(List.of("vystormveins.veinmine.max.0"), 32));
        assertEquals(32, VeinMining.cap(List.of("vystormveins.veinmine.max.*", "vystormveins.veinmine.max.lots"), 32));
        assertEquals(16, VeinMining.cap(List.of("VystormVeins.VeinMine.Max.16"), 32), "permission names ignore case");
    }

    @Test void onlyPermissionsSetToTrueCount() {
        Player player = mock(Player.class);
        PermissionAttachmentInfo granted = mock(PermissionAttachmentInfo.class), negated = mock(PermissionAttachmentInfo.class);
        when(granted.getPermission()).thenReturn("vystormveins.veinmine.max.16"); when(granted.getValue()).thenReturn(true);
        when(negated.getPermission()).thenReturn("vystormveins.veinmine.max.100"); when(negated.getValue()).thenReturn(false);
        when(player.getEffectivePermissions()).thenReturn(Set.of(granted, negated));
        assertEquals(16, VeinMining.cap(player, 32));
    }
}
