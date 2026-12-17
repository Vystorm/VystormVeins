package at.esoren.vystormveins.regrowth;

import at.esoren.vystormveins.Settings;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.generation.ChunkMarks;
import at.esoren.vystormveins.generation.CoreOrigins;
import at.esoren.vystormveins.generation.Generation;
import at.esoren.vystormveins.core.EventOrder;
import at.esoren.vystormveins.mining.DeepVeins;

import Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface;
import Vystorm.vystorm_core.schedule.TaskGroup;
import Vystorm.vystorm_core.schedule.TaskGroupInterface;
import Vystorm.vystorm_core.storage.VersionedStore;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;

/** Main-thread world access; generation workers submit immutable coordinates only. Server thread only. Internal, not API. */
public final class Regrowth implements AutoCloseable {
    /** Groups generated ore cells for registration. Server thread only. */
    record Batch(String world, List<Generation.OreCell> cells) {}
    /** Holds an entry for processing. Server thread only. */
    record Entry(RegrowthState.Vein vein, RegrowthState.Cell cell) {}
    private final VeinsRuntime plugin;
    private final TaskGroup tasks;
    private final VersionedStore<RegrowthState> store;
    private final ArrayBlockingQueue<Batch> pending = new ArrayBlockingQueue<>(128);
    private final Map<String, Entry> index = new HashMap<>();
    private final ArrayDeque<RegrowthState.Vein> rotation = new ArrayDeque<>();
    private RegrowthState state;
    private volatile boolean enabled;
    private final java.util.concurrent.atomic.AtomicLong missedCells = new java.util.concurrent.atomic.AtomicLong();
    private final java.util.concurrent.atomic.AtomicLong missedDeposits = new java.util.concurrent.atomic.AtomicLong();
    private long nextOverflowReport;
    private final Map<RegrowthState.Vein, Map<UUID, Long>> warnedMiners = new HashMap<>();
    private boolean warnMiner(RegrowthState.Vein vein, UUID player) {
        long now = System.currentTimeMillis();
        var times = warnedMiners.computeIfAbsent(vein, ignored -> new HashMap<>());
        times.values().removeIf(until -> until <= now);
        return times.putIfAbsent(player, now + 30_000) == null;
    }

    /** Internal, not API. */
    public void contact(org.bukkit.event.block.BlockDamageEvent event) {
        var block = event.getBlock();
        if (!lastSeed(block)) return;
        var entry = entry(block);
        var settings = options(entry.vein.deposit);
        if (!warnMiner(entry.vein, event.getPlayer().getUniqueId())) return;
        if (RegrowthOptions.languageText(settings.message())) plugin.say(event.getPlayer(), "seed-warning", entry.vein.required());
        else if (!settings.message().isBlank()) event.getPlayer().sendMessage(settings.message()
                .replace("{minimum}", String.valueOf(entry.vein.required()))
                .replace("{remaining}", String.valueOf(entry.vein.cells.stream().filter(c -> c.state == 0).count()))
                .replace("{node}", Objects.toString(entry.vein.deposit, "")));
        if (settings.sound()) event.getPlayer().playSound(event.getPlayer().getLocation(), "minecraft:block.note_block.bass", 0.8f, 0.6f);
    }

    private volatile Set<String> worlds = Set.of();
    private long lastSave;
    private volatile RegrowthOptions defaults = new RegrowthOptions(false, 60000, true, RegrowthOptions.DEFAULT_MESSAGE);
    private volatile Map<String, RegrowthOptions> options = Map.of();
    private int maxCells;
    private static final int DEFERRED_CELLS = 8192;
    private final Set<String> deferredPositions = new HashSet<>();
    private boolean capacityChanged;
    private boolean hasExhausted;
    private boolean dirty;
    /** The tracking limit was reached and said once on the console; cleared by a reload (configure). */
    private boolean limitHit, limitReported;

    /** Internal, not API. */
    public Regrowth(VeinsRuntime plugin, AtomicFilesInterface files, TaskGroupInterface taskGroups) {
        this.plugin = plugin;
        Path path = plugin.owner.getDataFolder().toPath().resolve("regrowth.json");
        store = new VersionedStore<>(new VersionedStore.Backend() {
            public String read() {
                try {
                    return Files.exists(path) ? Files.readString(path) : null;
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
            public void write(String text) {
                try {
                    files.write(path, text.getBytes(StandardCharsets.UTF_8));
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        }, RegrowthState.class, 1, Map.of(), RegrowthState::new, null);
        // A malformed or unknown store aborts this feature; never overwrite it with an empty state.
        state = store.load();
        validate(state);
        for (var vein : state.veins) {
            addIndex(vein);
            hasExhausted |= vein.exhausted;
        }
        for (var vein : state.deferred)
            for (var cell : vein.cells) deferredPositions.add(vein.world + ":" + cell.key());
        tasks = taskGroups.of(plugin.owner, "ore-regrowth");
        tasks.timer(20, 20, this::tick);
    }
    static void validate(RegrowthState state) {
        if (state == null || state.veins == null) throw new IllegalStateException("Invalid regrowth state");
        Set<String> positions = new HashSet<>();
        if (state.deferred == null || state.exhaustedSections == null
                || state.exhaustedSections.values().stream().anyMatch(words -> words == null || words.length != 64))
            throw new IllegalStateException("Invalid regrowth sections");
        for (var vein : java.util.stream.Stream.concat(state.veins.stream(), state.deferred.stream()).toList()) {
            if (vein == null || vein.world == null || vein.cells == null || vein.cells.isEmpty()) throw new IllegalStateException("Invalid vein");
            UUID.fromString(vein.world);
            for (var cell : vein.cells) {
                Material material = cell == null ? null : Material.matchMaterial(cell.material);
                if (material == null || air(material) || cell.state < 0 || cell.state > 2
                        || !positions.add(vein.world + ":" + cell.key())) throw new IllegalStateException("Invalid or duplicate vein cell");
            }
            vein.checkSeeds();
        }
    }
    /** Internal, not API. */
    public void configure(Settings settings) {
        defaults = RegrowthOptions.defaults(plugin.owner.getConfig());
        Map<String, RegrowthOptions> overrides = new HashMap<>();
        for (var rule : settings.rules()) overrides.put(rule.id(), RegrowthOptions.read(plugin.owner.getConfig(), "deposits." + rule.id() + ".regrowth", defaults));
        options = Map.copyOf(overrides);
        enabled = plugin.owner.getConfig().getBoolean("regrowth.master", true)
                && (defaults.enabled() || options.values().stream().anyMatch(RegrowthOptions::enabled));
        worlds = settings.worlds();
        capacityChanged = true;
        maxCells = Math.clamp(plugin.owner.getConfig().getInt("regrowth.max-tracked-blocks", 100000), 100, 1000000);
        limitReported = false;
    }
    /** {@code regrowth.max-tracked-blocks} as applied (100 to 1,000,000). Internal, not API. */
    public int maxCells() {
        return maxCells;
    }
    /** Internal, not API. */
    public boolean enabled() {
        return enabled;
    }
    /** Main thread only: tracked veins, of which still renewable, and tracked original cells. Internal, not API. */
    public int[] counts() {
        drain();
        int live = (int)state.veins.stream().filter(v -> !v.exhausted).count();
        return new int[]{state.veins.size(), live, index.size()};
    }
    /** Main thread only: true when breaking this block would exhaust a renewable vein (vein mining leaves it standing). Internal, not API. */
    public boolean lastSeed(Block block) {
        drain();
        Entry entry = entry(block);
        return enabled && entry != null && options(entry.vein.deposit).enabled() && entry.vein.lastSeed(entry.cell)
                && !plugin.regrowthDenied(block.getLocation());
    }
    private RegrowthOptions options(String deposit) {
        return deposit == null || deposit.isEmpty() ? defaults : options.getOrDefault(deposit, new RegrowthOptions(false, 60000, false, ""));
    }
    /** Internal, not API. */
    public void generated(UUID world, List<Generation.OreCell> cells) {
        if (!enabled) return;
        var renewable = cells.stream().filter(c -> options(c.deposit()).enabled()).toList();
        if (!renewable.isEmpty() && (renewable.size() > 8192 || !pending.offer(new Batch(world.toString(), renewable)))) {
            missedCells.addAndGet(renewable.size());
            missedDeposits.addAndGet(renewable.stream().map(Generation.OreCell::deposit).distinct().count());
        }
    }
    private String key(String world, Block b) {
        return world + ":" + b.getX() + "," + b.getY() + "," + b.getZ();
    }
    private Entry entry(Block block) {
        return index.get(key(block.getWorld().getUID().toString(), block));
    }
    private void addIndex(RegrowthState.Vein vein) {
        for (var cell : vein.cells) index.put(vein.world + ":" + cell.key(), new Entry(vein, cell));
        if (!vein.exhausted) rotation.add(vein);
    }
    private void compactExhausted() {
        if (!hasExhausted) return;
        hasExhausted = false;
        for (var it = state.veins.iterator(); it.hasNext();) {
            var vein = it.next();
            if (!vein.exhausted) continue;
            state.compact(vein);
            for (var cell : vein.cells) index.remove(vein.world + ":" + cell.key());
            warnedMiners.remove(vein);
            it.remove();
            dirty = true;
        }
        rotation.removeIf(v -> v.exhausted);
    }

    private void backfill() {
        if (state.deferred.isEmpty()) return;
        compactExhausted();
        for (var it = state.deferred.iterator(); it.hasNext();) {
            var vein = it.next();
            if (index.size() + vein.cells.size() > maxCells || !options(vein.deposit).enabled()) continue;
            for (var cell : vein.cells) deferredPositions.remove(vein.world + ":" + cell.key());
            it.remove();
            vein.nextGrowth = System.currentTimeMillis() + options(vein.deposit).intervalMillis();
            state.veins.add(vein);
            addIndex(vein);
            dirty = true;
        }
    }

    private void drain() {
        if (enabled && capacityChanged) {
            capacityChanged = false;
            backfill();
        }
        Batch batch;
        while ((batch = pending.poll()) != null) {
            for (var vein : RegrowthState.partition(batch.world(), batch.cells())) {
                // Never reset a previously tracked position (including exhausted veins) with /apply. That is not a
                // limit: before 1.22.2 it was reported as "tracking limit reached" on every /vveins apply.
                if (vein.cells.stream().anyMatch(c -> index.containsKey(vein.world + ":" + c.key())
                        || state.retired(vein.world, c) || deferredPositions.contains(vein.world + ":" + c.key()))) continue;
                if (vein.cells.size() > 4096) {
                    missedCells.addAndGet(vein.cells.size());
                    missedDeposits.incrementAndGet();
                    continue;
                }
                if (index.size() + vein.cells.size() > maxCells) compactExhausted();
                if (index.size() + vein.cells.size() > maxCells) {
                    if (deferredPositions.size() + vein.cells.size() <= DEFERRED_CELLS) {
                        state.deferred.add(vein);
                        for (var cell : vein.cells) deferredPositions.add(vein.world + ":" + cell.key());
                        dirty = true;
                    } else {
                        missedCells.addAndGet(vein.cells.size());
                        missedDeposits.incrementAndGet();
                    }
                    limitHit = true;
                    continue;
                }
                vein.nextGrowth = System.currentTimeMillis() + options(vein.deposit).intervalMillis();
                state.veins.add(vein);
                addIndex(vein);
                dirty = true;
            }
        }
        if (missedCells.get() > 0 && System.currentTimeMillis() >= nextOverflowReport) {
            nextOverflowReport = System.currentTimeMillis() + 60_000;
            plugin.owner.getLogger().warning("Regrowth queue overflow: " + missedCells.getAndSet(0)
                    + " generated ore blocks across " + missedDeposits.getAndSet(0) + " deposits missed tracking.");
        }
        if (limitHit) {
            limitHit = false;
            // Once per start or reload: with 20 players exploring this came every second before 1.22.2.
            if (!limitReported) {
                limitReported = true;
                plugin.owner.getLogger().warning("Regrowth tracking limit reached: " + index.size() + " of " + maxCells
                        + " original blocks are tracked (regrowth.max-tracked-blocks, at most 1000000). Up to 8192 original cells wait for capacity;"
                        + " existing records are preserved. Shown once until the next start or /vveins reload.");
            }
        }
    }
    private void removed(Block block, boolean replaced) {
        removed(entry(block), replaced);
    }
    private void removed(Entry entry, boolean replaced) {
        if (entry == null || entry.vein.exhausted) return;
        if (!enabled || !options(entry.vein.deposit).enabled()) {
            entry.vein.reconcilePause = true;
            dirty = true;
            return;
        }
        if (replaced) entry.cell.state = 2;
        else if (entry.cell.state == 0) entry.cell.state = 1;
        entry.vein.checkSeeds();
        if (entry.vein.exhausted) { hasExhausted = true; capacityChanged = true; }
        dirty = true;
    }
    /**
     * Block break and place are registered by what they do (see {@link EventOrder}): ordered by Vystorm Core when it
     * is installed, plain Bukkit listeners otherwise. Both only keep the regrowth state: OBSERVE,
     * the final outcome.
     * Internal, not API.
     */
    public void handleBlockEvents(EventOrder order) {
        order.handle(BlockBreakEvent.class, EventOrder.Stage.OBSERVE, this::broken);
        order.handle(BlockPlaceEvent.class, EventOrder.Stage.OBSERVE, this::placed);
    }
    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void broken(BlockBreakEvent event) {
        if (event.isCancelled()) return;
        drain();
        removed(event.getBlock(), false);
        Entry entry = entry(event.getBlock());
        if (enabled && worlds.contains(event.getBlock().getWorld().getName()) && entry != null
                && options(entry.vein.deposit).enabled() && !plugin.regrowthDenied(event.getBlock().getLocation()) && entry.vein.cells.stream().filter(c -> c.state != 0).count() * 5 >= entry.vein.cells.size() * 4L
                && warnMiner(entry.vein, event.getPlayer().getUniqueId())) {
            entry.vein.warned = true;
            var settings = options(entry.vein.deposit);
            var player = event.getPlayer();
            long remaining = entry.vein.cells.stream().filter(c -> c.state == 0).count();
            if (RegrowthOptions.languageText(settings.message())) plugin.say(player, "regrowth-warning", entry.vein.required(), remaining, Objects.toString(entry.vein.deposit, ""));
            else if (!settings.message().isBlank()) player.sendMessage(settings.message()
                    .replace("{minimum}", String.valueOf(entry.vein.required()))
                    .replace("{remaining}", String.valueOf(entry.vein.cells.stream().filter(c -> c.state == 0).count()))
                    .replace("{node}", Objects.toString(entry.vein.deposit, "")));
            if (settings.sound()) {
                player.playSound(player.getLocation(), "minecraft:block.note_block.bass", 0.8f, 0.6f);
                UUID origin = player.getWorld().getUID();
                for (long delay : new long[]{6, 12}) tasks.later(delay, () -> {
                    if (enabled && options(entry.vein.deposit).enabled() && options(entry.vein.deposit).sound()
                            && player.isOnline() && player.getWorld().getUID().equals(origin)
                            && !plugin.regrowthDenied(event.getBlock().getLocation()))
                        player.playSound(player.getLocation(), "minecraft:block.note_block.bass", 0.8f, 0.6f);
                });
            }
            dirty = true;
        }
    }
    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void placed(BlockPlaceEvent event) {
        if (event.isCancelled() || !event.canBuild()) return;
        drain();
        removed(event.getBlockPlaced(), true);
        if (event instanceof BlockMultiPlaceEvent multi) for (var block : multi.getReplacedBlockStates()) removed(block.getBlock(), true);
    }
    /** Explosions and pistons only change the regrowth state: OBSERVE, the final outcome (see {@link EventOrder}). Internal, not API. */
    public void handleSharedEvents(EventOrder order) {
        order.handle(EntityExplodeEvent.class, EventOrder.Stage.OBSERVE, (EntityExplodeEvent event) -> exploded(event));
        order.handle(BlockExplodeEvent.class, EventOrder.Stage.OBSERVE, (BlockExplodeEvent event) -> exploded(event));
        order.handle(BlockPistonExtendEvent.class, EventOrder.Stage.OBSERVE, (BlockPistonExtendEvent event) -> piston(event));
        order.handle(BlockPistonRetractEvent.class, EventOrder.Stage.OBSERVE, (BlockPistonRetractEvent event) -> piston(event));
    }
    /* Stage OBSERVE, registered in handleSharedEvents */
    public void exploded(EntityExplodeEvent event) {
        if (!event.isCancelled()) {
            drain();
            event.blockList().forEach(b -> removed(b, false));
        }
    }
    /* Stage OBSERVE, registered in handleSharedEvents */
    public void exploded(BlockExplodeEvent event) {
        if (!event.isCancelled()) {
            drain();
            event.blockList().forEach(b -> removed(b, false));
        }
    }
    /* Stage OBSERVE, registered in handleSharedEvents */
    public void piston(BlockPistonExtendEvent event) {
        if (!event.isCancelled()) moved(event.getBlocks(), event.getDirection());
    }
    /* Stage OBSERVE, registered in handleSharedEvents */
    public void piston(BlockPistonRetractEvent event) {
        if (!event.isCancelled()) moved(event.getBlocks(), event.getDirection());
    }
    private void moved(List<Block> blocks, org.bukkit.block.BlockFace direction) {
        drain();
        for (Block block : blocks) {
            removed(block, true);
            removed(index.get(block.getWorld().getUID() + ":" + (block.getX() + direction.getModX()) + ","
                    + (block.getY() + direction.getModY()) + "," + (block.getZ() + direction.getModZ())), true);
        }
    }
    private void tick() {
        drain();
        long now = System.currentTimeMillis();
        if (enabled) {
            int budget = 8192, count = rotation.size();
            while (count-->0 && budget > 0) {
                var vein = rotation.remove();
                budget -= vein.cells.size();
                if (!vein.exhausted && now >= vein.nextGrowth) grow(vein, now);
                if (!vein.exhausted) rotation.add(vein);
            }
        }
        if (dirty && now - lastSave >= 60000) {
            store.save(state);
            dirty = false;
            lastSave = now;
        }
    }
    private void grow(RegrowthState.Vein vein, long now) {
        if (!enabled || vein.exhausted || !options(vein.deposit).enabled()) return;
        World world = Bukkit.getWorld(UUID.fromString(vein.world));
        if (world == null || !worlds.contains(world.getName())) return;
        for (var cell : vein.cells) if (!world.isChunkLoaded(cell.x>>4, cell.z>>4)) return;
        // Reconcile external changes before testing the original 10% threshold.
        for (var cell : vein.cells) {
            if (cell.state == 0 && (world.getBlockAt(cell.x, cell.y, cell.z).getType() != Material.matchMaterial(cell.material)
                    || ChunkMarks.placed(world.getBlockAt(cell.x, cell.y, cell.z)))) {
                cell.state = 2;
                dirty = true;
            }
        }
        vein.checkSeeds();
        if (vein.reconcilePause) {
            if (vein.cells.stream().filter(c -> c.state == 0).count() < vein.required()) {
                vein.nextGrowth = now + options(vein.deposit).intervalMillis();
                return;
            }
            vein.reconcilePause = false;
        }
        if (vein.exhausted) {
            hasExhausted = true;
            capacityChanged = true;
            dirty = true;
            return;
        }
        vein.nextGrowth = now + options(vein.deposit).intervalMillis();
        dirty = true;
        for (int i = 0; i < vein.cells.size(); i++) {
            int slot = Math.floorMod(vein.cursor++, vein.cells.size());
            var cell = vein.cells.get(slot);
            if (cell.state == 0) continue;
            Block block = world.getBlockAt(cell.x, cell.y, cell.z);
            if (!air(block.getType())) {
                cell.state = 2;
                continue;
            }
            if (plugin.regrowthDenied(block.getLocation())) continue;
            // Do not materialize a solid block inside an entity.
            if (!world.getNearbyEntities(new org.bukkit.util.BoundingBox(cell.x, cell.y, cell.z, cell.x + 1, cell.y + 1, cell.z + 1)).isEmpty()) continue;
            BlockSpreadEvent event = new BlockSpreadEvent(block, seedBlock(world, vein), block.getState());
            event.getNewState().setType(Material.matchMaterial(cell.material));
            plugin.owner.getServer().getPluginManager().callEvent(event);
            if (event.isCancelled() || !air(block.getType()) || event.getNewState().getType() != Material.matchMaterial(cell.material)) continue;
            block.setType(Material.matchMaterial(cell.material), false);
            if (DeepVeins.DEPOSIT.equals(vein.deposit)) CoreOrigins.record(block);
            cell.state = 0;
            warnedMiners.remove(vein);
            vein.warned = false;
            break;
        }
    }
    private Block seedBlock(World world, RegrowthState.Vein vein) {
        var seed = vein.cells.stream().filter(c -> c.state == 0).findFirst().orElseThrow();
        return world.getBlockAt(seed.x, seed.y, seed.z);
    }
    private static boolean air(Material material) {
        return material == Material.AIR || material == Material.CAVE_AIR || material == Material.VOID_AIR;
    }
    @Override public void close() {
        enabled = false;
        tasks.close();
        drain();
        if (dirty) store.save(state);
    }
}
