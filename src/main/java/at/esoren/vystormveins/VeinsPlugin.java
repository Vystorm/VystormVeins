package at.esoren.vystormveins;

import java.util.*;
import java.util.concurrent.atomic.LongAdder;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.world.WorldInitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.generator.*;
import org.bukkit.plugin.java.JavaPlugin;

/** Standalone one-server plugin; no classes or runtime dependency from OreVeins. */
public final class VeinsPlugin extends JavaPlugin implements Listener, TabExecutor {
    private VeinsTexts texts;
    /** The link to Vystorm Core; null without Core or with a Core older than 0.64.0 (Core features off). */
    private CoreLink core;
    /** Later work: Core's task group, or Bukkit's/Folia's schedulers without Core. */
    private volatile Ticks ticks;

    /** The plugin's {@link Ticks}; also for a plugin object without them yet (tests). */
    static Ticks ticks(VeinsPlugin plugin) {
        Ticks own = plugin.ticks();
        return own != null ? own : new PlainTicks(plugin);
    }

    Ticks ticks() {
        Ticks current = ticks;
        if (current == null) ticks = current = new PlainTicks(this);
        return current;
    }
    private VeinsFlags flags = VeinsFlags.NONE;

    boolean denied(VeinsFlags.Key key, Player player, Location at, boolean tell) {
        return flags.denied(key, player, at, tell);
    }

    boolean hasProspectingFlags() { return flags != VeinsFlags.NONE; }

    boolean regrowthDenied(Location at) { return flags.regrowthDenied(at); }
    /** Registers the block break and place handlers: through Core's stages with Core, as Bukkit listeners without. */
    private EventOrder eventOrder;
    /** Core version the optional Core features need; a plain constant so that this class links without Core. */
    static final String REQUIRED_CORE = "0.84.0";
    private volatile Settings settings;
    /** Every feature switch as read from config.yml; null (= defaults) until then and in tests that mock the plugin. */
    private volatile Feature.Switches switches;
    /** The switches online players last got their command list for (null without Core or before the first adoption). */
    private Feature.Switches commandSwitches;

    /** Whether a feature (and the switch it needs) is on; static so classes holding a mocked plugin read the real field. */
    static boolean enabled(VeinsPlugin plugin, Feature feature) {
        Feature.Switches current = plugin == null ? null : plugin.switches;
        return (current == null ? Feature.Switches.read(null) : current).on(feature);
    }

    boolean on(Feature feature) { return enabled(this, feature); }

    /** True (and the shared message sent) when the feature is off; names the needed switch when only that one is off. */
    boolean off(CommandSender sender, Feature feature) {
        if (on(feature)) return false;
        Feature.Switches current = switches;
        if (feature.needs != null && current != null && !current.off().contains(feature))
            say(sender, "feature-needs", feature.needs.path, texts == null ? feature.needs.path : texts.word(sender, feature.needs.label()));
        else say(sender, "feature-off");
        return true;
    }
    private volatile Regrowth regrowth;
    private volatile Prospecting.Options prospecting = Prospecting.Options.DEFAULTS;
    private volatile VeinMining.Options veinMining = VeinMining.Options.DEFAULTS;
    private boolean claimStoreReady;
    private final MiningClaims claims = new MiningClaims();
    private volatile OreMap.Options oreMap = OreMap.Options.DEFAULTS;
    private volatile MiningSafety.Options miningSafety = MiningSafety.Options.DEFAULTS;
    private OreMapMenu oreMapMenu;
    private MiningJournal journal;
    private final Map<UUID, Long> prospectCooldowns = new java.util.concurrent.ConcurrentHashMap<>();
    record ReleasePrompt(MiningClaims.Claim claim, long expires) {
        static ReleasePrompt arm(MiningClaims.Claim claim, long now) { return new ReleasePrompt(claim, now + 15_000); }
        boolean matches(MiningClaims.Claim current, long now) { return current == claim && now < expires; }
    }
    private record Swap(MiningClaims.Claim original, UUID world, long target, long expires) {}
    private final Map<UUID, Swap> swaps = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, ReleasePrompt> staffReleases = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, ReleasePrompt> releases = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Preview> previews = new java.util.concurrent.ConcurrentHashMap<>();
    private final CoreOrigins coreOrigins = new CoreOrigins();
    private final LongAdder generated = new LongAdder(), placed = new LongAdder();
    private final BlockPopulator populator = new BlockPopulator() {
        @Override public void populate(WorldInfo info, Random ignored, int x, int z, LimitedRegion region) {
            Settings snapshot = settings;
            if (snapshot == null || !on(Feature.GENERATION) || !snapshot.worlds().contains(info.getName())) return;
            Generation.Result result = Generation.run(Generation.region(region, info.getMinHeight(), info.getMaxHeight()),
                    info.getSeed(), x, z, snapshot, false, cells -> {
                        coreOrigins.generated(info.getUID(), x, z, cells);
                        Regrowth tracker = regrowth;
                        if (tracker != null) tracker.generated(info.getUID(), cells);
                    });
            generated.increment();
            placed.add(result.placed());
        }
    };
    record Preview(UUID world, int x, int z, Settings settings, long expires, Generation.Plan plan) {
        Preview(UUID world, int x, int z, Settings settings, long expires) {
            this(world, x, z, settings, expires, null);
        }
    }
    @Override public void onEnable() {
        core = connectCore();
        ticks = core != null ? core.ticks(this) : new PlainTicks(this);
        // 1.26.1: a new install starts with everything on, also without Vystorm Core (the jar defaults);
        // switch features off in config.yml or with /vadmin features VystormVeins
        saveDefaultConfig();
        startConfigured();
    }

    private void warnConfiguration(Settings snapshot) {
        var worlds = getServer().getWorlds().stream().map(World::getName).toList();
        if (!worlds.isEmpty() && java.util.Collections.disjoint(worlds, snapshot.worlds()))
            getLogger().warning("No configured generation world is loaded. Available worlds: " + worlds);
        Set<String> replacements = new TreeSet<>();
        for (String material : snapshot.replaceNatural()) replacements.add(Prospecting.family(material, Set.of(material)));
        Set<String> withoutRule = new TreeSet<>(NaturalReplacement.familyNames());
        Set<String> generatedFamilies = new HashSet<>();
        for (var rule : snapshot.rules()) {
            generatedFamilies.add(Prospecting.family(rule.ore(), Set.of(rule.ore())));
            if (rule.deepOre() != null) generatedFamilies.add(Prospecting.family(rule.deepOre(), Set.of(rule.deepOre())));
        }
        withoutRule.removeAll(generatedFamilies);
        replacements.removeAll(generatedFamilies);
        withoutRule.removeAll(replacements);
        if (!withoutRule.isEmpty()) getLogger().info("Enabling vanilla replacement for these ore families would remove them without a matching deposit: " + withoutRule);
        if (!replacements.isEmpty()) getLogger().warning("Vanilla ores removed without a matching deposit: " + replacements);
    }

    private record PresetPreview(String name, String before, String after, long expires) {}
    private final Map<UUID, PresetPreview> presetPreviews = new java.util.concurrent.ConcurrentHashMap<>();

    private void preset(CommandSender sender, String[] args) {
        if (!sender.hasPermission("vystormveins.admin")) { say(sender, "denied"); return; }
        if (args.length < 1 || args.length > 2 || !DensityPreset.NAMES.contains(args[0])
                || (args.length == 2 && !args[1].equalsIgnoreCase("apply"))) {
            say(sender, "command-usage", "/veinpreset mixed | rare-large | frequent-small | deep-rebalance [apply]");
            return;
        }
        try {
            var file = getDataFolder().toPath().resolve("config.yml");
            String before = java.nio.file.Files.readString(file);
            var proposed = new YamlConfiguration();
            proposed.loadFromString(before);
            List<String> changes;
            if (args[0].equals("deep-rebalance")) changes = DensityPreset.rebalance(proposed);
            else {
                var preset = new YamlConfiguration();
                preset.load(getDataFolder().toPath().resolve("presets/" + args[0] + ".yml").toFile());
                changes = DensityPreset.overlay(proposed, preset);
            }
            String after = proposed.saveToString();
            if (changes.isEmpty()) { say(sender, "preset-plan", 0, args[0]); return; }
            proposed.setDefaults(bundledConfig());
            var checked = Settings.read(proposed);
            DeepVeins.Options.read(proposed);
            Prospecting.Options.read(proposed);
            VeinMining.Options.read(proposed);
            MiningSafety.Options.read(proposed);
            warnConfiguration(checked);
            if (args.length == 1) {
                for (String change : changes) sender.sendMessage(change);
                if (sender instanceof Player p) presetPreviews.put(p.getUniqueId(),
                        new PresetPreview(args[0], before, after, System.currentTimeMillis() + 60_000));
                say(sender, "preset-plan", changes.size(), args[0]);
                return;
            }
            if (sender instanceof Player p) {
                var preview = presetPreviews.remove(p.getUniqueId());
                if (preview == null || !preview.name.equals(args[0]) || !before.equals(preview.before)
                        || !after.equals(preview.after) || System.currentTimeMillis() > preview.expires) {
                    say(sender, "command-usage", "/veinpreset " + args[0]); return;
                }
            }
            var tmp = java.nio.file.Files.createTempFile(file.getParent(), "preset-", ".tmp");
            try {
                java.nio.file.Files.writeString(tmp, after);
                if (!before.equals(java.nio.file.Files.readString(file))) { say(sender, "failed"); return; }
                java.nio.file.Files.move(tmp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally { java.nio.file.Files.deleteIfExists(tmp); }
            reloadCommand(sender);
        } catch (Exception failure) {
            say(sender, "reload-failed", reason(failure));
        }
    }

    private boolean recovery;
    /** Why the last start or reload left the plugin off; /vveins reload names it while the plugin stays off. */
    private String recoveryReason = "";

    private void startConfigured() {
        try {
            var file = new java.io.File(getDataFolder(), "config.yml");
            var config = new YamlConfiguration();
            config.load(file);
            var validated = readConfigFile(file, bundledConfig());
            Settings.read(validated);
            DeepVeins.Options.read(validated);
            // switches added since 1.22.0 come into an existing config.yml with their comments (Core's merge stays off)
            boolean added = Feature.addMissingKeys(config, bundledConfig());
            if (MiningSafety.migrate(config) | added) config.save(file);
            reloadConfig();
            miningSafety = MiningSafety.Options.read(config);
        } catch (Exception invalid) {
            // the file is not changed; ore generation stays off rather than running with settings the admin did not write
            recoveryReason = reason(invalid);
            getLogger().severe("config.yml could not be loaded (" + recoveryReason + "). The file was not changed; fix it and run /vveins reload.");
            recovery = true;
            return;
        }
        try {
            settings = Settings.read(getConfig());
        } catch (RuntimeException error) {
            recoveryReason = reason(error);
            getLogger().severe("Invalid deposits: " + error.getMessage());
            recovery = true;
            return;
        }
        recovery = false;
        ticks().now(() -> warnConfiguration(settings));
        Settings.warnRanges(getConfig(), getLogger()::warning);
        if (core != null) {
            try {
                core.registerUpdates(this);
            } catch (RuntimeException noUpdateCheck) {
                getLogger().fine("Update check not registered: " + noUpdateCheck);
            }
        }
        if (core != null) {
            try {
                core.registerConfigMenu(this, () -> reloadCommand(getServer().getConsoleSender()));
            } catch (RuntimeException configMenuUnavailable) {
                getLogger().fine("Config menu unavailable: " + configMenuUnavailable);
            }

        }
        texts = new VeinsTexts(this, core);
        if (core != null) flags = core.flags(this);
        for (String preset : List.of("rare-large", "frequent-small", "mixed")) {
            String path = "presets/" + preset + ".yml";
            if (!new java.io.File(getDataFolder(), path).exists()) saveResource(path, false);
        }
        try {
            prospecting = Prospecting.Options.read(getConfig());
        } catch (RuntimeException error) {
            prospecting = Prospecting.Options.INVALID;
            getLogger().warning("Rod and ore map suspended until config reload: " + error.getMessage());
        }
        try {
            veinMining = VeinMining.Options.read(getConfig());
        } catch (RuntimeException error) {
            getLogger().warning("Invalid vein-mining settings, vein mining stays off: " + error.getMessage());
        }
        oreMap = OreMap.Options.read(getConfig());
        if (prospecting == Prospecting.Options.INVALID) oreMap = new OreMap.Options(false, oreMap.depth(), oreMap.cooldownMillis());
        switches = Feature.Switches.read(getConfig());
        try {
            claims.load(getDataFolder().toPath().resolve("claims.yml"), System.currentTimeMillis());
            if (!claimsEnabled()) claims.clear();
            claimStoreReady = true;
        } catch (Exception failure) { getLogger().severe("Could not restore claims.yml: " + reason(failure)); }
        updateTutorial();
        updatePreviewMenu();
        eventOrder = new EventOrder(this, core);
        getServer().getPluginManager().registerEvents(this, this);
        handleBlockEvents(eventOrder);
        handleSharedEvents(eventOrder);
        handleClaimMovement(eventOrder);
        eventOrder.handle(org.bukkit.event.world.ChunkLoadEvent.class, EventOrder.Stage.OBSERVE, e -> {
            if (e.isNewChunk() || coreOrigins.waiting(e.getChunk())) coreOrigins.populated(e.getChunk());
        });
        eventOrder.handle(org.bukkit.event.world.ChunkPopulateEvent.class, EventOrder.Stage.OBSERVE, e -> coreOrigins.populated(e.getChunk()));
        VeinMiner veinMiner = new VeinMiner(this);
        getServer().getPluginManager().registerEvents(veinMiner, this);
        veinMiner.handleBlockEvents(eventOrder);
        veinMiner.handleGuard(eventOrder);
        deepVeins = new DeepVeins(this);
        deepVeins.handleBlockEvents(eventOrder);
        eventOrder.handle(org.bukkit.event.block.BlockDamageEvent.class, EventOrder.Stage.OBSERVE, deepVeins::contact);
        journal = new MiningJournal(this);
        journal.handleBlockEvents(eventOrder);
        journal.handleSharedEvents(eventOrder);
        for (String name : List.of("vveins", "veinmine", "veinmap", "veinjournal", "veinclaim")) {
            PluginCommand command = Objects.requireNonNull(getCommand(name));
            command.setExecutor(this);
            command.setTabCompleter(this);
        }
        if (core != null) {
            try {
                oreMapMenu = core.oreMapMenu(this);
            } catch (RuntimeException unavailable) {
                getLogger().warning("Ore map unavailable with this Vystorm Core: " + unavailable);
            }
        }
        if (core != null) {
            try {
                adoptCommands();
            } catch (RuntimeException unavailable) {
                getLogger().warning("Localized /vveins and /veinmap could not be registered in Vystorm Core (" + unavailable
                        + "); the English commands keep working.");
            }
            try {
                // values need Vystorm Core 0.65.0; with an older Core there are no placeholders and nothing else changes
                if (!core.registerPlaceholders(this)) getLogger().info("Placeholders need Vystorm Core 0.65.0 or newer; they are off.");
            } catch (RuntimeException | LinkageError unavailable) {
                getLogger().warning("Placeholders not registered: " + unavailable);
            }
            try {
                core.declareSwitches(this);
            } catch (RuntimeException | LinkageError unavailable) {
                getLogger().fine("Switches not listed in /vadmin features: " + unavailable);
            }
        }
        getServer().getWorlds().forEach(this::attach);
        configureRegrowth();
        startRankings();
    }

    // ---- ranking veins:mined (1.23.0, Core 0.67.0) ----

    /** The journal totals for the ranking; null without Core, with a Core older than 0.67.0 or an unreadable rankings.json. */
    private MinedTotals minedTotals;
    private boolean rankingsRefused;

    /** With a Core that has rankings: reads rankings.json, notes the online players and offers the ranking. */
    private void startRankings() {
        if (core == null) return;   // without Core nothing of the ranking is loaded or written
        try {
            if (!CoreLink.hasRankings()) return;
            minedTotals = core.openTotals(this);
        } catch (RuntimeException | LinkageError unavailable) {
            getLogger().warning("Rankings not offered; rankings.json was left as it is: " + unavailable);
            return;
        }
        for (Player player : getServer().getOnlinePlayers()) journalChanged(player, journalCounts(player));
        applyRankings();
    }

    /** Offers or removes veins:mined after the switches were read (start and /vveins reload). */
    private void applyRankings() {
        if (core == null || minedTotals == null) return;
        Throwable refused = core.applyRankings(this, on(Feature.RANKINGS) && on(Feature.JOURNAL), () -> minedTotals);
        if (refused != null && !rankingsRefused) {
            rankingsRefused = true;
            getLogger().warning("Rankings not offered: " + refused);
        }
    }

    /** The journal of {@code player} changed (or the player joined): the ranking copy follows. Does nothing without Core. */
    void journalChanged(Player player, long[] counts) {
        noteJournal(minedTotals, player.getUniqueId(), player.getName(), counts);
    }

    /** Copies a journal total into {@code totals}; nothing when there are none (no Core, older Core). */
    static void noteJournal(MinedTotals totals, UUID player, String name, long[] counts) {
        if (totals != null && counts != null) totals.update(player, name, MiningJournal.total(counts));
    }

    @EventHandler public void join(PlayerJoinEvent event) {
        if (minedTotals != null) journalChanged(event.getPlayer(), journalCounts(event.getPlayer()));
    }

    /** Core's command trees (with Core); the subcommands of switched-off features are hidden. */
    private void adoptCommands() {
        commandSwitches = switches == null ? Feature.Switches.read(null) : switches;
        core.adoptCommands(this);
    }

    /**
     * After a reload in which a switch changed: online players get their command list again. The trees are not
     * adopted again: with Core 0.65.0 they ask the switches at every completion; with an older Core help and tab
     * completion follow a switch after a restart.
     */
    private void applySwitches() {
        if (core == null || commandSwitches == null || commandSwitches.equals(switches)) return;
        commandSwitches = switches;
        try { core.refreshCommands(); }
        catch (RuntimeException | LinkageError unavailable) { getLogger().warning("Command lists could not be sent again: " + unavailable); }
    }

    /** The config.yml in the jar (defaults and their comments). */
    YamlConfiguration bundledConfig() {
        YamlConfiguration defaults = new YamlConfiguration();
        try (var in = getResource("config.yml")) {
            if (in != null) defaults.loadFromString(new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
        } catch (Exception unreadable) {
            getLogger().warning("Bundled config.yml unreadable: " + unreadable);
        }
        return defaults;
    }

    /** Journal counts of a player (placeholders). */
    long[] journalCounts(Player player) { return MiningJournal.counts(player.getPersistentDataContainer()); }

    /** The player's active mining claim, if any (placeholders). */
    Optional<MiningClaims.Claim> claimOf(UUID player) { return claims.of(player, System.currentTimeMillis()); }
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
    private void configureRegrowth() {
        if (Ticks.folia() && core != null) {
            // Folia: regrowth walks all tracked veins of every region from one timer; it stays off there
            if (regrowth == null && !regrowthOffSaid) {
                regrowthOffSaid = true;
                CoreLink.unsupported(this, "ore regrowth (the tracked veins keep their saved state)");
            }
            return;
        }
        if (regrowth == null && core != null) {
            try {
                Regrowth tracker = core.regrowth(this);
                tracker.configure(settings);
                regrowth = tracker;
                tracker.handleBlockEvents(eventOrder);
                tracker.handleSharedEvents(eventOrder);
                eventOrder.handle(org.bukkit.event.block.BlockDamageEvent.class, EventOrder.Stage.OBSERVE, tracker::contact);
            } catch (RuntimeException failure) {
                getLogger().severe("Regrowth unavailable; its saved data remains untouched: " + failure);
            }
        }
        if (regrowth != null) regrowth.configure(settings);
        else if (RegrowthOptions.defaults(getConfig()).enabled() || settings.rules().stream().anyMatch(rule ->
                RegrowthOptions.read(getConfig(), "deposits." + rule.id() + ".regrowth", RegrowthOptions.defaults(getConfig())).enabled()))
            getLogger().warning("Regrowth requires Vystorm Core " + REQUIRED_CORE + " or newer. Generation remains available.");
    }
    private boolean regrowthOffSaid;
    private void attach(World world) {
        if (!world.getPopulators().contains(populator)) world.getPopulators().add(populator);
    }
    @EventHandler public void worldInit(WorldInitEvent event) {
        attach(event.getWorld());
    }
    @EventHandler public void quit(PlayerQuitEvent event) {
        previews.remove(event.getPlayer().getUniqueId());
        prospectCooldowns.remove(event.getPlayer().getUniqueId());
        releases.remove(event.getPlayer().getUniqueId());
        claimNotices.remove(event.getPlayer().getUniqueId());
        swaps.remove(event.getPlayer().getUniqueId());
        staffReleases.remove(event.getPlayer().getUniqueId());
        presetPreviews.remove(event.getPlayer().getUniqueId());
        if (oreMapMenu != null) oreMapMenu.forget(event.getPlayer().getUniqueId());
    }
    // ---- mining claims ----

    boolean claimsEnabled() {
        return on(Feature.CLAIMS);
    }
    int claimMaxBlocks() {
        return Math.clamp(getConfig().getInt("claims.max-blocks", 128), 1, 512);
    }
    int claimMinutes() {
        return Math.clamp(getConfig().getInt("claims.minutes", 20), 1, 240);
    }

    /**
     * The clicks with the prospecting rod are registered by what they do (see {@link EventOrder}): both are the
     * feature acting on the click (ACT), prospecting before claiming as before. Both also receive cancelled events,
     * because a click into the air arrives cancelled, and decide by their own checks.
     */
    void handleSharedEvents(EventOrder order) {
        order.handle(org.bukkit.event.player.PlayerInteractEvent.class, EventOrder.Stage.ACT, true, this::prospect);
        order.handle(org.bukkit.event.player.PlayerInteractEvent.class, EventOrder.Stage.ACT, true, this::claimVein);
    }

    void handleClaimMovement(EventOrder order) {
        order.handle(org.bukkit.event.block.BlockExplodeEvent.class, EventOrder.Stage.OBSERVE, e -> destroyed(e.blockList()));
        order.handle(org.bukkit.event.entity.EntityExplodeEvent.class, EventOrder.Stage.OBSERVE, e -> destroyed(e.blockList()));
        order.handle(org.bukkit.event.block.BlockPistonExtendEvent.class, EventOrder.Stage.OBSERVE, e -> moved(e.getBlocks(), e.getDirection()));
        order.handle(org.bukkit.event.block.BlockPistonRetractEvent.class, EventOrder.Stage.OBSERVE, e -> moved(e.getBlocks(), e.getDirection()));
    }
    private void destroyed(List<org.bukkit.block.Block> blocks) {
        retireClaims(blocks);
        for (var b : blocks) {
            CoreOrigins.forget(b);
            if (ChunkMarks.placed(b)) ChunkMarks.placed(b, false);
        }
    }

    private void moved(List<org.bukkit.block.Block> blocks, org.bukkit.block.BlockFace direction) {
        var destinations = blocks.stream().filter(ChunkMarks::placed).map(b -> b.getRelative(direction)).toList();
        var cores = blocks.stream().filter(CoreOrigins::recorded).map(b -> b.getRelative(direction)).toList();
        destroyed(blocks);
        cores.forEach(CoreOrigins::record);
        destinations.forEach(b -> ChunkMarks.placed(b, true));
    }

    private void retireClaims(java.util.List<org.bukkit.block.Block> blocks) {
        if (claims == null || claims.size() == 0) return;
        for (var b : blocks) claims.mined(b.getWorld().getUID(), MiningClaims.key(b.getX(), b.getY(), b.getZ()));
    }

    /** Right-click (not sneaking) an ore with the prospecting rod: claims the connected vein. */
    /* Stage ACT, registered in handleSharedEvents */
    public void claimVein(org.bukkit.event.player.PlayerInteractEvent event) {
        Prospecting.Options options = prospecting;
        if (options == Prospecting.Options.INVALID || !claimsEnabled() || event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND || event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (player.isSneaking() || event.getItem() == null || event.getItem().getType() != options.item() || event.getClickedBlock() == null
                || !player.hasPermission("vystormveins.claim")) return;
        org.bukkit.block.Block block = event.getClickedBlock();
        World world = block.getWorld();
        Set<String> extra = depositOres();
        String family = Prospecting.family(block.getType().getKey().toString(), extra);
        if (family == null || denied(VeinsFlags.Key.MINING_CLAIMS, player, block.getLocation(), true)) return;
        event.setCancelled(true);
        int max = claimMaxBlocks();
        List<int[]> found = VeinMining.collect((x, y, z) -> {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) return null;
            var candidate = world.getBlockAt(x, y, z);
            return denied(VeinsFlags.Key.MINING_CLAIMS, player, candidate.getLocation(), false)
                    ? null : candidate.getType().getKey().toString();
        },
                block.getX(), block.getY(), block.getZ(), family, extra, max - 1, world.getMinHeight(), world.getMaxHeight());
        List<Long> blocks = new ArrayList<>();
        blocks.add(MiningClaims.key(block.getX(), block.getY(), block.getZ()));
        for (int[] p : found) blocks.add(MiningClaims.key(p[0], p[1], p[2]));
        long now = System.currentTimeMillis();
        UUID id = player.getUniqueId();
        var original = claims.of(id, now).orElse(null);
        long target = blocks.getFirst();
        if (original != null && !(original.world().equals(world.getUID()) && original.blocks().contains(target))) {
            Swap prior = swaps.remove(id);
            if (prior == null || prior.original() != original || !prior.world().equals(world.getUID())
                    || prior.target() != target || now >= prior.expires()) {
                swaps.put(id, new Swap(original, world.getUID(), target, now + 15_000));
                say(player, "claim-replace", original.blocks().size(), oreName(player, original.family()));
                return;
            }
        }
        swaps.remove(id);
        int minutes = claimMinutes();
        MiningClaims.Result result = claims.claim(player.getUniqueId(), player.getName(), world.getUID(), family, blocks, now, now + minutes * 60_000L);
        if (result.code().equals("taken")) {
            MiningClaims.Claim other = result.claim();
            say(player, "claim-taken", other == null ? "?" : other.ownerName(), other == null ? 0 : Math.max(1, (other.until() - now + 59_999) / 60_000));
            return;
        }
        say(player, "claim-made", blocks.size(), oreName(player, family), minutes);
        player.playSound(player.getLocation(), "minecraft:block.amethyst_block.resonate", 0.8f, 1.2f);
    }

    /**
     * Block breaks are registered by what they do (see {@link EventOrder}): ordered by Vystorm Core when it is
     * installed, plain Bukkit listeners otherwise. A claim denies first (PROTECT) and shrinks only when the block was
     * really mined (OBSERVE).
     */
    void handleBlockEvents(EventOrder order) {
        order.handle(org.bukkit.event.block.BlockBreakEvent.class, EventOrder.Stage.PROTECT, this::claimedBreak);
        order.handle(org.bukkit.event.block.BlockBreakEvent.class, EventOrder.Stage.OBSERVE, this::claimMined);
    }

    /** Stage PROTECT, registered in {@link #handleBlockEvents}: others cannot mine a claimed vein (party members and admins can). */
    public void claimedBreak(org.bukkit.event.block.BlockBreakEvent event) {
        if (claims.size() == 0 || !enabled(this, Feature.CLAIMS)) return;
        org.bukkit.block.Block block = event.getBlock();
        long key = MiningClaims.key(block.getX(), block.getY(), block.getZ());
        long now = System.currentTimeMillis();
        var claim = claims.at(block.getWorld().getUID(), key, now);
        if (claim.isEmpty()) return;
        Player player = event.getPlayer();
        UUID owner = claim.get().owner();
        if (player.getUniqueId().equals(owner) || player.hasPermission("vystormveins.claim.bypass") || sameParty(owner, player.getUniqueId())) return;
        event.setCancelled(true);
        sayBar(player, "claim-blocked", claim.get().ownerName(), Math.max(1, (claim.get().until() - now + 59_999) / 60_000));
    }

    /** Stage OBSERVE, registered in {@link #handleBlockEvents}: a claimed block that was really mined shrinks the claim. */
    public void claimMined(org.bukkit.event.block.BlockBreakEvent event) {
        if (claims.size() == 0 || !enabled(this, Feature.CLAIMS)) return;
        org.bukkit.block.Block block = event.getBlock();
        long key = MiningClaims.key(block.getX(), block.getY(), block.getZ());
        if (claims.at(block.getWorld().getUID(), key, System.currentTimeMillis()).isPresent()) claims.mined(block.getWorld().getUID(), key);
    }

    private boolean sameParty(UUID a, UUID b) {
        if (!getConfig().getBoolean("claims.allow-party", true)) return false;
        if (core == null) return false;
        try {
            return core.sameParty(a, b);
        } catch (RuntimeException noParties) {
            return false;
        }
    }

    /** {@code /veinclaim [release]}. */
    void claimCommand(CommandSender sender, boolean release) {
        if (!(sender instanceof Player player)) {
            say(sender, "player-only");
            return;
        }
        if (!claimsEnabled()) {
            say(player, "feature-off");
            return;
        }
        long now = System.currentTimeMillis();
        var claim = claims.of(player.getUniqueId(), now);
        if (claim.isEmpty()) {
            say(player, "claim-none");
            return;
        }
        if (release) {
            UUID id = player.getUniqueId();
            ReleasePrompt prompt = releases.remove(id);
            if (prompt != null && prompt.matches(claim.get(), now)) releaseClaim(player, claim.get());
            else {
                releases.put(id, ReleasePrompt.arm(claim.get(), now));
                say(player, "claim-confirm", claim.get().blocks().size(), oreName(player, claim.get().family()));
            }
            return;
        }
        say(player, "claim-status", claim.get().blocks().size(), oreName(player, claim.get().family()), Math.max(1, (claim.get().until() - now + 59_999) / 60_000));
    }

    void releaseClaim(Player player, MiningClaims.Claim displayed) {
        if (!player.hasPermission("vystormveins.claim")) { say(player, "denied"); return; }
        if (!claimsEnabled()) { say(player, "feature-off"); return; }
        if (displayed == null || claimOf(player.getUniqueId()).orElse(null) != displayed) {
            say(player, "claim-changed");
            return;
        }
        claims.release(player.getUniqueId());
        releases.remove(player.getUniqueId());
        say(player, "claim-released");
    }

    private final Map<UUID, Map<String, Long>> claimNotices = new java.util.concurrent.ConcurrentHashMap<>();

    /** The "claimed" line at most every three seconds per player, so breaking attempts do not flood the chat. */
    private DeepVeins deepVeins;
    Settings settings() {
        return settings;
    }

    void sayBar(Player player, String key, Object... args) {
        long now = System.currentTimeMillis();
        var reasons = claimNotices.computeIfAbsent(player.getUniqueId(), id -> new HashMap<>());
        Long last = reasons.get(key);
        if (last != null && now - last < 3000) return;
        reasons.put(key, now);
        bar(player, key, args);
    }

    private final Map<UUID, Integer> rewards = new java.util.concurrent.ConcurrentHashMap<>();
    void queueReward(Player miner, int amount) {
        if (!feedback(miner, "rewards")) return;
        UUID id = miner.getUniqueId();
        boolean schedule = !rewards.containsKey(id);
        rewards.merge(id, amount, Integer::sum);
        if (schedule) ticks().entityLater(miner, 20, () -> {
            Integer xp = rewards.remove(id);
            if (xp != null && miner.isOnline() && feedback(miner, "rewards")) rewardNotice(miner, xp);
        });
    }

    void rewardNotice(Player player, int xp) {
        var reasons = claimNotices.getOrDefault(player.getUniqueId(), Map.of());
        long cutoff = System.currentTimeMillis() - 3000;
        if (List.of("claim-blocked", "deep-needs", "core-contact").stream().anyMatch(k -> reasons.getOrDefault(k, 0L) > cutoff)) return;
        bar(player, "reward-xp", xp);
        player.playSound(player.getLocation(), "minecraft:block.amethyst_cluster.break", 1f, 0.6f);
    }

    private void bar(Player player, String key, Object... args) {
        bar(player, texts.component(player, key, args));
    }

    private void bar(Player player, net.kyori.adventure.text.Component message) {
        try { player.sendActionBar(message); }
        catch (LinkageError unavailable) {
            String json = net.kyori.adventure.text.serializer.gson.GsonComponentSerializer.gson().serialize(message);
            player.spigot().sendMessage(net.md_5.bungee.api.ChatMessageType.ACTION_BAR,
                    net.md_5.bungee.chat.ComponentSerializer.parse(json));
        }
    }

    /* Stage ACT, registered in handleSharedEvents */ public void prospect(org.bukkit.event.player.PlayerInteractEvent event) {
        Prospecting.Options options = prospecting;
        if (!options.enabled() || event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_AIR && event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (event.getItem() == null || event.getItem().getType() != options.item() || (options.sneak() && !player.isSneaking())
                || !player.hasPermission("vystormveins.prospect")) return;
        if (!player.isSneaking() && claimsEnabled() && player.hasPermission("vystormveins.claim")
                && event.getClickedBlock() != null
                && Prospecting.family(event.getClickedBlock().getType().getKey().toString(), depositOres()) != null) return;
        Location action = event.getClickedBlock() == null ? player.getLocation() : event.getClickedBlock().getLocation();
        if (denied(VeinsFlags.Key.PROSPECTING, player, action, true)) return;
        long now = System.currentTimeMillis();
        Long ready = prospectCooldowns.get(player.getUniqueId());
        if (ready != null && now < ready) {
            sayBar(player, "prospect-cooldown", (ready - now + 999) / 1000);
            return;
        }
        prospectCooldowns.put(player.getUniqueId(), now + options.cooldownMillis());
        World world = player.getWorld();
        Location at = player.getLocation();
        Set<String> extra = depositOres();
        boolean[] incomplete = {false};
        List<Prospecting.Find> finds = Prospecting.rodScan((x, y, z) -> {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) { incomplete[0] = true; return null; }
            var block = world.getBlockAt(x, y, z);
            String key = block.getType().getKey().toString();
            return Prospecting.family(key, extra) != null && denied(VeinsFlags.Key.PROSPECTING, player, block.getLocation(), false)
                    ? null : key;
        },
                at.getBlockX(), at.getBlockY(), at.getBlockZ(), options.radius(), world.getMinHeight(), world.getMaxHeight(), extra);
        finds = Prospecting.visible(finds, options.hidden());
        if (finds.isEmpty()) {
            say(player, incomplete[0] ? "prospect-incomplete" : "prospect-none", options.radius());
            return;
        }
        Prospecting.Find nearest = finds.getFirst();
        String family = nearest.family();
        String name = oreName(player, family);
        var nearestLine = texts.component(player, "prospect-line", name, Math.round(nearest.distance()), direction(player, nearest), nearest.count());
        if (core == null && texts.custom("ore-names." + family) == null)
            nearestLine = nearestLine.replaceText(builder -> builder.matchLiteral(name).once()
                    .replacement(net.kyori.adventure.text.Component.translatable(Prospecting.translationKey(family))));
        bar(player, nearestLine);
        if (feedback(player, "details")) for (var find : finds.subList(0, Math.min(options.lines(), finds.size())))
            say(player, "prospect-line", oreName(player, find.family()), Math.round(find.distance()), direction(player, find), find.count());
        float pitch = (float) (0.6 + 1.2 * Math.max(0, 1 - nearest.distance() / options.radius()));
        if (feedback(player, "sound")) player.playSound(at, "minecraft:block.amethyst_block.chime", 1f, pitch);
        // The ore position is fixed at scan time, so the later trail bursts still point at it after the player moves.
        int tx = at.getBlockX() + nearest.dx(), ty = at.getBlockY() + nearest.dy(), tz = at.getBlockZ() + nearest.dz();
        if (options.particles() && feedback(player, "trail")) for (long delay : new long[]{0, 10, 20})
            ticks().entityLater(player, delay, () -> trail(player, world, nearest.family(), tx, ty, tz));
        // One click from the rod to the ore map instead of typing /veinmap.
        if (oreMapMenu != null && oreMap.enabled() && player.hasPermission("vystormveins.map") && !feedback(player, "invited")) {
            oreMapMenu.hint(player);
            setFeedback(player, "invited", true);
        }
    }
    static boolean feedback(Player player, String setting) {
        var key = new NamespacedKey("vystormveins", "feedback_" + setting);
        boolean defaultOn = Set.of("sound", "trail", "rewards").contains(setting);
        return player.getPersistentDataContainer().getOrDefault(key, org.bukkit.persistence.PersistentDataType.BYTE,
                (byte)(defaultOn ? 1 : 0)) != 0;
    }

    void setFeedback(Player player, String setting, boolean value) {
        player.getPersistentDataContainer().set(new NamespacedKey("vystormveins", "feedback_" + setting),
                org.bukkit.persistence.PersistentDataType.BYTE, (byte)(value ? 1 : 0));
    }

    /** Ore blocks of the configured deposits (normal and deep variants), for the rod, the map and vein mining. */
    Set<String> depositOres() {
        Set<String> extra = new HashSet<>();
        Settings snapshot = settings;
        if (snapshot != null) for (var rule : snapshot.rules()) {
            extra.add(rule.ore());
            if (rule.deepOre() != null) extra.add(rule.deepOre());
        }
        return extra;
    }
    VeinMining.Options veinMining() {
        return veinMining;
    }
    MiningSafety.Options miningSafety() {
        return miningSafety;
    }
    OreMap.Options oreMap() {
        return oreMap;
    }
    Prospecting.Options prospectingOptions() {
        return prospecting;
    }
    Regrowth regrowth() {
        return regrowth;
    }
    VeinsTexts texts() {
        return texts;
    }
    void fullJournal(CommandSender sender) { if (!off(sender, Feature.JOURNAL)) journal.show(sender, true); }

    void journal(CommandSender sender) {
        if (off(sender, Feature.JOURNAL)) return;
        journal.show(sender);
    }
    private void trail(Player player, World world, String family, int tx, int ty, int tz) {
        if (!player.isOnline() || !player.getWorld().equals(world)) return;
        Location eye = player.getEyeLocation();
        double[] to = Prospecting.towards(eye.getX(), eye.getY(), eye.getZ(), tx, ty, tz);
        if (to == null) return;
        org.bukkit.util.Vector direction = new org.bukkit.util.Vector(to[0], to[1], to[2]);
        double length = to[3];
        Particle.DustOptions dust = new Particle.DustOptions(oreColor(family), 1.0f);
        for (double step = 0.8; step <= Math.min(4.0, length); step += 0.3)
            player.spawnParticle(Particle.DUST, eye.clone().add(direction.clone().multiply(step)), 1, 0, 0, 0, 0, dust);
    }
    String direction(Prospecting.Find find) {
        return direction(null, find);
    }
    String direction(CommandSender viewer, Prospecting.Find find) {
        String heading = Prospecting.heading(find.dx(), find.dz());
        if (heading == null) return word(viewer, "directions." + (find.dy() > 0 ? "above" : "below"));
        return word(viewer, "directions." + heading) + ", " + word(viewer, "directions." + Prospecting.vertical(find.dy()));
    }
    String oreName(String family) {
        return oreName(null, family);
    }
    String oreName(CommandSender viewer, String family) {
        String name = word(viewer, "ore-names." + family);
        return name.equals("ore-names." + family) ? family : name;
    }
    /** Text for a viewer: Core language files when available (see {@link VeinsTexts}), else config.yml. */
    String word(CommandSender viewer, String key) {
        if (texts != null) return texts.word(viewer, key);
        return getConfig().getString(VeinsTexts.legacyPath(key), key);
    }
    static Color oreColor(String family) {
        return switch (family) {
            case "coal" -> Color.fromRGB(45, 45, 45);
            case "iron" -> Color.fromRGB(216, 175, 147);
            case "copper" -> Color.fromRGB(226, 122, 80);
            case "gold", "nether_gold" -> Color.fromRGB(250, 215, 60);
            case "redstone" -> Color.fromRGB(225, 30, 30);
            case "lapis" -> Color.fromRGB(40, 80, 210);
            case "diamond" -> Color.fromRGB(90, 232, 222);
            case "emerald" -> Color.fromRGB(30, 205, 90);
            case "nether_quartz" -> Color.fromRGB(240, 235, 225);
            case "ancient_debris" -> Color.fromRGB(110, 72, 60);
            default -> Color.fromRGB(170, 110, 230);
        };
    }
    @EventHandler public void changedWorld(PlayerChangedWorldEvent event) {
        previews.remove(event.getPlayer().getUniqueId());
    }
    @Override public void onDisable() {
        settings = null;
        if (claimStoreReady) try { claims.save(getDataFolder().toPath().resolve("claims.yml"), System.currentTimeMillis()); }
        catch (java.io.IOException failure) { getLogger().severe("Could not save claims.yml: " + reason(failure)); }
        if (regrowth != null) {
            try {
                regrowth.close();
            } catch (RuntimeException failure) {
                getLogger().severe("Could not save regrowth state: " + failure);
            }
            regrowth = null;
        }
        if (minedTotals != null) {
            try { minedTotals.saveIfDirty(); }
            catch (RuntimeException failure) { getLogger().severe("Could not save rankings.json: " + failure); }
            minedTotals = null;
        }
        // Paper may iterate the populator list during shutdown: do not edit it while stopping.
        getServer().getWorlds().forEach(w -> w.getPopulators().remove(populator));
        previews.clear();
        Ticks running = ticks;
        if (running != null) { running.close(); ticks = null; }
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (recovery) {
            if (command != null && command.getName().equalsIgnoreCase("vveins") && args.length == 1
                    && args[0].equalsIgnoreCase("reload") && sender.hasPermission("vystormveins.admin")) {
                startConfigured();
                if (!recovery) say(sender, "reloaded");
                else VeinsTexts.bundledOnly(this).say(sender, "reload-still-off", recoveryReason);
                return true;
            }
            // before 1.26.2 every other command answered nothing at all while config.yml was broken
            VeinsTexts.bundledOnly(this).say(sender, "config-paused");
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinpreset")) { preset(sender, args); return true; }
        if (command != null && command.getName().equalsIgnoreCase("veinreconcile")) {
            if (!sender.hasPermission("vystormveins.admin")) { say(sender, "denied"); return true; }
            Player target = args.length == 1 ? getServer().getPlayerExact(args[0]) : null;
            if (target == null || minedTotals == null) { say(sender, "reconcile-usage"); return true; }
            long total = MiningJournal.total(journalCounts(target));
            long old = minedTotals.mined(target.getUniqueId());
            minedTotals.reconcile(target.getUniqueId(), target.getName(), total);
            minedTotals.saveIfDirty();
            getLogger().info(sender.getName() + " reconciled " + target.getUniqueId() + " from " + old + " to " + total);
            say(sender, "reconciled", target.getName(), old, total);
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinclaimadmin")) {
            if (!(sender instanceof Player player)) { say(sender, "player-only"); return true; }
            if (!sender.hasPermission("vystormveins.admin")) { say(sender, "denied"); return true; }
            if (!claimsEnabled()) { say(sender, "feature-off"); return true; }
            var block = player.getTargetBlockExact(6);
            var claim = block == null ? null : claims.at(block.getWorld().getUID(),
                    MiningClaims.key(block.getX(), block.getY(), block.getZ()), System.currentTimeMillis()).orElse(null);
            if (claim == null) { say(sender, "claim-target-none"); return true; }
            if (args.length == 1 && args[0].equalsIgnoreCase("release")) {
                long now = System.currentTimeMillis();
                var prompt = staffReleases.remove(player.getUniqueId());
                if (prompt != null && prompt.matches(claim, now)) {
                    claims.release(claim.owner());
                    getLogger().info(player.getName() + " released claim of " + claim.owner() + " at " + block.getLocation());
                    say(sender, "staff-released", claim.ownerName());
                } else {
                    staffReleases.put(player.getUniqueId(), ReleasePrompt.arm(claim, now));
                    say(sender, "staff-confirm", claim.ownerName());
                }
            } else say(sender, "claim-taken", claim.ownerName(), Math.max(1, (claim.until()-System.currentTimeMillis()+59999)/60000));
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinfeedback")) {
            if (!(sender instanceof Player player)) { say(sender, "player-only"); return true; }
            if (args.length != 1 || !List.of("sound", "trail", "details", "rewards").contains(args[0])) {
                say(player, "command-usage", "/veinfeedback sound | trail | details | rewards");
            } else {
                boolean next = !feedback(player, args[0]);
                setFeedback(player, args[0], next);
                say(player, next ? "feedback-on" : "feedback-off", args[0]);
            }
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinjournal")) {
            if (args.length == 0) journal(sender);
            else if (args.length == 1 && args[0].equalsIgnoreCase("full") && sender instanceof Player) fullJournal(sender); else say(sender, "command-usage", "/" + label);
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinclaim")) {
            if (!sender.hasPermission("vystormveins.claim")) say(sender, "denied");
            else if (args.length == 0) claimCommand(sender, false);
            else if (args.length == 1 && args[0].equalsIgnoreCase("release")) claimCommand(sender, true);
            else say(sender, "command-usage", "/" + label + " [release]");
            return true;
        }
        // Fallback without Vystorm Core 0.45.0; with it, VeinsCommands runs the commands through Core's tree.
        if (command != null && command.getName().equalsIgnoreCase("veinmap")) {
            if (args.length == 0) veinMap(sender); else say(sender, "command-usage", "/" + label);
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinmine")) {
            if (!sender.hasPermission("vystormveins.veinmine")) say(sender, "denied");
            else if (args.length != 0) say(sender, "veinmine-usage");
            else toggleVeinMining(sender);
            return true;
        }
        if (!sender.hasPermission("vystormveins.admin")) {
            say(sender, "denied");
            return true;
        }
        if (args.length > 1) {
            say(sender, "usage", label, String.join(" | ", adminActions(sender)));
            return true;
        }
        String action = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "status" -> status(sender);
            case "reload" -> reloadCommand(sender);
            case "preview", "cancel", "apply" -> {
                if (!(sender instanceof Player player)) {
                    say(sender, "player-only");
                    break;
                }
                if (action.equals("preview")) preview(player);
                else if (action.equals("cancel")) cancel(player);
                else apply(player);
            }
            default -> say(sender, "usage", label, String.join(" | ", adminActions(sender)));
        }
        return true;
    }
    /** {@code /veinmine}: a persistent personal choice, still subject to the server settings. */
    void toggleVeinMining(CommandSender sender) {
        if (!sender.hasPermission("vystormveins.veinmine")) say(sender, "denied");
        else if (!(sender instanceof Player player)) say(sender, "player-only");
        else {
            say(player, VeinMining.toggle(player) ? "veinmine-enabled" : "veinmine-disabled");
            if (!veinMining.enabled()) say(player, "veinmine-server-off");
        }
    }
    /** {@code /veinmap}: the ore map menu. */
    void veinMap(CommandSender sender) {
        if (!(sender instanceof Player player)) say(sender, "player-only");
        else if (!oreMap.enabled()) say(sender, "feature-off");
        else if (oreMapMenu == null) say(sender, "map-needs-core");
        else oreMapMenu.open(player);
    }
    private void guarded(CommandSender sender, Runnable action) {
        try {
            action.run();
        } catch (Exception failure) {
            getLogger().warning("Command failed: " + failure);
            say(sender, "failed");
        }
    }
    void status(CommandSender sender) {
        guarded(sender, () -> {
            say(sender, "status", settings.worlds(), settings.rules().size(), generated.sum(), placed.sum());
            Regrowth tracker = regrowth;
            if (tracker == null || !tracker.enabled()) say(sender, "status-regrowth-off");
            else {
                int[] veins = tracker.counts();
                say(sender, "status-regrowth", veins[0], veins[1], veins[2], tracker.maxCells());
            }
            say(sender, prospecting.enabled() ? "status-prospecting" : "status-prospecting-off",
                    prospecting.item().getKey().getKey(), prospecting.radius());
            if (prospecting.enabled() && !prospecting.hidden().isEmpty())
                say(sender, "status-prospecting-hidden", String.join(", ", prospecting.hidden().stream()
                        .map(family -> oreName(sender, family)).sorted().toList()));
            if (veinMining.enabled()) say(sender, "status-veinmine", veinMining.maxBlocks(),
                    word(sender, veinMining.sneak() ? "status-sneak" : "status-no-sneak"));
            else say(sender, "status-veinmine-off");
            say(sender, miningSafety.enabled() ? "status-safety-on" : "status-safety-off");
            if (!oreMap.enabled()) say(sender, "status-map-off");
            else if (oreMapMenu == null) say(sender, "status-map-no-core");
            else say(sender, "status-map", oreMap.depth());
            if (claimsEnabled()) say(sender, "status-claims", claimMinutes(), claimMaxBlocks());
            else say(sender, "status-claims-off");
            DeepVeins.Options deep = deepVeins == null ? null : deepVeins.options();
            if (deepVeinsActive(deep, settings)) say(sender, "status-deep", deep.players(), deep.radius(), deep.maxY());
            else say(sender, "status-deep-off");
        });
    }
    void reloadCommand(CommandSender sender) {
        guarded(sender, () -> {
            Settings validated;
            Prospecting.Options nextProspecting;
            VeinMining.Options nextVeinMining;
            OreMap.Options nextOreMap;
            MiningSafety.Options nextSafety;
            Feature.Switches nextSwitches;
            try {
                YamlConfiguration next = readConfigFile(new java.io.File(getDataFolder(), "config.yml"), bundledConfig());
                validated = Settings.read(next);
                DeepVeins.Options.read(next);
                nextProspecting = Prospecting.Options.read(next);
                nextVeinMining = VeinMining.Options.read(next);
                nextOreMap = OreMap.Options.read(next);
                nextSafety = MiningSafety.Options.read(next);
                nextSwitches = Feature.Switches.read(next);
                Settings.warnRanges(next, getLogger()::warning);
                warnConfiguration(validated);
            } catch (Exception invalid) {
                getLogger().severe("config.yml not reloaded (the file was not changed), previous settings stay active: " + reason(invalid));
                say(sender, "reload-failed", reason(invalid));
                return;
            }
            settings = validated;
            prospecting = nextProspecting;
            veinMining = nextVeinMining;
            oreMap = nextOreMap;
            miningSafety = nextSafety;
            switches = nextSwitches;
            if (!claimsEnabled()) { claims.clear(); releases.clear(); swaps.clear(); }
            previews.clear();
            prospectCooldowns.clear();
            if (oreMapMenu != null) oreMapMenu.clearCooldowns();
            reloadConfig();
            configureRegrowth();
            if (deepVeins != null) deepVeins.apply();
            if (texts != null) texts.reload();
            if (core != null) flags = core.flags(this);
            updateTutorial();
            updatePreviewMenu();
            applySwitches();
            applyRankings();   // rankings.enabled and mining-journal.enabled apply without a restart
            say(sender, "reloaded");
        });
    }
    private void updateTutorial() {
        if (core == null) return;
        try {
            if (on(Feature.TUTORIAL)) core.registerTutorial(this);
            else core.hideTutorial(this);
        } catch (RuntimeException | LinkageError unavailable) { getLogger().fine("Tutorial unavailable: " + unavailable); }
    }

    @Override public java.io.InputStream getResource(String name) {
        var original = super.getResource(name);
        if (original == null) return null;
        if (name.equals("setup.yml") && getServer() != null) {
            var worlds = getServer().getWorlds().stream().map(World::getName).toList();
            // Core asks for setup.yml before it writes a fresh config.yml (Core 0.84.0: gameplay features off): read the file as it
            // is now instead of getConfig(), which would cache the jar defaults (1.26.0).
            var file = new java.io.File(getDataFolder(), "config.yml");
            List<String> configured = (file.isFile() ? YamlConfiguration.loadConfiguration(file) : bundledConfig()).getStringList("worlds");
            return worlds.isEmpty() ? original : Guides.setup(original, worlds, configured);
        }
        if (settings == null || !name.matches("tutorial(?:_[a-z_]+)?\\.yml")) return original;
        String locale = name.equals("tutorial.yml") ? "en" : name.substring(9, name.length() - 4);
        try (var language = super.getResource("lang/" + locale + ".yml")) {
            if (language == null) return original;
            var words = YamlConfiguration.loadConfiguration(new java.io.InputStreamReader(language, java.nio.charset.StandardCharsets.UTF_8));
            return Guides.tutorial(original, words, prospecting, veinMining, oreMap.enabled(), on(Feature.JOURNAL));
        } catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
    }

    private void updatePreviewMenu() {
        if (core == null) return;
        try { core.registerPreview(this); }
        catch (RuntimeException | LinkageError unavailable) { getLogger().fine("Preview menu unavailable: " + unavailable); }
    }

    void preview(Player player) { preview(player, false); }

    private java.util.function.Predicate<Generation.Position> editable(Player player, int x, int z) {
        var world = player.getWorld();
        java.util.function.Predicate<Generation.Position> area = core == null ? p -> true : core.editable(this, player, x, z);
        return p -> {
            if (!area.test(p)) return false;
            var block = world.getBlockAt(p.x(), p.y(), p.z());
            return !ChunkMarks.placed(block) && !(block.getState() instanceof org.bukkit.block.TileState);
        };
    }

    void preview(Player player, boolean menu) {
        if (off(player, Feature.CHUNK_PREVIEW)) return;
        guarded(player, () -> {
            World w = player.getWorld();
            int x = player.getLocation().getBlockX() >> 4, z = player.getLocation().getBlockZ() >> 4;
            if (!settings.worlds().contains(w.getName()) || !w.isChunkLoaded(x, z)) {
                say(player, "world-disabled");
                return;
            }
            Map<String, Integer> materials = new java.util.TreeMap<>();
            Generation.Plan plan = Generation.plan(Generation.world(w), w.getSeed(), x, z, settings, materials::putAll, editable(player, x, z));
            var result = plan.result();
            Preview preview = new Preview(w.getUID(), x, z, settings, System.nanoTime() + 30_000_000_000L, plan);
            previews.put(player.getUniqueId(), preview);
            if (w.getChunkAt(x, z).getInhabitedTime() > 0) say(player, "preview-inhabited");
            say(player, "preview", x, z, result.removed(), result.placed());
            materials.entrySet().stream().sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                    .limit(8).forEach(entry -> say(player, "preview-material", entry.getKey(), entry.getValue()));
            if (materials.size() > 8) say(player, "preview-material-more", materials.size() - 8);
            if (menu && oreMapMenu != null)
                oreMapMenu.confirmPreview(player, preview, result.removed(), result.placed());
        });
    }
    void finishPreview(Player player, Preview expected, boolean applyChanges) {
        if (!player.hasPermission("vystormveins.admin")) { say(player, "denied"); return; }
        if (previews.get(player.getUniqueId()) != expected) { say(player, "preview-needed"); return; }
        if (applyChanges) apply(player); else cancel(player);
    }

    void cancel(Player player) {
        if (off(player, Feature.CHUNK_PREVIEW)) return;
        guarded(player, () -> {
            if (previews.remove(player.getUniqueId()) == null) {
                say(player, "no-preview");
                return;
            }
            say(player, "cancelled");
        });
    }
    void apply(Player player) {
        if (off(player, Feature.CHUNK_PREVIEW)) return;
        guarded(player, () -> {
            Preview p = previews.remove(player.getUniqueId());
            if (p != null && System.nanoTime() > p.expires) {
                say(player, "preview-expired");
                return;
            }
            if (p == null || System.nanoTime() > p.expires || p.settings != settings || !player.getWorld().getUID().equals(p.world)
                    || player.getLocation().getBlockX() >> 4 != p.x || player.getLocation().getBlockZ() >> 4 != p.z
                    || !player.getWorld().isChunkLoaded(p.x, p.z)) {
                        say(player, "preview-needed");
                        return;
                    }
            var world = Generation.world(player.getWorld());
            if (!p.plan.matches(world) || !p.plan.changes().stream().map(Generation.Change::at).allMatch(editable(player, p.x, p.z))) { say(player, "preview-needed"); return; }
            try {
                var directory = getDataFolder().toPath().resolve("regeneration-history");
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
                getLogger().severe("Could not save regeneration backup: " + reason(failure));
                say(player, "failed");
                return;
            }
            p.plan.apply(world);
            CoreOrigins.applied(player.getWorld().getChunkAt(p.x, p.z), p.plan);
            if (regrowth != null) regrowth.generated(p.world, p.plan.ores());
            var result = p.plan.result();
            say(player, "applied", result.removed(), result.placed());
        });
    }
    /**
     * config.yml as /vveins reload reads it, the same way the start reads {@link #getConfig()}: Bukkit gives that one
     * the jar's config.yml as defaults, so a config without a {@code deep-veins} section (from before 1.18.0) generates
     * deep veins with the jar's values. Only that section falls back here: a missing {@code deposits} section is still
     * rejected, and a missing {@code vein-mining} or {@code ore-map} section still means off (their switches are read
     * with an explicit default, which Bukkit takes before the defaults section, at start as on reload).
     */
    static YamlConfiguration readConfigFile(java.io.File file, YamlConfiguration bundled) throws Exception {
        YamlConfiguration next = new YamlConfiguration();
        next.load(file);
        YamlConfiguration defaults = new YamlConfiguration();
        org.bukkit.configuration.ConfigurationSection deep = bundled.getConfigurationSection("deep-veins");
        if (deep != null) for (String key : deep.getKeys(true))
            if (!deep.isConfigurationSection(key)) defaults.set("deep-veins." + key, deep.get(key));
        next.setDefaults(defaults);
        return next;
    }

    /** /vveins status says "on" only while the deep-vein generation rule really is in the active settings. */
    static boolean deepVeinsActive(DeepVeins.Options deep, Settings settings) {
        return deep != null && deep.enabled() && settings != null
                && settings.rules().stream().anyMatch(rule -> rule.id().equals(DeepVeins.DEPOSIT));
    }

    /** Short, single-line reason for a rejected reload, safe to show in chat. */
    static String reason(Throwable failure) {
        // a YAML error: line and column of the problem (SnakeYAML's first line names only what it was parsing)
        if (failure instanceof org.bukkit.configuration.InvalidConfigurationException) return YamlCheck.describe(failure);
        String message = failure.getMessage();
        if (message == null || message.isBlank()) return failure.getClass().getSimpleName();
        String line = message.strip().lines().findFirst().orElse(message).strip();
        return line.length() > 160 ? line.substring(0, 157) + "..." : line;
    }
    void say(CommandSender sender, String key, Object... args) {
        if (texts != null) {
            texts.say(sender, key, args);
            return;
        }
        String text = getConfig().getString("messages." + key, key);
        for (int i = 0; i < args.length; i++) text = text.replace("{" + i + "}", String.valueOf(args[i]));
        sender.sendMessage("[VystormVeins] " + text);
    }
    private List<String> adminActions(CommandSender sender) {
        return sender instanceof Player && on(Feature.CHUNK_PREVIEW)
                ? List.of("status", "reload", "preview", "apply", "cancel") : List.of("status", "reload");
    }
    @Override public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (recovery) return command != null && command.getName().equalsIgnoreCase("vveins") && sender.hasPermission("vystormveins.admin")
                && args.length == 1 && "reload".startsWith(args[0].toLowerCase(Locale.ROOT)) ? List.of("reload") : List.of();
        if (command != null && command.getName().equalsIgnoreCase("veinclaim")) {
            return sender instanceof Player && claimsEnabled() && sender.hasPermission("vystormveins.claim")
                    && args.length == 1 && "release".startsWith(args[0].toLowerCase(Locale.ROOT)) ? List.of("release") : List.of();
        }
        if (command != null && command.getName().equalsIgnoreCase("veinpreset")) {
            if (!sender.hasPermission("vystormveins.admin")) return List.of();
            if (args.length == 1) return DensityPreset.NAMES.stream().filter(n -> n.startsWith(args[0])).toList();
            return args.length == 2 && "apply".startsWith(args[1]) ? List.of("apply") : List.of();
        }
        if (command != null && command.getName().equalsIgnoreCase("veinclaimadmin")) return sender instanceof Player
                && sender.hasPermission("vystormveins.admin") && args.length == 1 && "release".startsWith(args[0]) ? List.of("release") : List.of();
        if (command != null && command.getName().equalsIgnoreCase("veinreconcile")) return sender.hasPermission("vystormveins.admin")
                && args.length == 1 ? getServer().getOnlinePlayers().stream().map(Player::getName).filter(n -> n.startsWith(args[0])).toList() : List.of();
        if (command != null && command.getName().equalsIgnoreCase("veinfeedback")) return args.length == 1
                ? List.of("sound", "trail", "details", "rewards").stream().filter(k -> k.startsWith(args[0])).toList() : List.of();
        if (command != null && command.getName().equalsIgnoreCase("veinjournal")) return sender instanceof Player
                && args.length == 1 && "full".startsWith(args[0]) ? List.of("full") : List.of();
        if (command != null && command.getName().equalsIgnoreCase("veinmap")) return List.of();
        if (command != null && command.getName().equalsIgnoreCase("veinmine")) return List.of();
        if (!sender.hasPermission("vystormveins.admin") || args.length != 1) return List.of();
        return adminActions(sender).stream().filter(s -> s.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
    }
}
