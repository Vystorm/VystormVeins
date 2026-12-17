package at.esoren.vystormveins;

import at.esoren.vystormveins.core.CoreLink;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.event.*;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.List;

/** Gates optional Core support and delegates Bukkit callbacks on the server thread only. */
public final class VeinsPlugin extends JavaPlugin implements Listener, TabExecutor {
    private final VeinsRuntime runtime = new VeinsRuntime(this);

    @Override public void onEnable() { runtime.start(connectCore()); }

    /** Core version the optional Core features need; a plain constant so that this class links without Core. */
    static final String REQUIRED_CORE = "0.84.0";
    /**
     * Vystorm Core is a soft dependency: without Core, or with a Core that is too old for the managers, the
     * Core-based features stay off and the plugin keeps running.
     */
    private CoreLink connectCore() {
        if (!getServer().getPluginManager().isPluginEnabled("vystorm_core")) return null;
        try {
            return CoreLink.connect(this);
        } catch (RuntimeException | LinkageError unusable) {
            // A Core so old that it has no CoreApi at all, or one that is not running.
            getLogger().warning("Vystorm Core is installed but cannot be used (" + unusable + "); the Core features of VystormVeins need Vystorm Core "
                    + REQUIRED_CORE + " or newer and are switched off.");
            return null;
        }
    }

    public void join(PlayerJoinEvent event) {
        runtime.join(event);
    }

    public void worldInit(WorldInitEvent event) {
        runtime.worldInit(event);
    }

    public void quit(PlayerQuitEvent event) {
        runtime.quit(event);
    }

    public void claimVein(org.bukkit.event.player.PlayerInteractEvent event) {
        runtime.claimVein(event);
    }

    public void claimedBreak(org.bukkit.event.block.BlockBreakEvent event) {
        runtime.claimedBreak(event);
    }

    public void claimMined(org.bukkit.event.block.BlockBreakEvent event) {
        runtime.claimMined(event);
    }

    public void prospect(org.bukkit.event.player.PlayerInteractEvent event) {
        runtime.prospect(event);
    }

    public void changedWorld(PlayerChangedWorldEvent event) {
        runtime.changedWorld(event);
    }

    @Override public void onDisable() {
        runtime.stop();
    }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        return runtime.onCommand(sender, command, label, args);
    }

    @Override public java.io.InputStream getResource(String name) {
        return runtime.getResource(name);
    }

    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return runtime.onTabComplete(sender, command, alias, args);
    }

    java.io.InputStream bundledResource(String name) { return super.getResource(name); }
}
