package at.esoren.vystormveins.oremap.menu;

import at.esoren.vystormveins.Feature;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.claims.MiningClaims;
import at.esoren.vystormveins.journal.MiningJournal;
import at.esoren.vystormveins.mining.VeinMining;

import java.util.ArrayList;
import java.util.List;
import org.bukkit.entity.Player;

/**
 * "My mining" in the ore map (1.24.0): the personal vein mining switch, the mining journal and the own mining claim,
 * until now only {@code /veinmine}, {@code /veinjournal} and {@code /veinclaim [release]}. A snapshot without Core
 * types; the buttons run the commands' own methods.
 *
 * @param veinMining the player's vein mining preference, null without {@code vystormveins.veinmine}
 * @param serverOff  vein mining is switched off on the server (the preference is kept)
 * @param journal    the journal, null when it is off or the player lacks {@code vystormveins.journal}
 * @param claims     claims are on and the player has {@code vystormveins.claim}
 * @param claim      the active claim, null when there is none
 * Server thread only.
 */
record MyMining(Boolean veinMining, boolean serverOff, Journal journal, boolean claims, Claim claim) {
    /** One ore family of the journal: name in the player's language, discoveries, tier and the next goal (null = complete). Any thread. */
    record Line(String ore, long count, int tier, Long next) {}
    /** Summarizes the visible mining journal. Any thread. */
    record Journal(long total, int discovered, int families, int collectionTier, int goals, List<Line> lines) {}
    /** Describes a reserved vein. Any thread. */
    record Claim(int blocks, String ore, long minutes, MiningClaims.Claim source) {}

    boolean empty() { return veinMining == null && journal == null && !claims; }

    static MyMining of(VeinsRuntime plugin, Player player) {
        Boolean vein = player.hasPermission("vystormveins.veinmine") ? VeinMining.playerEnabled(player) : null;
        boolean serverOff = plugin.veinMining() == null || !plugin.veinMining().enabled();
        Journal journal = null;
        if (VeinsRuntime.enabled(plugin, Feature.JOURNAL) && player.hasPermission("vystormveins.journal")) {
            long[] values = plugin.journalCounts(player);
            List<Line> lines = new ArrayList<>();
            for (int i = 0; i < values.length; i++) {
                int tier = MiningJournal.tier(values[i]);
                lines.add(new Line(plugin.oreName(player, MiningJournal.FAMILIES.get(i)), values[i], tier,
                        tier == MiningJournal.GOALS.length ? null : MiningJournal.GOALS[tier]));
            }
            int found = MiningJournal.discovered(values);
            journal = new Journal(MiningJournal.total(values), found, MiningJournal.FAMILIES.size(), MiningJournal.collectionTier(found),
                    MiningJournal.GOALS.length, List.copyOf(lines));
        }
        boolean claims = plugin.claimsEnabled() && player.hasPermission("vystormveins.claim");
        Claim claim = null;
        if (claims) {
            long now = System.currentTimeMillis();
            claim = plugin.claimOf(player.getUniqueId()).map(c -> new Claim(c.blocks().size(), plugin.oreName(player, c.family()),
                    Math.max(1, (c.until() - now + 59_999) / 60_000), c)).orElse(null);
        }
        return new MyMining(vein, serverOff, journal, claims, claim);
    }

    /** The switch in the menu: runs {@code /veinmine} when the wanted state differs. */
    static void setVeinMining(VeinsRuntime plugin, Player player, boolean on) {
        if (!player.hasPermission("vystormveins.veinmine")) { plugin.say(player, "denied"); return; }
        if (plugin.veinMining() == null || !plugin.veinMining().enabled()) { plugin.say(player, "feature-off"); return; }
        if (VeinMining.playerEnabled(player) != on) plugin.toggleVeinMining(player);
    }

}
