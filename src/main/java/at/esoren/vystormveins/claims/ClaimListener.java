package at.esoren.vystormveins.claims;

import at.esoren.vystormveins.Feature;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.claims.internal.ReleasePrompt;
import at.esoren.vystormveins.generation.ChunkMarks;
import at.esoren.vystormveins.generation.CoreOrigins;
import at.esoren.vystormveins.core.EventOrder;
import at.esoren.vystormveins.core.VeinsFlags;
import at.esoren.vystormveins.mining.VeinMining;
import at.esoren.vystormveins.prospecting.Prospecting;

import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;

/** Handles claim clicks, protection, movement and release confirmations on the server thread only. Internal, not API. */
public final class ClaimListener {
    private final VeinsRuntime runtime;

    /** Internal, not API. */
    public ClaimListener(VeinsRuntime runtime) { this.runtime = runtime; }

    /** Binds a replacement request to the original claim and new target. Any thread. */
    private record Swap(MiningClaims.Claim original, UUID world, long target, long expires) {}
    private final Map<UUID, Swap> swaps = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, ReleasePrompt> staffReleases = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, ReleasePrompt> releases = new java.util.concurrent.ConcurrentHashMap<>();

    /** Internal, not API. */
    public void forgetRelease(UUID id) { releases.remove(id); }
    /** Internal, not API. */
    public void forgetSwap(UUID id) { swaps.remove(id); }
    /** Internal, not API. */
    public void forgetStaffRelease(UUID id) { staffReleases.remove(id); }
    /** Internal, not API. */
    public void reset() { releases.clear(); swaps.clear(); }

    /** Internal, not API. */
    public void handleClaimMovement(EventOrder order) {
        order.handle(org.bukkit.event.block.BlockExplodeEvent.class, EventOrder.Stage.OBSERVE, e -> destroyed(e.blockList()));
        order.handle(org.bukkit.event.entity.EntityExplodeEvent.class, EventOrder.Stage.OBSERVE, e -> destroyed(e.blockList()));
        order.handle(org.bukkit.event.block.BlockPistonExtendEvent.class, EventOrder.Stage.OBSERVE, e -> moved(e.getBlocks(), e.getDirection()));
        order.handle(org.bukkit.event.block.BlockPistonRetractEvent.class, EventOrder.Stage.OBSERVE, e -> moved(e.getBlocks(), e.getDirection()));
    }
    private void destroyed(List<org.bukkit.block.Block> blocks) {
        retireClaims(blocks);
        for (var b : blocks) {
            CoreOrigins.forget(b);
            if (ChunkMarks.placed(b)) ChunkMarks.placed(b, false);
        }
    }

    private void moved(List<org.bukkit.block.Block> blocks, org.bukkit.block.BlockFace direction) {
        var destinations = blocks.stream().filter(ChunkMarks::placed).map(b -> b.getRelative(direction)).toList();
        var cores = blocks.stream().filter(CoreOrigins::recorded).map(b -> b.getRelative(direction)).toList();
        destroyed(blocks);
        cores.forEach(CoreOrigins::record);
        destinations.forEach(b -> ChunkMarks.placed(b, true));
    }

    private void retireClaims(java.util.List<org.bukkit.block.Block> blocks) {
        if (runtime.claims() == null || runtime.claims().size() == 0) return;
        for (var b : blocks) runtime.claims().mined(b.getWorld().getUID(), MiningClaims.key(b.getX(), b.getY(), b.getZ()));
    }

    /** Right-click (not sneaking) an ore with the prospecting rod: claims the connected vein. */
    /* Stage ACT, registered in handleSharedEvents */
    public void claimVein(org.bukkit.event.player.PlayerInteractEvent event) {
        Prospecting.Options options = runtime.prospectingOptions();
        if (options == Prospecting.Options.INVALID || !runtime.claimsEnabled() || event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND || event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (player.isSneaking() || event.getItem() == null || event.getItem().getType() != options.item() || event.getClickedBlock() == null
                || !player.hasPermission("vystormveins.claim")) return;
        org.bukkit.block.Block block = event.getClickedBlock();
        World world = block.getWorld();
        Set<String> extra = runtime.depositOres();
        String family = Prospecting.family(block.getType().getKey().toString(), extra);
        if (family == null || runtime.denied(VeinsFlags.Key.MINING_CLAIMS, player, block.getLocation(), true)) return;
        event.setCancelled(true);
        int max = runtime.claimMaxBlocks();
        List<int[]> found = VeinMining.collect((x, y, z) -> {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return null;
            var candidate = world.getBlockAt(x, y, z);
            return runtime.denied(VeinsFlags.Key.MINING_CLAIMS, player, candidate.getLocation(), false)
                    ? null : candidate.getType().getKey().toString();
        },
                block.getX(), block.getY(), block.getZ(), family, extra, max - 1, world.getMinHeight(), world.getMaxHeight());
        List<Long> blocks = new ArrayList<>();
        blocks.add(MiningClaims.key(block.getX(), block.getY(), block.getZ()));
        for (int[] p : found) blocks.add(MiningClaims.key(p[0], p[1], p[2]));
        long now = System.currentTimeMillis();
        UUID id = player.getUniqueId();
        var original = runtime.claims().of(id, now).orElse(null);
        long target = blocks.getFirst();
        if (original != null && !(original.world().equals(world.getUID()) && original.blocks().contains(target))) {
            Swap prior = swaps.remove(id);
            if (prior == null || prior.original() != original || !prior.world().equals(world.getUID())
                    || prior.target() != target || now >= prior.expires()) {
                swaps.put(id, new Swap(original, world.getUID(), target, now + 15_000));
                runtime.say(player, "claim-replace", original.blocks().size(), runtime.oreName(player, original.family()));
                return;
            }
        }
        swaps.remove(id);
        int minutes = runtime.claimMinutes();
        MiningClaims.Result result = runtime.claims().claim(player.getUniqueId(), player.getName(), world.getUID(), family, blocks, now, now + minutes * 60_000L);
        if (result.code().equals("taken")) {
            MiningClaims.Claim other = result.claim();
            runtime.say(player, "claim-taken", other == null ? "?" : other.ownerName(), other == null ? 0 : Math.max(1, (other.until() - now + 59_999) / 60_000));
            return;
        }
        runtime.say(player, "claim-made", blocks.size(), runtime.oreName(player, family), minutes);
        player.playSound(player.getLocation(), "minecraft:block.amethyst_block.resonate", 0.8f, 1.2f);
    }

    /** Stage PROTECT, registered in {@link VeinsRuntime#handleBlockEvents}: others cannot mine a claimed vein (party members and admins can). */
    public void claimedBreak(org.bukkit.event.block.BlockBreakEvent event) {
        if (runtime.claims().size() == 0 || !VeinsRuntime.enabled(runtime, Feature.CLAIMS)) return;
        org.bukkit.block.Block block = event.getBlock();
        long key = MiningClaims.key(block.getX(), block.getY(), block.getZ());
        long now = System.currentTimeMillis();
        var claim = runtime.claims().at(block.getWorld().getUID(), key, now);
        if (claim.isEmpty()) return;
        Player player = event.getPlayer();
        UUID owner = claim.get().owner();
        if (player.getUniqueId().equals(owner) || player.hasPermission("vystormveins.claim.bypass") || sameParty(owner, player.getUniqueId())) return;
        event.setCancelled(true);
        runtime.sayBar(player, "claim-blocked", claim.get().ownerName(), Math.max(1, (claim.get().until() - now + 59_999) / 60_000));
    }

    /** Stage OBSERVE, registered in {@link VeinsRuntime#handleBlockEvents}: a claimed block that was really mined shrinks the claim. */
    public void claimMined(org.bukkit.event.block.BlockBreakEvent event) {
        if (runtime.claims().size() == 0 || !VeinsRuntime.enabled(runtime, Feature.CLAIMS)) return;
        org.bukkit.block.Block block = event.getBlock();
        long key = MiningClaims.key(block.getX(), block.getY(), block.getZ());
        if (runtime.claims().at(block.getWorld().getUID(), key, System.currentTimeMillis()).isPresent()) runtime.claims().mined(block.getWorld().getUID(), key);
    }

    private boolean sameParty(UUID a, UUID b) {
        if (!runtime.owner.getConfig().getBoolean("claims.allow-party", true)) return false;
        if (runtime.core() == null) return false;
        try {
            return runtime.core().sameParty(a, b);
        } catch (RuntimeException noParties) {
            return false;
        }
    }

    /** {@code /veinclaim [release]}. Internal, not API. */
    public void claimCommand(CommandSender sender, boolean release) {
        if (!(sender instanceof Player player)) {
            runtime.say(sender, "player-only");
            return;
        }
        if (!runtime.claimsEnabled()) {
            runtime.say(player, "feature-off");
            return;
        }
        long now = System.currentTimeMillis();
        var claim = runtime.claims().of(player.getUniqueId(), now);
        if (claim.isEmpty()) {
            runtime.say(player, "claim-none");
            return;
        }
        if (release) {
            UUID id = player.getUniqueId();
            ReleasePrompt prompt = releases.remove(id);
            if (prompt != null && prompt.matches(claim.get(), now)) releaseClaim(player, claim.get());
            else {
                releases.put(id, ReleasePrompt.arm(claim.get(), now));
                runtime.say(player, "claim-confirm", claim.get().blocks().size(), runtime.oreName(player, claim.get().family()));
            }
            return;
        }
        runtime.say(player, "claim-status", claim.get().blocks().size(), runtime.oreName(player, claim.get().family()), Math.max(1, (claim.get().until() - now + 59_999) / 60_000));
    }

    /** Internal, not API. */
    public void releaseClaim(Player player, MiningClaims.Claim displayed) {
        if (!player.hasPermission("vystormveins.claim")) { runtime.say(player, "denied"); return; }
        if (!runtime.claimsEnabled()) { runtime.say(player, "feature-off"); return; }
        if (displayed == null || runtime.claimOf(player.getUniqueId()).orElse(null) != displayed) {
            runtime.say(player, "claim-changed");
            return;
        }
        runtime.claims().release(player.getUniqueId());
        releases.remove(player.getUniqueId());
        runtime.say(player, "claim-released");
    }

    /** Internal, not API. */
    public boolean claimAdmin(CommandSender sender, String[] args) {
        if (!(sender instanceof Player player)) { runtime.say(sender, "player-only"); return true; }
        if (!sender.hasPermission("vystormveins.admin")) { runtime.say(sender, "denied"); return true; }
        if (!runtime.claimsEnabled()) { runtime.say(sender, "feature-off"); return true; }
        var block = player.getTargetBlockExact(6);
        var claim = block == null ? null : runtime.claims().at(block.getWorld().getUID(),
                MiningClaims.key(block.getX(), block.getY(), block.getZ()), System.currentTimeMillis()).orElse(null);
        if (claim == null) { runtime.say(sender, "claim-target-none"); return true; }
        if (args.length == 1 && args[0].equalsIgnoreCase("release")) {
            long now = System.currentTimeMillis();
            var prompt = staffReleases.remove(player.getUniqueId());
            if (prompt != null && prompt.matches(claim, now)) {
                runtime.claims().release(claim.owner());
                runtime.owner.getLogger().info(player.getName() + " released claim of " + claim.owner() + " at " + block.getLocation());
                runtime.say(sender, "staff-released", claim.ownerName());
            } else {
                staffReleases.put(player.getUniqueId(), ReleasePrompt.arm(claim, now));
                runtime.say(sender, "staff-confirm", claim.ownerName());
            }
        } else runtime.say(sender, "claim-taken", claim.ownerName(), Math.max(1, (claim.until()-System.currentTimeMillis()+59999)/60000));
        return true;
    }
}
