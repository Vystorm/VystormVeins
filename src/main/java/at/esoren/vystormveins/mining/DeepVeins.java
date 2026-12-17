package at.esoren.vystormveins.mining;

import at.esoren.vystormveins.Settings;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.generation.ChunkMarks;
import at.esoren.vystormveins.generation.CoreOrigins;
import at.esoren.vystormveins.core.EventOrder;
import at.esoren.vystormveins.core.VeinsFlags;

import java.util.*;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;

/**
 * Deep veins: rare, large veins far down (generated as the extra deposit {@code deep-vein}) whose core blocks can only
 * be mined while enough players are close together. Every miner nearby shares the reward: each gets the configured XP
 * for each core block. Core blocks a player placed are ordinary blocks (remembered in the chunk). Server thread.
 * Server thread only. Internal, not API.
 */
public final class DeepVeins {
    /** Generated deposit id. Internal, not API. */
    public static final String DEPOSIT = "deep-vein";

    /** Holds the effective feature options. Any thread. Internal, not API. */
    public record Options(boolean enabled, Set<String> cores, int maxY, int players, int radius, int xp) {
        /** Internal, not API. */
        public static Options read(ConfigurationSection config) {
            Set<String> cores = new HashSet<>();
            Object value = config.get("deep-veins.core-blocks");
            if (value != null && (!(value instanceof List<?> list) || list.stream().anyMatch(entry -> !(entry instanceof String))))
                throw new IllegalArgumentException("deep-veins.core-blocks: expected a list of block names, got " + value);
            for (String name : config.getStringList("deep-veins.core-blocks")) {
                Material material = Material.matchMaterial(name);
                if (material == null || !material.isBlock() || material.isAir() || material.isLegacy())
                    throw new IllegalArgumentException("deep-veins.core-blocks: unknown core block " + name);
                cores.add(material.getKey().toString());
            }
            return new Options(config.getBoolean("deep-veins.enabled", true), Set.copyOf(cores),
                    config.getInt("deep-veins.max-y", -40), Math.clamp(config.getInt("deep-veins.players", 3), 1, 16),
                    Math.clamp(config.getInt("deep-veins.radius", 12), 2, 48), Math.clamp(config.getInt("deep-veins.xp-per-block", 15), 0, 1000));
        }
    }

    /** Adds the generated deep vein to {@code rules} when enabled and no deposit uses its id yet. Internal, not API. */
    public static void addRule(ConfigurationSection config, List<at.esoren.vystormveins.engine.VeinRule> rules, java.util.function.UnaryOperator<String> material) {
        if (!config.getBoolean("deep-veins.enabled", true) || rules.stream().anyMatch(r -> r.id().equals(DEPOSIT))) return;
        ConfigurationSection vein = config.getConfigurationSection("deep-veins.vein");
        if (vein == null) return;
        Set<String> hosts = new HashSet<>();
        for (String host : vein.getStringList("hosts")) hosts.add(material.apply(host));
        if (hosts.isEmpty()) return;
        String ore = material.apply(vein.getString("ore", "minecraft:ancient_debris"));
        rules.add(new at.esoren.vystormveins.engine.VeinRule(DEPOSIT, ore, null, hosts, Set.of(), vein.getInt("min-y", -64),
                vein.getInt("max-y", -48), 1, vein.getInt("size", 24), vein.getDouble("chance", 0.01)));
    }

    /** 1.18.0 shipped size 48 / chance 0.02 (too generous per find); untouched values move to 24 / 0.01. Internal, not API. */
    public static boolean migrateDefaults(ConfigurationSection config) {
        if (config.getInt("deep-veins.vein.size", -1) != 48 || Math.abs(config.getDouble("deep-veins.vein.chance", -1) - 0.02) > 1e-9) return false;
        config.set("deep-veins.vein.size", 24);
        config.set("deep-veins.vein.chance", 0.01);
        return true;
    }

    /** How many more miners are needed: 0 when {@code nearby} (including the breaker) is enough. */
    static int missing(int nearby, int required) { return Math.max(0, required - Math.max(0, nearby)); }

    private final VeinsRuntime plugin;
    private Options options;

    /** Internal, not API. */
    public DeepVeins(VeinsRuntime plugin) { this.plugin = plugin; apply(); }

    /** Internal, not API. */
    public void apply() { options = Options.read(plugin.owner.getConfig()); }
    /** Internal, not API. */
    public Options options() { return options; }

    private boolean core(Block block) {
        Settings settings = plugin.settings();
        return options.enabled() && settings != null && settings.worlds().contains(block.getWorld().getName())
                && block.getY() <= options.maxY() && options.cores().contains(block.getType().getKey().toString())
                && !ChunkMarks.placed(block) && CoreOrigins.eligible(block);
    }

    /**
     * Block break and place are registered by what they do (see {@link EventOrder}): ordered by Vystorm Core when it
     * is installed, plain Bukkit listeners otherwise. A deep vein core with too few
     * miners nearby is refused in ADJUST (a rule of this plugin, not a protection); the shared experience and the
     * player-placed cores follow the final outcome in OBSERVE.
     * Internal, not API.
     */
    public void handleBlockEvents(EventOrder order) {
        order.handle(BlockPlaceEvent.class, EventOrder.Stage.OBSERVE, this::place);
        order.handle(BlockBreakEvent.class, EventOrder.Stage.ADJUST, this::mine);
        order.handle(BlockBreakEvent.class, EventOrder.Stage.OBSERVE, this::mined);
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}. */
    public void place(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        CoreOrigins.forget(block);
        ChunkMarks.placed(block, true);
        if (event instanceof org.bukkit.event.block.BlockMultiPlaceEvent multi)
            for (var state : multi.getReplacedBlockStates()) ChunkMarks.placed(state.getBlock(), true);
    }

    /** Stage ADJUST, registered in {@link #handleBlockEvents}: a deep vein core needs enough miners nearby. */
    public void mine(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (!core(block)) return;
        Player breaker = event.getPlayer();
        if (breaker.getGameMode() == GameMode.CREATIVE
                || plugin.denied(VeinsFlags.Key.DEEP_VEINS, breaker, block.getLocation(), true)) return;
        List<Player> team = team(block, breaker);
        int missing = missing(team.size(), options.players());
        if (missing > 0) {
            event.setCancelled(true);
            plugin.sayBar(breaker, "deep-needs", options.players(), team.size(), missing);
        }
    }

    /** Internal, not API. */
    public void contact(org.bukkit.event.block.BlockDamageEvent event) {
        Block block = event.getBlock();
        Player player = event.getPlayer();
        if (!core(block) || player.getGameMode() == GameMode.CREATIVE
                || plugin.denied(VeinsFlags.Key.DEEP_VEINS, player, block.getLocation(), false)) return;
        int nearby = team(block, player).size();
        if (nearby < options.players()) plugin.sayBar(player, "core-contact", options.players(), options.radius(), nearby);
    }

    /** The breaker and every player close enough to count. */
    private List<Player> team(Block block, Player breaker) {
        List<Player> team = nearby(block.getLocation().add(0.5, 0.5, 0.5));
        if (!team.contains(breaker)) team.add(breaker);
        return team;
    }

    /**
     * Stage OBSERVE, registered in {@link #handleBlockEvents}: the break really happens. The team shares the
     * experience of a core; any other block is no longer remembered as a player-placed core.
     */
    public void mined(BlockBreakEvent event) {
        Block block = event.getBlock();
        boolean wasCore = core(block);
        CoreOrigins.forget(block);
        if (!wasCore) {
            if (ChunkMarks.placed(block)) ChunkMarks.placed(block, false);
            return;
        }
        Player breaker = event.getPlayer();
        if (breaker.getGameMode() == GameMode.CREATIVE
                || plugin.denied(VeinsFlags.Key.DEEP_VEINS, breaker, block.getLocation(), false)) return;
        List<Player> team = team(block, breaker);
        // only if the rule in mine() was met; another plugin may have let the break through against it
        if (missing(team.size(), options.players()) > 0) return;
        if (options.xp() == 0) return;
        for (Player miner : team) {
            miner.giveExp(options.xp());
            plugin.queueReward(miner, options.xp());
        }

    }

    private List<Player> nearby(Location at) {
        double r2 = (double) options.radius() * options.radius();
        List<Player> out = new ArrayList<>();
        for (Player p : at.getWorld().getPlayers())
            if (p.getGameMode() != GameMode.SPECTATOR && !p.isDead() && p.getLocation().distanceSquared(at) <= r2) out.add(p);
        return out;
    }
}
