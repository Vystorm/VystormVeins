package at.esoren.vystormveins.generation;

import at.esoren.vystormveins.journal.MiningJournal;

import java.util.BitSet;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

/** Sparse chunk sections. Each populated section uses at most 64 longs. Server thread only. Internal, not API. */
public final class ChunkMarks {
    private ChunkMarks() {}

    private static NamespacedKey key(String ledger, int position) {
        return new NamespacedKey("vystormveins", ledger + "_" + (position >> 12));
    }

    /** Internal, not API. */
    public static boolean has(PersistentDataContainer data, String ledger, int position) {
        long[] words = data.get(key(ledger, position), PersistentDataType.LONG_ARRAY);
        int bit = position & 4095;
        return words != null && (bit >> 6) < words.length && (words[bit >> 6] & (1L << bit)) != 0;
    }

    /** Internal, not API. */
    public static void set(PersistentDataContainer data, String ledger, int position, boolean value) {
        var key = key(ledger, position);
        var stored = data.get(key, PersistentDataType.LONG_ARRAY);
        if (!value && stored == null) return;
        BitSet bits = stored == null ? new BitSet() : BitSet.valueOf(stored);
        bits.set(position & 4095, value);
        if (bits.isEmpty()) data.remove(key);
        else data.set(key, PersistentDataType.LONG_ARRAY, bits.toLongArray());
    }

    /** Internal, not API. */
    public static boolean placed(Block block) {
        return block.getChunk() != null && has(block.getChunk().getPersistentDataContainer(), "placed", MiningJournal.coordinate(block));
    }

    /** Internal, not API. */
    public static void placed(Block block, boolean value) {
        set(block.getChunk().getPersistentDataContainer(), "placed", MiningJournal.coordinate(block), value);
    }
}
