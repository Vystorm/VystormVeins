package at.esoren.vystormveins.generation;

import at.esoren.vystormveins.journal.MiningJournal;
import at.esoren.vystormveins.mining.DeepVeins;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.bukkit.Chunk;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.persistence.PersistentDataType;

/** Population workers hand off coordinates. Only the server thread accesses chunk data. Server thread only. Internal, not API. */
public final class CoreOrigins {
    /** Identifies a tracked location or area flag. Any thread. */
    private record Key(UUID world, int x, int z) {}
    private static final NamespacedKey KNOWN = new NamespacedKey("vystormveins", "core_origins_known");
    private final ConcurrentHashMap<Key,List<Integer>> generated = new ConcurrentHashMap<>();

    /** Internal, not API. */
    public void generated(UUID world, int x, int z, List<Generation.OreCell> cells) {
        var positions = positions(cells);
        if (!positions.isEmpty()) generated.put(new Key(world, x, z), positions);
    }

    private static List<Integer> positions(List<Generation.OreCell> cells) {
        return cells.stream().filter(c -> DeepVeins.DEPOSIT.equals(c.deposit()))
                .map(c -> (c.y() << 8) | ((c.x() & 15) << 4) | (c.z() & 15)).toList();
    }

    boolean waiting(Chunk chunk) {
        return generated.containsKey(new Key(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ()));
    }

    /** Internal, not API. */
    public void populated(Chunk chunk) {
        var positions = generated.remove(new Key(chunk.getWorld().getUID(), chunk.getX(), chunk.getZ()));
        var data = chunk.getPersistentDataContainer();
        if (positions != null) for (int position : positions) ChunkMarks.set(data, "core", position, true);
        data.set(KNOWN, PersistentDataType.BYTE, (byte) 1);
    }

    static void applied(Chunk chunk, Generation.Plan plan) {
        var data = chunk.getPersistentDataContainer();
        if (!data.has(KNOWN, PersistentDataType.BYTE)) return;
        for (var change : plan.changes()) {
            var p = change.at();
            ChunkMarks.set(data, "core", (p.y() << 8) | ((p.x() & 15) << 4) | (p.z() & 15), false);
        }
        for (int position : positions(plan.ores())) ChunkMarks.set(data, "core", position, true);
    }

    /** Internal, not API. */
    public static boolean eligible(Block block) {
        var chunk = block.getChunk();
        if (chunk == null) return true;
        var data = chunk.getPersistentDataContainer();
        return !data.has(KNOWN, PersistentDataType.BYTE) || ChunkMarks.has(data, "core", MiningJournal.coordinate(block));
    }

    /** Internal, not API. */
    public static boolean recorded(Block block) {
        var chunk = block.getChunk();
        return chunk != null && ChunkMarks.has(chunk.getPersistentDataContainer(), "core", MiningJournal.coordinate(block));
    }

    /** Internal, not API. */
    public static void record(Block block) {
        ChunkMarks.set(block.getChunk().getPersistentDataContainer(), "core", MiningJournal.coordinate(block), true);
    }

    /** Internal, not API. */
    public static void forget(Block block) {
        var chunk = block.getChunk();
        if (recorded(block))
            ChunkMarks.set(chunk.getPersistentDataContainer(), "core", MiningJournal.coordinate(block), false);
    }
}
