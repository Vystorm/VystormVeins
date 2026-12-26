package at.esoren.vystormveins.claims;

import static org.junit.jupiter.api.Assertions.*;

import at.esoren.vystormveins.platform.Ticks;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** claims.yml is written soon after a change (debounced, off the server thread) and once more when the plugin stops. */
class ClaimsSaverTest {
    private static final UUID WORLD = UUID.randomUUID(), OWNER = UUID.randomUUID();
    @TempDir Path folder;

    /** Ticks that only queue: the test runs the delayed (server thread) and async (file) work by hand. */
    static final class QueuedTicks implements Ticks {
        final ArrayDeque<Runnable> later = new ArrayDeque<>(), async = new ArrayDeque<>();
        final List<Long> delays = new ArrayList<>();
        @Override public void now(Runnable action) { later.add(action); }
        @Override public void later(long delay, Runnable action) { delays.add(delay); later.add(action); }
        @Override public void entity(Entity entity, Runnable action) { throw new UnsupportedOperationException(); }
        @Override public void entityLater(Entity entity, long delay, Runnable action) { throw new UnsupportedOperationException(); }
        @Override public void region(Location at, Runnable action) { throw new UnsupportedOperationException(); }
        @Override public void async(Runnable action) { async.add(action); }
        @Override public void teleport(Entity entity, Location to) { throw new UnsupportedOperationException(); }
        @Override public boolean owns(Location at) { return true; }
        @Override public void close() {}
    }

    private static MiningClaims restored(Path file) throws Exception {
        MiningClaims claims = new MiningClaims();
        claims.load(file, 0);
        return claims;
    }

    @Test void changesAreSavedOnceAfterADelayOffTheServerThread() throws Exception {
        Path file = folder.resolve("claims.yml");
        MiningClaims claims = new MiningClaims();
        QueuedTicks ticks = new QueuedTicks();
        ClaimsSaver saver = new ClaimsSaver(claims, file, ticks, message -> fail(message), () -> 0L);

        claims.claim(OWNER, "Owner", WORLD, "iron", List.of(1L, 2L, 3L), 0, Long.MAX_VALUE);
        claims.mined(WORLD, 3L);
        assertEquals(1, ticks.later.size(), "two changes, one scheduled save");
        assertTrue(ticks.delays.getFirst() > 0);
        assertFalse(Files.exists(file), "nothing is written right away");

        ticks.later.poll().run();
        assertFalse(Files.exists(file), "the snapshot is taken on the server thread, the file is written async");
        assertEquals(1, ticks.async.size());
        ticks.async.poll().run();
        assertEquals(2, restored(file).of(OWNER, 1).orElseThrow().blocks().size());

        claims.release(OWNER);
        assertEquals(1, ticks.later.size(), "the next change schedules again");
        ticks.later.poll().run();
        ticks.async.poll().run();
        assertTrue(restored(file).of(OWNER, 1).isEmpty());
    }

    @Test void stopWritesAtOnceAndALateOlderWriteDoesNotOverwriteIt() throws Exception {
        Path file = folder.resolve("claims.yml");
        MiningClaims claims = new MiningClaims();
        QueuedTicks ticks = new QueuedTicks();
        ClaimsSaver saver = new ClaimsSaver(claims, file, ticks, message -> fail(message), () -> 0L);

        claims.claim(OWNER, "Owner", WORLD, "iron", List.of(1L, 2L), 0, Long.MAX_VALUE);
        ticks.later.poll().run();                  // snapshot with two blocks, write still queued
        claims.mined(WORLD, 2L);
        saver.close();                             // stop(): written at once with one block
        assertEquals(1, restored(file).of(OWNER, 1).orElseThrow().blocks().size());
        ticks.async.poll().run();                  // the older write arrives late
        assertEquals(1, restored(file).of(OWNER, 1).orElseThrow().blocks().size(), "the older snapshot is dropped");
        while (!ticks.later.isEmpty()) ticks.later.poll().run();   // a save scheduled before stop does nothing
        assertTrue(ticks.async.isEmpty());
        claims.claim(OWNER, "Owner", WORLD, "iron", List.of(5L), 0, Long.MAX_VALUE);
        assertTrue(ticks.later.isEmpty(), "nothing is scheduled after stop");
    }
}
