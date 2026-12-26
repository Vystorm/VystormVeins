package at.esoren.vystormveins;

import at.esoren.vystormveins.claims.ClaimListener;
import at.esoren.vystormveins.claims.ClaimsSaver;
import at.esoren.vystormveins.claims.MiningClaims;
import at.esoren.vystormveins.command.StandaloneCommands;
import at.esoren.vystormveins.generation.Generation;
import at.esoren.vystormveins.generation.GenerationService;
import at.esoren.vystormveins.core.CoreLink;
import at.esoren.vystormveins.core.EventOrder;
import at.esoren.vystormveins.platform.PlainTicks;
import at.esoren.vystormveins.platform.Ticks;
import at.esoren.vystormveins.core.VeinsFlags;
import at.esoren.vystormveins.journal.JournalRankings;
import at.esoren.vystormveins.journal.MiningJournal;
import at.esoren.vystormveins.language.VeinsTexts;
import at.esoren.vystormveins.mining.DeepVeins;
import at.esoren.vystormveins.mining.MiningSafety;
import at.esoren.vystormveins.mining.VeinMiner;
import at.esoren.vystormveins.mining.VeinMining;
import at.esoren.vystormveins.oremap.OreMap;
import at.esoren.vystormveins.oremap.menu.OreMapMenu;
import at.esoren.vystormveins.prospecting.Prospecting;
import at.esoren.vystormveins.prospecting.ProspectingListener;
import at.esoren.vystormveins.regrowth.Regrowth;
import at.esoren.vystormveins.regrowth.RegrowthOptions;

import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;

/** Coordinates configured features and lifecycle on the server thread only. Internal, not API. */
public final class VeinsRuntime implements Listener {
    /** Internal, not API. */
    public final VeinsPlugin owner;

    VeinsRuntime(VeinsPlugin owner) { this.owner = owner; }

    private VeinsTexts texts;
    /** The link to Vystorm Core; null without Core or with a Core older than 0.64.0 (Core features off). */
    private CoreLink core;
    /** Later work: Core's task group, or Bukkit's/Folia's schedulers without Core. */
    private volatile Ticks ticks;

    /** The plugin's {@link Ticks}; also for a plugin object without them yet (tests). Internal, not API. */
    public static Ticks ticks(VeinsRuntime plugin) {
        Ticks own = plugin.ticks();
        return own != null ? own : new PlainTicks(plugin.owner);
    }

    /** Internal, not API. */
    public Ticks ticks() {
        Ticks current = ticks;
        if (current == null) ticks = current = new PlainTicks(owner);
        return current;
    }
    private VeinsFlags flags = VeinsFlags.NONE;

    /** Internal, not API. */
    public boolean denied(VeinsFlags.Key key, Player player, Location at, boolean tell) { return flags.denied(key, player, at, tell); }

    /** Internal, not API. */
    public boolean hasProspectingFlags() { return flags != VeinsFlags.NONE; }

    /** Internal, not API. */
    public boolean regrowthDenied(Location at) { return flags.regrowthDenied(at); }
    /** Registers the block break and place handlers: through Core's stages with Core, as Bukkit listeners without. */
    private EventOrder eventOrder;
    /** The switches online players last got their command list for (null without Core or before the first adoption). */
    private Feature.Switches commandSwitches;

    /** Whether a feature (and the switch it needs) is on; static so classes holding a mocked plugin read the real field. Internal, not API. */
    public static boolean enabled(VeinsRuntime plugin, Feature feature) {
        Feature.Switches current = plugin == null ? null : plugin.config.switches;
        return (current == null ? Feature.Switches.read(null) : current).on(feature);
    }

    /** Internal, not API. */
    public boolean on(Feature feature) { return enabled(this, feature); }

    /** True (and the shared message sent) when the feature is off; names the needed switch when only that one is off. Internal, not API. */
    public boolean off(CommandSender sender, Feature feature) {
        if (on(feature)) return false;
        Feature.Switches current = config.switches;
        if (feature.needs != null && current != null && !current.off().contains(feature))
            say(sender, "feature-needs", feature.needs.path, texts == null ? feature.needs.path : texts.word(sender, feature.needs.label()));
        else say(sender, "feature-off");
        return true;
    }
    private volatile Regrowth regrowth;
    private boolean claimStoreReady;
    private ClaimsSaver claimSaver;
    private final MiningClaims claims = new MiningClaims();
    private OreMapMenu oreMapMenu;
    private MiningJournal journal;
    private final ProspectingListener rod = new ProspectingListener(this);
    /** Internal, not API. */
    public OreMapMenu oreMapMenu() { return oreMapMenu; }
    private final ClaimListener claimListener = new ClaimListener(this);

    /** Internal, not API. */
    public MiningClaims claims() { return claims; }
    /** Internal, not API. */
    public CoreLink core() { return core; }
    /** Internal, not API. */
    public final GenerationService generation = new GenerationService(this);

    void start(CoreLink core) {
        this.core = core;
        ticks = core != null ? core.ticks(owner) : new PlainTicks(owner);
        // 1.26.1: a new install starts with everything on, also without Vystorm Core (the jar defaults);
        // switch features off in config.yml or with /vadmin features VystormVeins
        owner.saveDefaultConfig();
        startConfigured();
    }

    /** Internal, not API. */
    public final VeinsSettings config = new VeinsSettings(this);
    /** Internal, not API. */
    public void warnConfiguration(Settings snapshot) { config.warnConfiguration(snapshot); }
    private final StandaloneCommands commands = new StandaloneCommands(this);
    private void startConfigured() {
        if (!config.load()) return;
        if (core != null) core.registerSettings(this);
        texts = new VeinsTexts(owner, core);
        if (core != null) flags = core.flags(this);
        config.readFeatures();
        if (claimSaver != null) { claimSaver.close(); claimSaver = null; }
        try {
            claims.load(owner.getDataFolder().toPath().resolve("claims.yml"), System.currentTimeMillis());
            if (!claimsEnabled()) claims.clear();
            claimStoreReady = true;
            // saved a few seconds after each change, written off the server thread, so claims survive a crash
            claimSaver = new ClaimsSaver(claims, owner.getDataFolder().toPath().resolve("claims.yml"), ticks(),
                    owner.getLogger()::severe, System::currentTimeMillis);
        } catch (Exception failure) { owner.getLogger().severe("Could not restore claims.yml: " + VeinsSettings.reason(failure)); }
        if (core != null) core.updateTutorial(this);
        if (core != null) core.updatePreviewMenu(this);
        eventOrder = new EventOrder(owner, core);
        owner.getServer().getPluginManager().registerEvents(this, owner);
        handleBlockEvents(eventOrder);
        handleSharedEvents(eventOrder);
        handleClaimMovement(eventOrder);
        generation.handleChunks(eventOrder);
        VeinMiner veinMiner = new VeinMiner(this);
        owner.getServer().getPluginManager().registerEvents(veinMiner, owner);
        veinMiner.handleBlockEvents(eventOrder);
        veinMiner.handleGuard(eventOrder);
        deepVeins = new DeepVeins(this);
        deepVeins.handleBlockEvents(eventOrder);
        eventOrder.handle(org.bukkit.event.block.BlockDamageEvent.class, EventOrder.Stage.OBSERVE, deepVeins::contact);
        journal = new MiningJournal(this);
        journal.handleBlockEvents(eventOrder);
        journal.handleSharedEvents(eventOrder);
        for (String name : List.of("vveins", "veinmine", "veinmap", "veinjournal", "veinclaim")) {
            PluginCommand command = Objects.requireNonNull(owner.getCommand(name));
            command.setExecutor(owner);
            command.setTabCompleter(owner);
        }
        if (core != null) {
            try {
                oreMapMenu = core.oreMapMenu(this);
            } catch (RuntimeException unavailable) {
                owner.getLogger().warning("Ore map unavailable with this Vystorm Core: " + unavailable);
            }
        }
        if (core != null) core.registerFeatures(this);
        owner.getServer().getWorlds().forEach(generation::attach);
        configureRegrowth();
        rankings.startRankings();
    }

    private final JournalRankings rankings = new JournalRankings(this);

    /** Internal, not API. */
    public void journalChanged(Player player, long[] counts) { rankings.journalChanged(player, counts); }
    @EventHandler public void join(PlayerJoinEvent event) { rankings.join(event); }

    /** Core's command trees (with Core); the subcommands of switched-off features are hidden. Internal, not API. */
    public void adoptCommands() {
        commandSwitches = config.switches == null ? Feature.Switches.read(null) : config.switches;
        core.adoptCommands(this);
    }

    /**
     * After a reload in which a switch changed: online players get their command list again. The trees are not
     * adopted again: with Core 0.65.0 they ask the switches at every completion; with an older Core help and tab
     * completion follow a switch after a restart.
     */
    private void applySwitches() {
        if (core == null || commandSwitches == null || commandSwitches.equals(config.switches)) return;
        commandSwitches = config.switches;
        try { core.refreshCommands(); }
        catch (RuntimeException | LinkageError unavailable) { owner.getLogger().warning("Command lists could not be sent again: " + unavailable); }
    }

    /** Internal, not API. */
    public YamlConfiguration bundledConfig() { return config.bundledConfig(); }

    /** Journal counts of a player (placeholders). Internal, not API. */
    public long[] journalCounts(Player player) { return MiningJournal.counts(player.getPersistentDataContainer()); }

    /** The player's active mining claim, if any (placeholders). Internal, not API. */
    public Optional<MiningClaims.Claim> claimOf(UUID player) { return claims.of(player, System.currentTimeMillis()); }

    private void configureRegrowth() {
        if (Ticks.folia() && core != null) {
            // Folia: regrowth walks all tracked veins of every region from one timer; it stays off there
            if (regrowth == null && !regrowthOffSaid) {
                regrowthOffSaid = true;
                core.unsupported(owner, "ore regrowth (the tracked veins keep their saved state)");
            }
            return;
        }
        if (regrowth == null && core != null) {
            try {
                Regrowth tracker = core.regrowth(this);
                tracker.configure(config.settings);
                regrowth = tracker;
                tracker.handleBlockEvents(eventOrder);
                tracker.handleSharedEvents(eventOrder);
                eventOrder.handle(org.bukkit.event.block.BlockDamageEvent.class, EventOrder.Stage.OBSERVE, tracker::contact);
            } catch (RuntimeException failure) {
                owner.getLogger().severe("Regrowth unavailable; its saved data remains untouched: " + failure);
            }
        }
        if (regrowth != null) regrowth.configure(config.settings);
        else if (RegrowthOptions.defaults(owner.getConfig()).enabled() || config.settings.rules().stream().anyMatch(rule ->
                RegrowthOptions.read(owner.getConfig(), "deposits." + rule.id() + ".regrowth", RegrowthOptions.defaults(owner.getConfig())).enabled()))
            owner.getLogger().warning("Regrowth requires Vystorm Core " + VeinsPlugin.REQUIRED_CORE + " or newer. Generation remains available.");
    }
    private boolean regrowthOffSaid;
    @EventHandler public void worldInit(WorldInitEvent event) {
        generation.attach(event.getWorld());
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        generation.forget(event.getPlayer().getUniqueId());
        rod.forgetCooldown(event.getPlayer().getUniqueId());
        claimListener.forgetRelease(event.getPlayer().getUniqueId());
        rod.forgetNotices(event.getPlayer().getUniqueId());
        claimListener.forgetSwap(event.getPlayer().getUniqueId());
        claimListener.forgetStaffRelease(event.getPlayer().getUniqueId());
        commands.forget(event.getPlayer().getUniqueId());
        if (oreMapMenu != null) oreMapMenu.forget(event.getPlayer().getUniqueId());
    }
    // ---- mining claims ----

    /** Internal, not API. */
    public boolean claimsEnabled() { return on(Feature.CLAIMS); }
    /** Internal, not API. */
    public int claimMaxBlocks() { return Math.clamp(owner.getConfig().getInt("claims.max-blocks", 128), 1, 512); }
    /** Internal, not API. */
    public int claimMinutes() { return Math.clamp(owner.getConfig().getInt("claims.minutes", 20), 1, 240); }

    /**
     * The clicks with the prospecting rod are registered by what they do (see {@link EventOrder}): both are the
     * feature acting on the click (ACT), prospecting before claiming as before. Both also receive cancelled events,
     * because a click into the air arrives cancelled, and decide by their own checks.
     * Internal, not API.
     */
    public void handleSharedEvents(EventOrder order) {
        order.handle(org.bukkit.event.player.PlayerInteractEvent.class, EventOrder.Stage.ACT, true, this::prospect);
        order.handle(org.bukkit.event.player.PlayerInteractEvent.class, EventOrder.Stage.ACT, true, this::claimVein);
    }

    void handleClaimMovement(EventOrder order) { claimListener.handleClaimMovement(order); }
    public void claimVein(org.bukkit.event.player.PlayerInteractEvent event) { claimListener.claimVein(event); }

    /**
     * Block breaks are registered by what they do (see {@link EventOrder}): ordered by Vystorm Core when it is
     * installed, plain Bukkit listeners otherwise. A claim denies first (PROTECT) and shrinks only when the block was
     * really mined (OBSERVE).
     * Internal, not API.
     */
    public void handleBlockEvents(EventOrder order) {
        order.handle(org.bukkit.event.block.BlockBreakEvent.class, EventOrder.Stage.PROTECT, this::claimedBreak);
        order.handle(org.bukkit.event.block.BlockBreakEvent.class, EventOrder.Stage.OBSERVE, this::claimMined);
    }

    public void claimedBreak(org.bukkit.event.block.BlockBreakEvent event) { claimListener.claimedBreak(event); }
    public void claimMined(org.bukkit.event.block.BlockBreakEvent event) { claimListener.claimMined(event); }
    /** Internal, not API. */
    public void claimCommand(CommandSender sender, boolean release) { claimListener.claimCommand(sender, release); }
    /** Internal, not API. */
    public void releaseClaim(Player player, MiningClaims.Claim displayed) { claimListener.releaseClaim(player, displayed); }

    private DeepVeins deepVeins;
    /** Internal, not API. */
    public Settings settings() { return config.settings; }

    /** Internal, not API. */
    public void sayBar(Player player, String key, Object... args) { rod.sayBar(player, key, args); }
    /** Internal, not API. */
    public void queueReward(Player miner, int amount) { rod.queueReward(miner, amount); }
    public void prospect(org.bukkit.event.player.PlayerInteractEvent event) { rod.prospect(event); }
    /** Internal, not API. */
    public static boolean feedback(Player player, String setting) { return ProspectingListener.feedback(player, setting); }
    /** Internal, not API. */
    public void setFeedback(Player player, String setting, boolean value) { rod.setFeedback(player, setting, value); }

    /** Ore blocks of the configured deposits (normal and deep variants), for the rod, the map and vein mining. Internal, not API. */
    public Set<String> depositOres() {
        Set<String> extra = new HashSet<>();
        Settings snapshot = config.settings;
        if (snapshot != null) for (var rule : snapshot.rules()) {
            extra.add(rule.ore());
            if (rule.deepOre() != null) extra.add(rule.deepOre());
        }
        return extra;
    }
    /** Internal, not API. */
    public VeinMining.Options veinMining() { return config.veinMining; }
    /** Internal, not API. */
    public MiningSafety.Options miningSafety() { return config.miningSafety; }
    /** Internal, not API. */
    public OreMap.Options oreMap() { return config.oreMap; }
    /** Internal, not API. */
    public Prospecting.Options prospectingOptions() { return config.prospecting; }
    /** Internal, not API. */
    public Regrowth regrowth() { return regrowth; }
    /** Internal, not API. */
    public VeinsTexts texts() { return texts; }
    /** Internal, not API. */
    public void fullJournal(CommandSender sender) { if (!off(sender, Feature.JOURNAL)) journal.show(sender, true); }

    /** Internal, not API. */
    public void journal(CommandSender sender) {
        if (off(sender, Feature.JOURNAL)) return;
        journal.show(sender);
    }
    /** Internal, not API. */
    public String direction(Prospecting.Find find) { return rod.direction(find); }
    /** Internal, not API. */
    public String oreName(String family) { return oreName(null, family); }
    /** Internal, not API. */
    public String oreName(CommandSender viewer, String family) {
        String name = word(viewer, "ore-names." + family);
        return name.equals("ore-names." + family) ? family : name;
    }
    /** Text for a viewer: Core language files when available (see {@link VeinsTexts}), else config.yml. Internal, not API. */
    public String word(CommandSender viewer, String key) {
        if (texts != null) return texts.word(viewer, key);
        return owner.getConfig().getString(VeinsTexts.legacyPath(key), key);
    }
    @EventHandler public void changedWorld(PlayerChangedWorldEvent event) {
        generation.forget(event.getPlayer().getUniqueId());
    }
    void stop() {
        config.settings = null;
        if (claimSaver != null) { claimSaver.close(); claimSaver = null; }
        else if (claimStoreReady) try { claims.save(owner.getDataFolder().toPath().resolve("claims.yml"), System.currentTimeMillis()); }
        catch (java.io.IOException failure) { owner.getLogger().severe("Could not save claims.yml: " + VeinsSettings.reason(failure)); }
        if (regrowth != null) {
            try {
                regrowth.close();
            } catch (RuntimeException failure) {
                owner.getLogger().severe("Could not save regrowth state: " + failure);
            }
            regrowth = null;
        }
        rankings.stop();
        generation.stop();
        Ticks running = ticks;
        if (running != null) { running.close(); ticks = null; }
    }
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) { return commands.onCommand(sender, command, label, args); }

    /** Internal, not API. */
    public boolean recovering() { return config.recovery; }

    /** Internal, not API. */
    public void retryStart(CommandSender sender) {
        startConfigured();
        if (!config.recovery) say(sender, "reloaded");
        else VeinsTexts.bundledOnly(owner).say(sender, "reload-still-off", config.recoveryReason);
    }

    /** Internal, not API. */
    public boolean reconcile(CommandSender sender, String[] args) { return rankings.reconcile(sender, args); }

    /** Internal, not API. */
    public boolean claimAdmin(CommandSender sender, String[] args) { return claimListener.claimAdmin(sender, args); }

    /** {@code /veinmine}: a persistent personal choice, still subject to the server settings. Internal, not API. */
    public void toggleVeinMining(CommandSender sender) {
        if (!sender.hasPermission("vystormveins.veinmine")) say(sender, "denied");
        else if (!(sender instanceof Player player)) say(sender, "player-only");
        else {
            say(player, VeinMining.toggle(player) ? "veinmine-enabled" : "veinmine-disabled");
            if (!config.veinMining.enabled()) say(player, "veinmine-server-off");
        }
    }
    /** {@code /veinmap}: the ore map menu. Internal, not API. */
    public void veinMap(CommandSender sender) {
        if (!(sender instanceof Player player)) say(sender, "player-only");
        else if (!config.oreMap.enabled()) say(sender, "feature-off");
        else if (oreMapMenu == null) say(sender, "map-needs-core");
        else oreMapMenu.open(player);
    }
    /** Internal, not API. */
    public void guarded(CommandSender sender, Runnable action) {
        try {
            action.run();
        } catch (Exception failure) {
            owner.getLogger().warning("Command failed: " + failure);
            say(sender, "failed");
        }
    }
    DeepVeins.Options deepOptions() { return deepVeins == null ? null : deepVeins.options(); }
    /** Internal, not API. */
    public void status(CommandSender sender) { config.status(sender); }
    /** Internal, not API. */
    public void reloadCommand(CommandSender sender) {
        guarded(sender, () -> {
            if (!config.reload(sender)) return;
            if (!claimsEnabled()) { claims.clear(); claimListener.reset(); }
            generation.clear();
            rod.clearCooldowns();
            if (oreMapMenu != null) oreMapMenu.clearCooldowns();
            owner.reloadConfig();
            configureRegrowth();
            if (deepVeins != null) deepVeins.apply();
            if (texts != null) texts.reload();
            if (core != null) flags = core.flags(this);
            if (core != null) core.updateTutorial(this);
            if (core != null) core.updatePreviewMenu(this);
            applySwitches();
            rankings.applyRankings();   // rankings.enabled and mining-journal.enabled apply without a restart
            say(sender, "reloaded");
        });
    }
    java.io.InputStream getResource(String name) { return config.getResource(name); }

    /** Internal, not API. */
    public void preview(Player player) { preview(player, false); }

    /** Internal, not API. */
    public void preview(Player player, boolean menu) { generation.preview(player, menu); }
    /** Internal, not API. */
    public void finishPreview(Player player, GenerationService.Preview expected, boolean applyChanges) {
        generation.finishPreview(player, expected, applyChanges);
    }
    /** Internal, not API. */
    public void cancel(Player player) { generation.cancel(player); }
    /** Internal, not API. */
    public void apply(Player player) { generation.apply(player); }

    /** Internal, not API. */
    public void say(CommandSender sender, String key, Object... args) {
        if (texts != null) {
            texts.say(sender, key, args);
            return;
        }
        String text = owner.getConfig().getString("messages." + key, key);
        for (int i = 0; i < args.length; i++) text = text.replace("{" + i + "}", String.valueOf(args[i]));
        sender.sendMessage(VeinsTexts.fallbackPrefix() + text);
    }
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) { return commands.onTabComplete(sender, command, alias, args); }
}
