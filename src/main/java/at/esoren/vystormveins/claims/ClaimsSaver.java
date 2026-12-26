package at.esoren.vystormveins.claims;

import at.esoren.vystormveins.platform.Ticks;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Keeps claims.yml up to date: a change schedules one save a few seconds later (more changes in between join it); the
 * snapshot is taken on the server thread (Folia: the global thread) and written off the server thread. {@link #close}
 * writes at once when the plugin stops. A write that arrives after a newer one is dropped, so an old snapshot never
 * replaces a newer file. Internal, not API.
 */
public final class ClaimsSaver {
    /** Delay between the first change and the save, in ticks (5 seconds). */
    static final long DELAY_TICKS = 100;

    private final MiningClaims claims;
    private final Path file;
    private final Ticks ticks;
    private final Consumer<String> failure;
    private final LongSupplier clock;
    private final AtomicBoolean scheduled = new AtomicBoolean();
    private final AtomicLong taken = new AtomicLong();
    private final Object writing = new Object();
    private long written;   // guarded by writing
    private volatile boolean closed;

    /** Starts listening to {@code claims}. Internal, not API. */
    public ClaimsSaver(MiningClaims claims, Path file, Ticks ticks, Consumer<String> failure, LongSupplier clock) {
        this.claims = claims;
        this.file = file;
        this.ticks = ticks;
        this.failure = failure;
        this.clock = clock;
        claims.onChange(this::changed);
    }

    private void changed() {
        if (closed || !scheduled.compareAndSet(false, true)) return;
        try {
            ticks.later(DELAY_TICKS, this::snapshot);
        } catch (RuntimeException stopping) {
            scheduled.set(false);
        }
    }

    private void snapshot() {
        scheduled.set(false);
        if (closed) return;
        String content = claims.snapshot(clock.getAsLong());
        long number = taken.incrementAndGet();
        ticks.async(() -> write(content, number));
    }

    private void write(String content, long number) {
        synchronized (writing) {
            if (number <= written) return;
            try {
                MiningClaims.write(file, content);
                written = number;
            } catch (java.io.IOException | RuntimeException error) {
                failure.accept("Could not save claims.yml: " + error);
            }
        }
    }

    /** Stops listening and writes the current claims at once (plugin stop). Internal, not API. */
    public void close() {
        closed = true;
        claims.onChange(null);
        write(claims.snapshot(clock.getAsLong()), taken.incrementAndGet());
    }
}
