package at.esoren.vystormveins.claims.internal;

import at.esoren.vystormveins.claims.MiningClaims;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** Checks identity and expiry of claim confirmations on any thread. */
class ReleasePromptTest {
    @Test void givenActivePrompt_whenEqualClaimReplacesOriginal_thenRejectReplacement() {
        UUID owner = UUID.randomUUID(), world = UUID.randomUUID();
        var claim = new MiningClaims.Claim(owner, "miner", world, "iron", 99_000, Set.of(1L));
        var replacement = new MiningClaims.Claim(owner, "miner", world, "iron", 99_000, Set.of(1L));
        var prompt = ReleasePrompt.arm(claim, 100);
        assertTrue(prompt.matches(claim, 15_099));
        assertFalse(prompt.matches(replacement, 15_099));
    }

    @Test void givenPrompt_whenDeadlineReached_thenRejectOriginal() {
        var claim = new MiningClaims.Claim(UUID.randomUUID(), "miner", UUID.randomUUID(), "iron", 99_000, Set.of(1L));
        assertFalse(ReleasePrompt.arm(claim, 100).matches(claim, 15_100));
    }
}
