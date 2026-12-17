package at.esoren.vystormveins.platform;

import java.lang.reflect.Method;
import java.util.function.Consumer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;

/**
 * {@link Ticks} without Vystorm Core. Paper, Purpur and Spigot: Bukkit's scheduler, as before. Folia (no Bukkit
 * scheduler there): Folia's global, region, entity and async schedulers. They are reached by reflection, so the jar
 * keeps linking on Spigot, which does not have them.
 * Server thread only. Internal, not API.
 */
public final class PlainTicks implements Ticks {
    static final boolean FOLIA = detect();

    private static boolean detect() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer", false, PlainTicks.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    private final Plugin plugin;

    /** Internal, not API. */
    public PlainTicks(Plugin plugin) { this.plugin = plugin; }

    @Override public void now(Runnable action) {
        if (FOLIA) folia("getGlobalRegionScheduler", "run", null, action, 0);
        else plugin.getServer().getScheduler().runTask(plugin, action);
    }

    @Override public void later(long delay, Runnable action) {
        if (FOLIA) folia("getGlobalRegionScheduler", "runDelayed", null, action, Math.max(1, delay));
        else plugin.getServer().getScheduler().runTaskLater(plugin, action, delay);
    }

    @Override public void entity(Entity entity, Runnable action) { entityLater(entity, 0, action); }

    @Override public void entityLater(Entity entity, long delay, Runnable action) {
        if (!FOLIA) {
            // as before Folia support: the callers check that their player is still online
            if (delay <= 0) plugin.getServer().getScheduler().runTask(plugin, action);
            else plugin.getServer().getScheduler().runTaskLater(plugin, action, delay);
            return;
        }
        try {
            Object scheduler = entity.getClass().getMethod("getScheduler").invoke(entity);
            Consumer<Object> task = ignored -> action.run();
            if (delay <= 0) find(scheduler, "run", 3).invoke(scheduler, plugin, task, null);
            else find(scheduler, "runDelayed", 4).invoke(scheduler, plugin, task, null, Math.max(1, delay));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Folia entity scheduler unavailable", failure);
        }
    }

    @Override public void region(Location at, Runnable action) {
        if (FOLIA) folia("getRegionScheduler", "run", at, action, 0);
        else plugin.getServer().getScheduler().runTask(plugin, action);
    }

    @Override public void async(Runnable action) {
        if (FOLIA) folia("getAsyncScheduler", "runNow", null, action, 0);
        else plugin.getServer().getScheduler().runTaskAsynchronously(plugin, action);
    }

    @Override public void teleport(Entity entity, Location to) {
        if (!FOLIA) { entity.teleport(to); return; }
        try { entity.getClass().getMethod("teleportAsync", Location.class).invoke(entity, to); }
        catch (ReflectiveOperationException failure) { throw new IllegalStateException("teleportAsync unavailable", failure); }
    }

    @Override public boolean owns(Location at) {
        if (!FOLIA) return Bukkit.isPrimaryThread();
        try { return (Boolean) Bukkit.class.getMethod("isOwnedByCurrentRegion", Location.class).invoke(null, at); }
        catch (ReflectiveOperationException failure) { return false; }
    }

    /** Bukkit (and Folia) cancel a disabled plugin's tasks themselves. */
    @Override public void close() { }

    /** Calls {@code Bukkit.getServer().<getter>().<method>(plugin, [location,] consumer[, delay])} on Folia. */
    private void folia(String getter, String method, Location at, Runnable action, long delay) {
        try {
            Object server = Bukkit.getServer();
            Object scheduler = server.getClass().getMethod(getter).invoke(server);
            Consumer<Object> task = ignored -> action.run();
            int arity = (at == null ? 2 : 3) + (delay > 0 ? 1 : 0);
            Method call = find(scheduler, method, arity);
            if (at == null && delay > 0) call.invoke(scheduler, plugin, task, delay);
            else if (at == null) call.invoke(scheduler, plugin, task);
            else if (delay > 0) call.invoke(scheduler, plugin, at, task, delay);
            else call.invoke(scheduler, plugin, at, task);
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("Folia scheduler " + getter + "." + method + " unavailable", failure);
        }
    }

    private static Method find(Object target, String name, int arity) throws NoSuchMethodException {
        for (Class<?> type : target.getClass().getInterfaces())
            for (Method m : type.getMethods()) if (m.getName().equals(name) && m.getParameterCount() == arity) return m;
        for (Method m : target.getClass().getMethods()) if (m.getName().equals(name) && m.getParameterCount() == arity) { m.setAccessible(true); return m; }
        throw new NoSuchMethodException(name + "/" + arity);
    }
}
