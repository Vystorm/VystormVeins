package at.esoren.vystormveins;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core.CoreApi;
import java.util.UUID;
import net.kyori.adventure.text.Component;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Vystorm Core is optional. This class finds the Core hub and holds it for everything the plugin does with Core;
 * it is touched only while Core is enabled, so {@link VeinsPlugin} and {@link VeinsTexts} link without Core.
 * The Core-based features use Core's managers and therefore need Core {@value #MIN_CORE_VERSION}.
 */
final class CoreLink {
    static final String MIN_CORE_VERSION = "0.84.0";
    private final API core;

    CoreLink(API core) { this.core = core; }

    /**
     * Core's task group for the plugin's later work (Core 0.88.0: work on the thread of a player or a block, also on
     * Folia); an older Core leaves it to {@link PlainTicks}.
     */
    Ticks ticks(org.bukkit.plugin.Plugin plugin) {
        if (!CoreApi.atLeast("0.88.0")) return new PlainTicks(plugin);
        Vystorm.vystorm_core.schedule.TaskGroup group = core.tasks().of(plugin, "veins");
        return new Ticks() {
            @Override public void now(Runnable action) { group.now(action); }
            @Override public void later(long delay, Runnable action) { group.later(delay, action); }
            @Override public void entity(org.bukkit.entity.Entity entity, Runnable action) { group.entity(entity, action); }
            @Override public void entityLater(org.bukkit.entity.Entity entity, long delay, Runnable action) { group.entityLater(entity, delay, action); }
            @Override public void region(org.bukkit.Location at, Runnable action) { group.region(at, action); }
            @Override public void async(Runnable action) { group.async(action); }
            @Override public void teleport(org.bukkit.entity.Entity entity, org.bukkit.Location to) {
                core.compat().platform().teleport(entity, to, org.bukkit.event.player.PlayerTeleportEvent.TeleportCause.PLUGIN);
            }
            @Override public boolean owns(org.bukkit.Location at) { return Vystorm.vystorm_core.schedule.TaskGroup.owns(at); }
            @Override public void close() { group.close(); }
        };
    }

    /** One console line that a feature stays off on this server (Folia), through Core. */
    static void unsupported(org.bukkit.plugin.Plugin plugin, String what) {
        if (!CoreApi.atLeast("0.88.0")) { plugin.getLogger().warning("Not available on Folia: " + what); return; }
        Vystorm.vystorm_core.schedule.TaskGroup.unsupported(plugin,
                Vystorm.vystorm_core.schedule.TaskGroup.ServerFeature.MAIN_THREAD, what);
    }

    /**
     * The link to an enabled Core; {@code null}, with one log line, when the installed Core is older than
     * {@value #MIN_CORE_VERSION}: the Core-based features then stay off and the plugin keeps running.
     */
    static CoreLink connect(VeinsPlugin plugin) {
        if (!CoreApi.atLeast(MIN_CORE_VERSION)) {
            plugin.getLogger().warning("Vystorm Core " + CoreApi.version() + " is installed, but the Core features of VystormVeins "
                    + "(texts in the player's language, ore map, localized commands, regrowth, config menu, tutorial, party claims) "
                    + "need Vystorm Core " + MIN_CORE_VERSION + " or newer. They are switched off; generation, prospecting and "
                    + "vein mining keep working. Please update Core.");
            return null;
        }
        return new CoreLink(CoreApi.api().orElseThrow());
    }

    /**
     * Hands a handler to Core's stages, so Core orders it among all Vystorm plugins; skipped for cancelled events
     * unless {@code receiveCancelled} is set.
     */
    <E extends org.bukkit.event.Event> void handle(org.bukkit.plugin.Plugin plugin, Class<E> type, EventOrder.Stage stage,
            boolean receiveCancelled, java.util.function.Consumer<? super E> handler) {
        core.priority().stages().handle(plugin, type,
                Vystorm.vystorm_core._coreMethods.eventRegulator.EventStage.valueOf(stage.name()), receiveCancelled, handler);
    }

    VeinsFlags flags(VeinsPlugin plugin) {
        return CoreApi.has(CoreApi.Capability.AREA_FLAGS) ? new VeinsFlags.Registered(core, plugin) : VeinsFlags.NONE;
    }

    java.util.function.Predicate<Generation.Position> editable(VeinsPlugin plugin, org.bukkit.entity.Player player, int x, int z) {
        if (!CoreApi.has(CoreApi.Capability.EDIT_ASK)) return p -> true;
        var world = player.getWorld();
        var verdict = core.area().mayEdit(new Vystorm.vystorm_core.blocks.EditAsk(plugin, player.getUniqueId(),
                world, x, z, world.getMinHeight(), world.getMaxHeight() - 1));
        if (verdict instanceof Vystorm.vystorm_core.blocks.EditVerdict.Partial partial)
            return p -> partial.allowed().allowed(p.x(), p.y(), p.z());
        return p -> verdict instanceof Vystorm.vystorm_core.blocks.EditVerdict.Allow;
    }

    /** Update check in /vadmin. */
    void registerUpdates(VeinsPlugin plugin) { core.admin().updates().spigot(plugin, 139880); }

    void registerPreview(VeinsPlugin plugin) {
        if (!plugin.on(Feature.CHUNK_PREVIEW)) {
            core.admin().unregister(plugin);
            return;
        }
        core.admin().register(plugin, new Vystorm.vystorm_core._uiMethods.admin.AdminModule(
                "veins", plugin.texts().ref("switch-names.chunk-preview"), plugin.getName(),
                "vveins", "vystormveins.admin", "vveins preview menu", java.util.List.of()));
    }

    /** config.yml in Core's config menu; {@code reload} runs after a change. */
    void registerConfigMenu(VeinsPlugin plugin, Runnable reload) { core.settings().config().registerAll(plugin, reload, false); }

    void hideTutorial(VeinsPlugin plugin) { core.gui().unregisterMenu(plugin, "tutorial"); }

    void registerTutorial(VeinsPlugin plugin) { core.registerTutorial(plugin); }

    /** The plugin's language bundle, a Core {@code Lang}; typed as Object so that {@link VeinsTexts} links without Core. */
    Object registerLang(JavaPlugin plugin) { return core.lang().register(plugin); }

    /** Sends a component of the plugin's own Adventure library through Core. */
    void send(CommandSender sender, Component text) { CoreComponents.send(core, sender, text); }

    boolean sameParty(UUID a, UUID b) { return core.parties().sameParty(a, b); }

    OreMapMenu oreMapMenu(VeinsPlugin plugin) { return new OreMapMenu(plugin, core); }

    /** Hands the plugin.yml commands to Core's command trees. */
    void adoptCommands(VeinsPlugin plugin) { VeinsCommands.adopt(plugin, core.command()); }

    /** Core version whose command nodes ask a condition at every completion ({@code visibleWhen}) and that has {@code refresh()}. */
    static final String LIVE_COMMANDS_CORE = "0.65.0";

    /** Whether tab completion and help can follow a switch at once (Core {@value #LIVE_COMMANDS_CORE} or newer). */
    static boolean liveCommands() { return CoreApi.atLeast(LIVE_COMMANDS_CORE); }

    /** Sends online players their command list again; nothing with a Core older than {@value #LIVE_COMMANDS_CORE}. */
    void refreshCommands() { if (liveCommands()) core.command().refresh(); }

    Regrowth regrowth(VeinsPlugin plugin) { return new Regrowth(plugin, core.data().files(), core.tasks()); }

    /** Core version that has {@code api.placeholders()}. */
    static final String PLACEHOLDER_CORE = "0.65.0";

    /** The namespace {@code veins} in Core's placeholder registry; false (nothing registered) with a Core older than 0.65.0. */
    boolean registerPlaceholders(VeinsPlugin plugin) {
        if (!CoreApi.atLeast(PLACEHOLDER_CORE)) return false;
        VeinsPlaceholders.register(core.placeholders(), plugin, VeinsPlaceholders.source(plugin), key -> plugin.texts() == null ? key : plugin.texts().ref(key));
        return true;
    }

    // ---- ranking veins:mined (1.23.0, Core 0.67.0) ----

    /** Whether the installed Core has rankings as placeholders (Core 0.67.0, capability placeholder-rankings). */
    static boolean hasRankings() { return CoreApi.has("placeholder-rankings"); }

    /**
     * The copy of the journal totals for the ranking, from {@code rankings.json} (Core's versioned store and atomic
     * files, as regrowth.json); written by a minute timer when something changed. A malformed file throws and is left
     * as it is.
     */
    MinedTotals openTotals(VeinsPlugin plugin) {
        java.nio.file.Path path = plugin.getDataFolder().toPath().resolve("rankings.json");
        Vystorm.vystorm_core._coreMethods.dataStorage.AtomicFilesInterface files = core.data().files();
        Vystorm.vystorm_core.storage.VersionedStore<MinedTotals.State> store = new Vystorm.vystorm_core.storage.VersionedStore<>(
                new Vystorm.vystorm_core.storage.VersionedStore.Backend() {
                    public String read() {
                        try { return java.nio.file.Files.exists(path) ? java.nio.file.Files.readString(path) : null; }
                        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                    }
                    public void write(String text) {
                        try { files.write(path, text.getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
                        catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
                    }
                }, MinedTotals.State.class, 1, java.util.Map.of(), MinedTotals.State::new, null);
        MinedTotals totals = MinedTotals.of(store.load(), store::save);
        core.tasks().of(plugin, "rankings").timer(1200, 1200, () -> {
            try { totals.saveIfDirty(); }
            catch (RuntimeException failure) { plugin.getLogger().warning("rankings.json could not be saved: " + failure); }
        });
        return totals;
    }

    /** Declares or removes veins:mined; returns the refusal, null when it worked or Core has no rankings. */
    Throwable applyRankings(VeinsPlugin plugin, boolean on, java.util.function.Supplier<MinedTotals> totals) {
        java.util.function.UnaryOperator<String> ref = key -> plugin.texts() == null ? key : plugin.texts().ref(key);
        return rankings(hasRankings(), () -> VeinsRankings.apply(plugin, core.placeholders(), on, totals, ref));
    }

    /**
     * Runs {@code declare} (which declares or removes the ranking) only when Core has rankings, so the class naming
     * Core's ranking types is only loaded after this check. Returns the refusal, null when it worked or there was
     * nothing to do. No Core placeholder type in this signature: CoreLink also loads on Core 0.64.0.
     */
    static Throwable rankings(boolean coreHasRankings, Runnable declare) {
        if (!coreHasRankings) return null;
        try {
            declare.run();
            return null;
        } catch (RuntimeException | LinkageError refused) {
            return refused;
        }
    }

    /** Every switch in /vadmin features with its one-line description; keys not named enabled are declared. */
    void declareSwitches(VeinsPlugin plugin) {
        VeinsTexts texts = plugin.texts();
        declareSwitches(core.settings().config(), plugin, texts == null ? null : texts::ref);
    }

    /** What Core receives for {@code /vadmin features}; {@code ref} makes a language ref of a key (FeatureLabelsTest runs this). */
    static void declareSwitches(Vystorm.vystorm_core._uiMethods.settings.ConfigEditorInterface config, org.bukkit.plugin.Plugin plugin,
                                java.util.function.Function<String, String> ref) {
        for (Feature feature : Feature.values()) {
            String description = ref == null ? null : ref.apply(feature.description());
            // A readable name instead of the key path ("Replace natural › Diamond") in /vadmin features (1.22.1).
            String label = ref == null ? null : ref.apply(feature.label());
            config.feature(plugin, feature.path, label, description);
            if (feature == Feature.TUTORIAL)
                config.activation(plugin, feature.path, Vystorm.vystorm_core._uiMethods.settings.SettingPolicy.Activation.RELOAD);
        }
    }
}
