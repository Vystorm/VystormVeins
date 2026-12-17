package at.esoren.vystormveins.generation;

import at.esoren.vystormveins.Feature;
import at.esoren.vystormveins.Settings;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.VeinsSettings;
import at.esoren.vystormveins.core.EventOrder;
import at.esoren.vystormveins.regrowth.Regrowth;

import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import org.bukkit.generator.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/** Manages chunk population and preview confirmation on the server thread only. Population uses the supplied region on any thread. Internal, not API. */
public final class GenerationService {
    private final VeinsRuntime runtime;

    /** Internal, not API. */
    public GenerationService(VeinsRuntime runtime) { this.runtime = runtime; }

    private final Map<UUID, Preview> previews = new java.util.concurrent.ConcurrentHashMap<>();
    private final CoreOrigins coreOrigins = new CoreOrigins();
    private final LongAdder generated = new LongAdder(), placed = new LongAdder();
    private final BlockPopulator populator = new BlockPopulator() {
        public void populate(WorldInfo info, Random ignored, int x, int z, LimitedRegion region) {
            Settings snapshot = runtime.settings();
            if (snapshot == null || !runtime.on(Feature.GENERATION) || !snapshot.worlds().contains(info.getName())) return;
            Generation.Result result = Generation.run(Generation.region(region, info.getMinHeight(), info.getMaxHeight()),
                    info.getSeed(), x, z, snapshot, false, cells -> {
                        coreOrigins.generated(info.getUID(), x, z, cells);
                        Regrowth tracker = runtime.regrowth();
                        if (tracker != null) tracker.generated(info.getUID(), cells);
                    });
            generated.increment();
            placed.add(result.placed());
        }
    };
    /** Binds a generation plan to its world, settings and deadline. Any thread. Internal, not API. */
    public record Preview(UUID world, int x, int z, Settings settings, long expires, Generation.Plan plan) {
        /** Internal, not API. */
        public Preview(UUID world, int x, int z, Settings settings, long expires) {
            this(world, x, z, settings, expires, null);
        }
    }

    /** Internal, not API. */
    public void handleChunks(EventOrder eventOrder) {
        eventOrder.handle(org.bukkit.event.world.ChunkLoadEvent.class, EventOrder.Stage.OBSERVE, e -> {
            if (e.isNewChunk() || coreOrigins.waiting(e.getChunk())) coreOrigins.populated(e.getChunk());
        });
        eventOrder.handle(org.bukkit.event.world.ChunkPopulateEvent.class, EventOrder.Stage.OBSERVE, e -> coreOrigins.populated(e.getChunk()));
    }

    /** Internal, not API. */
    public void attach(World world) {
        if (!world.getPopulators().contains(populator)) world.getPopulators().add(populator);
    }

    /** Internal, not API. */
    public long generated() { return generated.sum(); }
    /** Internal, not API. */
    public long placed() { return placed.sum(); }
    /** Internal, not API. */
    public void forget(UUID id) { previews.remove(id); }
    /** Internal, not API. */
    public void clear() { previews.clear(); }

    /** Internal, not API. */
    public void stop() {
        // Paper may iterate the populator list during shutdown: do not edit it while stopping.
        runtime.owner.getServer().getWorlds().forEach(w -> w.getPopulators().remove(populator));
        previews.clear();
    }

    private java.util.function.Predicate<Generation.Position> editable(Player player, int x, int z) {
        var world = player.getWorld();
        java.util.function.Predicate<Generation.Position> area = runtime.core() == null ? p -> true : runtime.core().editable(runtime, player, x, z);
        return p -> {
            if (!area.test(p)) return false;
            var block = world.getBlockAt(p.x(), p.y(), p.z());
            return !ChunkMarks.placed(block) && !(block.getState() instanceof org.bukkit.block.TileState);
        };
    }

    /** Internal, not API. */
    public void preview(Player player, boolean menu) {
        if (runtime.off(player, Feature.CHUNK_PREVIEW)) return;
        runtime.guarded(player, () -> {
            World w = player.getWorld();
            int x = player.getLocation().getBlockX() >> 4, z = player.getLocation().getBlockZ() >> 4;
            if (!runtime.settings().worlds().contains(w.getName()) || !w.isChunkLoaded(x, z)) {
                runtime.say(player, "world-disabled");
                return;
            }
            Map<String, Integer> materials = new java.util.TreeMap<>();
            Generation.Plan plan = Generation.plan(Generation.world(w), w.getSeed(), x, z, runtime.settings(), materials::putAll, editable(player, x, z));
            var result = plan.result();
            Preview preview = new Preview(w.getUID(), x, z, runtime.settings(), System.nanoTime() + 30_000_000_000L, plan);
            previews.put(player.getUniqueId(), preview);
            if (w.getChunkAt(x, z).getInhabitedTime() > 0) runtime.say(player, "preview-inhabited");
            runtime.say(player, "preview", x, z, result.removed(), result.placed());
            materials.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                    .limit(8).forEach(entry -> runtime.say(player, "preview-material", entry.getKey(), entry.getValue()));
            if (materials.size() > 8) runtime.say(player, "preview-material-more", materials.size() - 8);
            if (menu && runtime.oreMapMenu() != null)
                runtime.oreMapMenu().confirmPreview(player, preview, result.removed(), result.placed());
        });
    }
    /** Internal, not API. */
    public void finishPreview(Player player, Preview expected, boolean applyChanges) {
        if (!player.hasPermission("vystormveins.admin")) { runtime.say(player, "denied"); return; }
        if (previews.get(player.getUniqueId()) != expected) { runtime.say(player, "preview-needed"); return; }
        if (applyChanges) runtime.apply(player); else runtime.cancel(player);
    }

    /** Internal, not API. */
    public void cancel(Player player) {
        if (runtime.off(player, Feature.CHUNK_PREVIEW)) return;
        runtime.guarded(player, () -> {
            if (previews.remove(player.getUniqueId()) == null) {
                runtime.say(player, "no-preview");
                return;
            }
            runtime.say(player, "cancelled");
        });
    }
    /** Internal, not API. */
    public void apply(Player player) {
        if (runtime.off(player, Feature.CHUNK_PREVIEW)) return;
        runtime.guarded(player, () -> {
            Preview p = previews.remove(player.getUniqueId());
            if (p != null && System.nanoTime() > p.expires) {
                runtime.say(player, "preview-expired");
                return;
            }
            if (p == null || System.nanoTime() > p.expires || p.settings != runtime.settings() || !player.getWorld().getUID().equals(p.world)
                    || player.getLocation().getBlockX() >> 4 != p.x || player.getLocation().getBlockZ() >> 4 != p.z
                    || !player.getWorld().isChunkLoaded(p.x, p.z)) {
                        runtime.say(player, "preview-needed");
                        return;
                    }
            var world = Generation.world(player.getWorld());
            if (!p.plan.matches(world) || !p.plan.changes().stream().map(Generation.Change::at).allMatch(editable(player, p.x, p.z))) { runtime.say(player, "preview-needed"); return; }
            try {
                var directory = runtime.owner.getDataFolder().toPath().resolve("regeneration-history");
                java.nio.file.Files.createDirectories(directory);
                var backup = new org.bukkit.configuration.file.YamlConfiguration();
                backup.set("world", p.world.toString());
                backup.set("actor", player.getUniqueId().toString());
                backup.set("changes", p.plan.changes().stream().map(c -> {
                    var at = c.at();
                    var original = player.getWorld().getBlockAt(at.x(), at.y(), at.z()).getBlockData().getAsString();
                    return at.x() + " " + at.y() + " " + at.z() + " " + original + " " + c.replacement();
                }).toList());
                backup.save(java.nio.file.Files.createTempFile(directory, "chunk-" + p.x + "-" + p.z + "-", ".yml").toFile());
            } catch (java.io.IOException failure) {
                runtime.owner.getLogger().severe("Could not save regeneration backup: " + VeinsSettings.reason(failure));
                runtime.say(player, "failed");
                return;
            }
            p.plan.apply(world);
            CoreOrigins.applied(player.getWorld().getChunkAt(p.x, p.z), p.plan);
            if (runtime.regrowth() != null) runtime.regrowth().generated(p.world, p.plan.ores());
            var result = p.plan.result();
            runtime.say(player, "applied", result.removed(), result.placed());
        });
    }
}
