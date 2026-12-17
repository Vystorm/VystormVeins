package at.esoren.vystormveins.claims.internal;

import at.esoren.vystormveins.claims.MiningClaims;

/** Confirms only the displayed claim within fifteen seconds on any thread. Internal, not API. */
public record ReleasePrompt(MiningClaims.Claim claim, long expires) {
    /** Internal, not API. */
    public static ReleasePrompt arm(MiningClaims.Claim claim, long now) { return new ReleasePrompt(claim, now + 15_000); }
    /** Internal, not API. */
    public boolean matches(MiningClaims.Claim current, long now) { return current == claim && now < expires; }
}
