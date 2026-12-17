package at.esoren.vystormveins.journal;

import at.esoren.vystormveins.Feature;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.core.CoreLink;
import at.esoren.vystormveins.journal.storage.MinedTotals;

import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;

/** Synchronizes journal totals with the optional Core ranking on the server thread only. Internal, not API. */
public final class JournalRankings {
    private final VeinsRuntime runtime;

    /** Internal, not API. */
    public JournalRankings(VeinsRuntime runtime) { this.runtime = runtime; }

    // ---- ranking veins:mined (1.23.0, Core 0.67.0) ----

    /** The journal totals for the ranking; null without Core, with a Core older than 0.67.0 or an unreadable rankings.json. */
    private MinedTotals minedTotals;
    private boolean rankingsRefused;

    /** With a Core that has rankings: reads rankings.json, notes the online players and offers the ranking. Internal, not API. */
    public void startRankings() {
        if (runtime.core() == null) return;   // without Core nothing of the ranking is loaded or written
        try {
            if (!CoreLink.hasRankings()) return;
            minedTotals = runtime.core().openTotals(runtime);
        } catch (RuntimeException | LinkageError unavailable) {
            runtime.owner.getLogger().warning("Rankings not offered; rankings.json was left as it is: " + unavailable);
            return;
        }
        for (Player player : runtime.owner.getServer().getOnlinePlayers()) journalChanged(player, runtime.journalCounts(player));
        applyRankings();
    }

    /** Offers or removes veins:mined after the switches were read (start and /vveins reload). Internal, not API. */
    public void applyRankings() {
        if (runtime.core() == null || minedTotals == null) return;
        Throwable refused = runtime.core().applyRankings(runtime, runtime.on(Feature.RANKINGS) && runtime.on(Feature.JOURNAL), () -> minedTotals);
        if (refused != null && !rankingsRefused) {
            rankingsRefused = true;
            runtime.owner.getLogger().warning("Rankings not offered: " + refused);
        }
    }

    /** The journal of {@code player} changed (or the player joined): the ranking copy follows. Does nothing without Core. Internal, not API. */
    public void journalChanged(Player player, long[] counts) {
        noteJournal(minedTotals, player.getUniqueId(), player.getName(), counts);
    }

    /** Copies a journal total into {@code totals}; nothing when there are none (no Core, older Core). */
    static void noteJournal(MinedTotals totals, UUID player, String name, long[] counts) {
        if (totals != null && counts != null) totals.update(player, name, MiningJournal.total(counts));
    }

    /** Internal, not API. */
    public void join(org.bukkit.event.player.PlayerJoinEvent event) {
        if (minedTotals != null) journalChanged(event.getPlayer(), runtime.journalCounts(event.getPlayer()));
    }

    /** Internal, not API. */
    public boolean reconcile(CommandSender sender, String[] args) {
        if (!sender.hasPermission("vystormveins.admin")) { runtime.say(sender, "denied"); return true; }
        Player target = args.length == 1 ? runtime.owner.getServer().getPlayerExact(args[0]) : null;
        if (target == null || minedTotals == null) { runtime.say(sender, "reconcile-usage"); return true; }
        long total = MiningJournal.total(runtime.journalCounts(target));
        long old = minedTotals.mined(target.getUniqueId());
        minedTotals.reconcile(target.getUniqueId(), target.getName(), total);
        minedTotals.saveIfDirty();
        runtime.owner.getLogger().info(sender.getName() + " reconciled " + target.getUniqueId() + " from " + old + " to " + total);
        runtime.say(sender, "reconciled", target.getName(), old, total);
        return true;
    }


    /** Internal, not API. */
    public void stop() {
        if (minedTotals != null) {
            try { minedTotals.saveIfDirty(); }
            catch (RuntimeException failure) { runtime.owner.getLogger().severe("Could not save rankings.json: " + failure); }
            minedTotals = null;
        }
    }
}
