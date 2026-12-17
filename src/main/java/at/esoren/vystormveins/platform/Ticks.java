package at.esoren.vystormveins.platform;

import org.bukkit.Location;
import org.bukkit.entity.Entity;

/**
 * Where VystormVeins runs its later work. With Vystorm Core it is Core's task group ({@link CoreLink#ticks}); without
 * Core it is {@link PlainTicks}: Bukkit's scheduler on Paper, Purpur and Spigot, Folia's own schedulers on Folia. On
 * Folia every region ticks on its own thread: work about a player goes to {@link #entity}, about a block to
 * {@link #region}; {@link #now} and {@link #later} run on the global thread and never touch players or blocks there.
 * Server thread only. Internal, not API.
 */
public interface Ticks {
    /** Next tick on the main thread (Folia: the global region thread). */
    void now(Runnable action);

    /** After {@code delay} ticks on the main thread (Folia: the global region thread). */
    void later(long delay, Runnable action);

    /** Next tick on the thread that owns the entity; nothing when it is gone by then. */
    void entity(Entity entity, Runnable action);

    /** After {@code delay} ticks on the thread that owns the entity; nothing when it is gone by then. */
    void entityLater(Entity entity, long delay, Runnable action);

    /** Next tick on the thread that owns this block's chunk. */
    void region(Location at, Runnable action);

    /** Off the server threads (files). */
    void async(Runnable action);

    /** Moves an entity: at once where the server can, on Folia through its asynchronous teleport. */
    void teleport(Entity entity, Location to);

    /** This thread may touch the block at {@code at} now (always on the main thread; Folia: its region's thread). */
    boolean owns(Location at);

    /** Stops the timers and later work this plugin started here. */
    void close();

    /** True on Folia (regions with their own threads). */
    static boolean folia() { return PlainTicks.FOLIA; }
}
