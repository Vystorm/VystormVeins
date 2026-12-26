package at.esoren.vystormveins.mining;

import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.core.EventOrder;
import at.esoren.vystormveins.platform.Ticks;
import at.esoren.vystormveins.core.VeinsFlags;
import at.esoren.vystormveins.prospecting.Prospecting;
import at.esoren.vystormveins.regrowth.Regrowth;

import java.util.*;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.ExperienceOrb;
import org.bukkit.entity.Item;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockDropItemEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;

/**
 * Sneak-mining an ore with a fitting pickaxe also mines the rest of the vein. Every extra block goes through
 * Player#breakBlock, so protection plugins, drops, enchantments, tool wear, experience and regrowth tracking all see
 * a normal block break. With {@code collect-drops} the items and experience of the extra blocks land where the first
 * ore was broken instead of all over the cave.
 * Server thread only. Internal, not API.
 */
public final class VeinMiner implements Listener {
    private final VeinsRuntime plugin;
    /** Players whose extra blocks are being broken right now; their own break events must not start another vein. */
    private final Set<UUID> busy = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** While busy with collect-drops: where the drops go and the experience gathered so far. */
    private final Map<UUID, Location> collectAt = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Integer> collectedXp = new java.util.concurrent.ConcurrentHashMap<>();

    /** Internal, not API. */
    public VeinMiner(VeinsRuntime plugin) { this.plugin = plugin; }

    /**
     * Block break and place are registered by what they do (see {@link EventOrder}): ordered by Vystorm Core when it
     * is installed, plain Bukkit listeners otherwise. Vein mining starts one tick after a break
     * that really happened and never touches that event: OBSERVE. The experience of the extra blocks is collected after
     * every other plugin has set it, and their drops are moved to the first block once every other plugin has changed
     * the items: FINISH.
     * Internal, not API.
     */
    public void handleBlockEvents(EventOrder order) {
        order.handle(BlockBreakEvent.class, EventOrder.Stage.OBSERVE, this::broken);
        order.handle(BlockBreakEvent.class, EventOrder.Stage.FINISH, this::extraBroken);
        order.handle(BlockDropItemEvent.class, EventOrder.Stage.FINISH, this::extraDrops);
    }

    private boolean eligible(BlockBreakEvent event, boolean tell) {
        Player player = event.getPlayer();
        VeinMining.Options options = plugin.veinMining();
        if (options == null || !options.enabled() || busy.contains(player.getUniqueId()) || player.getGameMode() != GameMode.SURVIVAL
                || (options.sneak() && !player.isSneaking()) || !player.hasPermission("vystormveins.veinmine")
                || !VeinMining.playerEnabled(player)) return false;
        Block origin = event.getBlock();
        Set<String> extra = plugin.depositOres();
        String family = Prospecting.family(origin.getType().getKey().toString(), extra);
        if (family == null || options.excluded().contains(family)) return false;
        ItemStack tool = player.getInventory().getItemInMainHand();
        if (!origin.isPreferredTool(tool) || plugin.denied(VeinsFlags.Key.VEIN_MINING, player, origin.getLocation(), tell)) return false;
        return true;
    }

    /** Internal, not API. */
    public void handleGuard(EventOrder order) { order.handle(BlockBreakEvent.class, EventOrder.Stage.ADJUST, this::guard); }

    private void guard(BlockBreakEvent event) {
        if (!eligible(event, false)) return;
        Player player = event.getPlayer();
        var options = plugin.veinMining();
        if (options.respectRegrowth() && plugin.regrowth() != null && plugin.regrowth().lastSeed(event.getBlock())) {
            event.setCancelled(true);
            plugin.say(player, "veinmine-regrowth", 1);
        } else if (options.protectTool() && worn(player.getInventory().getItemInMainHand())) {
            event.setCancelled(true);
            plugin.say(player, "veinmine-tool", 0);
        } else return;
        plugin.say(player, "guard-override");
    }

    private boolean worn(ItemStack tool) {
        return tool.getItemMeta() instanceof Damageable damage && !damage.isUnbreakable()
                && VeinMining.toolAtLimit(damage.getDamage(), damage.hasMaxDamage()
                        ? damage.getMaxDamage() : tool.getType().getMaxDurability());
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void broken(BlockBreakEvent event) {
        if (!eligible(event, true)) return;
        Player player = event.getPlayer();
        VeinMining.Options options = plugin.veinMining();
        Block origin = event.getBlock();
        Set<String> extra = plugin.depositOres();
        String family = Prospecting.family(origin.getType().getKey().toString(), extra);
        World world = origin.getWorld();
        int cap = VeinMining.cap(player, options.maxBlocks());
        List<int[]> vein = VeinMining.collect((x, y, z) -> world.isChunkLoaded(x >> 4, z >> 4)
                        ? world.getBlockAt(x, y, z).getType().getKey().toString() : null,
                origin.getX(), origin.getY(), origin.getZ(), family, extra, cap + 1, world.getMinHeight(), world.getMaxHeight());
        if (vein.isEmpty()) return;
        if (!VeinsRuntime.feedback(player, "introduced")) {
            plugin.say(player, "veinmine-intro", cap);
            plugin.setFeedback(player, "introduced", true);
        }
        Location drop = origin.getLocation().add(0.5, 0.5, 0.5);
        // Next tick: the first block is gone and every plugin has seen its break before the rest follows.
        // on the miner's thread (Folia): the vein lies in his reach, so in his region
        VeinsRuntime.ticks(plugin).entity(player, () -> mine(player, world, family, extra, vein, options, drop, cap));
    }

    /** Extra blocks of a vein (collect-drops): their experience is gathered and spawned once at the first block. Stage FINISH. */
    public void extraBroken(BlockBreakEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        if (!collectAt.containsKey(id) || event.getExpToDrop() <= 0) return;
        collectedXp.merge(id, event.getExpToDrop(), Integer::sum);
        event.setExpToDrop(0);
    }

    /** Stage FINISH, registered in {@link #handleBlockEvents}: extra blocks of a vein (collect-drops) drop their items where the first block was. */
    public void extraDrops(BlockDropItemEvent event) {
        Location at = collectAt.get(event.getPlayer().getUniqueId());
        if (at == null || !at.getWorld().equals(event.getBlock().getWorld())) return;
        if (Ticks.folia()) {
            // Folia has no instant teleport: the drops are spawned again at the first block when that block is ours
            if (!VeinsRuntime.ticks(plugin).owns(at)) return;
            for (Item item : event.getItems()) {
                Item moved = at.getWorld().dropItem(at, item.getItemStack());
                moved.setVelocity(new org.bukkit.util.Vector());
            }
            event.getItems().clear();
            return;
        }
        for (Item item : event.getItems()) { item.teleport(at); item.setVelocity(new org.bukkit.util.Vector()); }
    }

    private void mine(Player player, World world, String family, Set<String> extra, List<int[]> vein, VeinMining.Options options, Location drop, int cap) {
        if (!player.isOnline() || !player.getWorld().equals(world) || player.getGameMode() != GameMode.SURVIVAL
                || !plugin.veinMining().enabled() || !player.hasPermission("vystormveins.veinmine")
                || !VeinMining.playerEnabled(player)) return;
        Regrowth regrowth = options.respectRegrowth() ? plugin.regrowth() : null;
        int mined = 0, kept = 0;
        boolean toolStop = false;
        MiningSafety.Hazard hazard = null;
        int[] stoppedAt = null;
        UUID id = player.getUniqueId();
        busy.add(id);
        if (options.collectDrops() && world.isChunkLoaded(drop.getBlockX() >> 4, drop.getBlockZ() >> 4)) collectAt.put(id, drop);
        try {
            for (int[] at : vein) {
                if (!world.isChunkLoaded(at[0] >> 4, at[2] >> 4)) break;
                Block block = world.getBlockAt(at[0], at[1], at[2]);
                if (!family.equals(Prospecting.family(block.getType().getKey().toString(), extra))) continue;
                if (plugin.denied(VeinsFlags.Key.VEIN_MINING, player, block.getLocation(), false)) continue;
                ItemStack tool = player.getInventory().getItemInMainHand();
                if (!block.isPreferredTool(tool)) break;
                if (options.protectTool() && worn(tool)) { toolStop = true; break; }
                if (regrowth != null && regrowth.lastSeed(block)) { kept++; continue; }
                hazard = MiningSafety.check(MiningSafety.world(world), at[0], at[1], at[2], world.getMaxHeight(), plugin.miningSafety());
                if (hazard != null) { stoppedAt = at; break; }
                if (mined >= cap) { plugin.sayBar(player, "batch-limit", mined); break; }
                if (player.breakBlock(block)) mined++;
            }
        } finally {
            busy.remove(id);
            collectAt.remove(id);
            Integer xp = collectedXp.remove(id);
            if (xp != null && xp > 0) world.spawn(drop, ExperienceOrb.class, orb -> orb.setExperience(xp));
        }
        if (kept > 0) plugin.say(player, "veinmine-regrowth", kept);
        if (toolStop) plugin.say(player, "veinmine-tool", mined);
        if (hazard != null) plugin.say(player, "safety-stopped", mined,
                plugin.word(player, "safety-" + hazard.name().toLowerCase(Locale.ROOT)), stoppedAt[0], stoppedAt[1], stoppedAt[2]);
    }
}
