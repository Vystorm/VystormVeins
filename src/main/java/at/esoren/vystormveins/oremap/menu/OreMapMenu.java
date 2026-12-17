package at.esoren.vystormveins.oremap.menu;

import at.esoren.vystormveins.Feature;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.claims.MiningClaims;
import at.esoren.vystormveins.claims.internal.ReleasePrompt;
import at.esoren.vystormveins.generation.GenerationService;
import at.esoren.vystormveins.core.CoreComponents;
import at.esoren.vystormveins.platform.Ticks;
import at.esoren.vystormveins.core.VeinsFlags;
import at.esoren.vystormveins.oremap.OreMap;
import at.esoren.vystormveins.prospecting.Prospecting;

import Vystorm.vystorm_core.API;
import Vystorm.vystorm_core._uiMethods.autoGui.GuiCallbacks;
import Vystorm.vystorm_core._uiMethods.menu.MenuCategory;
import java.util.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;

/**
 * Ore map: a panel with a chest fallback for the 9 x 5 chunks around the player, showing ores in a band around the
 * player's height. Only loaded chunks are read; the snapshots are counted off the server thread. Needs Vystorm Core
 * (managed inventories and the /vmenu entry); only created when Core is installed.
 * Server thread only. Internal, not API.
 */
public final class OreMapMenu {
    private static final int SIZE = 54, INFO = 45, HUB = 46, REFRESH = 47, FILTER = 49, CLOSE = 53;
    /** "My mining" (1.24.0): vein mining switch, journal, release the claim. */
    static final int VEIN = 50, JOURNAL = 51, CLAIM = 52;
    private final VeinsRuntime plugin;
    private final API core;
    private final Map<UUID, Long> cooldowns = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, String> filters = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Object> scanning = new java.util.concurrent.ConcurrentHashMap<>();
    private Screen screen;

    /** The panel screen; the chest menu is the fallback when it cannot be registered or opened. Server thread only. */
    interface Screen {
        boolean openMine(Player player);
        boolean open(Player player, View view);
        void forget(UUID player);
        void clear();
    }

    /** One open map: what was scanned, where, and the current ore filter. Server thread only. */
    static final class View {
        final List<OreMap.Tile> tiles; final UUID world; final int centreX, centreZ, fromY, toY;
        String filter;
        /** The chest's release button was clicked once; the second click releases. */
        ReleasePrompt release;
        MiningClaims.Claim displayed;
        long lastSeconds;
        boolean ticking;
        boolean cooldownRefreshScheduled;
        void disarmUnlessClaim(int slot) { if (slot != CLAIM) release = null; }

        boolean confirmClaim(MiningClaims.Claim current, long now) {
            if (displayed != current || current == null) { release = null; return false; }
            if (release != null && release.matches(current, now)) { release = null; return true; }
            release = ReleasePrompt.arm(current, now);
            return false;
        }

        boolean personal() { return world == null; }
        int slot(int action) { return personal() ? action - INFO : action; }
        View(List<OreMap.Tile> tiles, UUID world, int centreX, int centreZ, int fromY, int toY) {
            this.tiles = tiles; this.world = world; this.centreX = centreX; this.centreZ = centreZ; this.fromY = fromY; this.toY = toY;
        }
    }

    /** Internal, not API. */
    public OreMapMenu(VeinsRuntime plugin, API core) {
        this.plugin = plugin;
        this.core = core;
        try {
            screen = new OreMapPanel(plugin, this, core.gui().panels());
        } catch (RuntimeException unavailable) {
            plugin.owner.getLogger().fine("Ore map panels unavailable: " + unavailable);
        }
        core.gui().registerMenu(plugin.owner, "ore-map", player -> plugin.word(player, "map-menu-title"),
                Material.FILLED_MAP, player -> plugin.oreMap().enabled() && player.hasPermission("vystormveins.map"), this::open,
                MenuCategory.WORLD.group(), player -> plugin.word(player, "map-menu-description"));
        core.gui().registerMenu(plugin.owner, "my-mining", p -> plugin.word(p, "mine-tab"), Material.IRON_PICKAXE,
                this::canMine, this::openMine, MenuCategory.WORLD.group(), p -> plugin.word(p, "mine-description"));
    }

    /** Internal, not API. */
    public void confirmPreview(Player player, GenerationService.Preview preview, int removed, int placed) {
        Component summary = plugin.texts().component(player, "preview-summary", preview.x(), preview.z(), removed, placed);
        if (core.compat().server().hasDialogs()) {
            try {
                previewDialog(player, preview, summary);
                return;
            } catch (RuntimeException | LinkageError unavailable) {
                plugin.owner.getLogger().fine("Chunk preview dialog unavailable: " + unavailable);
            }
        }
        previewChest(player, preview, summary);
    }

    private void previewDialog(Player player, GenerationService.Preview preview, Component summary) {
        var dialog = new Vystorm.vystorm_core.compat.dialog.DialogRequest(
                plugin.texts().component(player, "preview-apply"),
                List.of(Vystorm.vystorm_core.compat.dialog.DialogBody.plainMessage(summary)), List.of(),
                List.of(new Vystorm.vystorm_core.compat.dialog.DialogButton(plugin.texts().component(player, "apply-button"),
                        (p, response) -> plugin.finishPreview(p, preview, true))),
                p -> p == player && p.isOnline() && p.hasPermission("vystormveins.admin"),
                () -> plugin.finishPreview(player, preview, false), plugin.word(player, "cancel-button"), 2);
        core.dialogs().open(plugin.owner, player, dialog);
    }

    private void previewChest(Player player, GenerationService.Preview preview, Component summary) {
        Inventory inventory = core.gui().createInventory(plugin.owner, null, player.getUniqueId(), 9,
                plugin.word(player, "preview-apply"), new GuiCallbacks() {
                    @Override public void click(InventoryClickEvent event) {
                        event.setCancelled(true);
                        int slot = event.getRawSlot();
                        if (slot != 3 && slot != 5) return;
                        Inventory clicked = event.getInventory();
                        VeinsRuntime.ticks(plugin).entity(player, () -> {
                            if (!player.isOnline() || core.compat().inventory().top(player.getOpenInventory()) != clicked) return;
                            player.closeInventory();
                            plugin.finishPreview(player, preview, slot == 3);
                        });
                    }
                });
        inventory.setItem(3, item(Material.LIME_DYE, plugin.texts().component(player, "apply-button"), List.of(summary)));
        inventory.setItem(5, item(Material.RED_DYE, plugin.texts().component(player, "cancel-button"), List.of(summary)));
        player.openInventory(inventory);
    }

    void hub(Player player) { scanning.remove(player.getUniqueId()); player.performCommand("vmenu"); }

    boolean canMine(Player player) {
        return plugin.owner.isEnabled() && ((plugin.on(Feature.VEIN_MINING) && player.hasPermission("vystormveins.veinmine"))
                || (plugin.claimsEnabled() && player.hasPermission("vystormveins.claim"))
                || (plugin.on(Feature.JOURNAL) && player.hasPermission("vystormveins.journal")));
    }

    void openMine(Player player) {
        if (!canMine(player)) { plugin.say(player, "denied"); return; }
        scanning.remove(player.getUniqueId());
        if (screen != null) {
            try { if (screen.openMine(player)) return; }
            catch (RuntimeException unavailable) { plugin.owner.getLogger().fine("My mining panel unavailable: " + unavailable); }
        }
        mineChest(player);
    }

    void mineChest(Player player) { showChest(player, new View(List.of(), null, 0, 0, 0, 0)); }

    long remaining(Player player) {
        return Math.max(0, (cooldowns.getOrDefault(player.getUniqueId(), 0L) - System.currentTimeMillis() + 999) / 1000);
    }

    /** Internal, not API. */
    public void forget(UUID player) {
        filters.remove(player);
        cooldowns.remove(player); scanning.remove(player);
        if (screen != null) screen.forget(player);
    }
    /** Internal, not API. */
    public void clearCooldowns() { cooldowns.clear(); scanning.clear(); if (screen != null) screen.clear(); }

    /** Clickable chat line under a rod result that opens the map. Internal, not API. */
    public void hint(Player player) {
        CoreComponents.send(core, player, Component.text("[VystormVeins] ", net.kyori.adventure.text.format.NamedTextColor.DARK_GRAY)
                .append(plugin.texts().component(player, "map-hint")).append(Component.space())
                .append(CoreComponents.button(core, plugin.word(player, "map-button"), plugin.word(player, "map-button-hover"),
                        "vystormveins.map", this::open)));
    }

    /** Server thread: checks permission and cooldown, snapshots the loaded chunks and opens the map when counted. Internal, not API. */
    public void open(Player player) {
        scan(player, false);
    }

    void openChest(Player player) { scan(player, true); }

    private void scan(Player player, boolean chest) {
        if (!plugin.owner.isEnabled() || !player.isOnline()) return;
        OreMap.Options options = plugin.oreMap();
        if (!options.enabled()) { plugin.say(player, "map-off"); return; }
        if (!player.hasPermission("vystormveins.map")) { plugin.say(player, "denied"); return; }
        if (scanning.containsKey(player.getUniqueId())) { plugin.say(player, "map-scanning-busy"); return; }
        long now = System.currentTimeMillis();
        Long ready = cooldowns.get(player.getUniqueId());
        if (ready != null && now < ready) { plugin.say(player, "map-cooldown", (ready - now + 999) / 1000); return; }
        UUID id = player.getUniqueId();
        Object request = new Object();
        scanning.put(id, request);
        cooldowns.put(id, now + options.cooldownMillis());
        plugin.say(player, "map-scanning");
        try {
            startScan(player, chest, options, request);
        } catch (RuntimeException failure) {
            failedScan(player, request, failure);
        }
    }

    private void failedScan(Player player, Object request, RuntimeException failure) {
        if (!scanning.remove(player.getUniqueId(), request)) return;
        cooldowns.remove(player.getUniqueId());
        plugin.owner.getLogger().warning("Ore scan failed: " + failure);
        if (player.isOnline()) plugin.say(player, "failed");
    }

    private void startScan(Player player, boolean chest, OreMap.Options options, Object request) {
        World world = player.getWorld();
        int cx = player.getLocation().getBlockX() >> 4, cz = player.getLocation().getBlockZ() >> 4, y = player.getLocation().getBlockY();
        int fromY = Math.max(world.getMinHeight(), y - options.depth()), toY = Math.min(world.getMaxHeight() - 1, y + options.depth());
        int minY = world.getMinHeight(), maxY = world.getMaxHeight();
        ChunkSnapshot[] snapshots = new ChunkSnapshot[OreMap.COLUMNS * OreMap.ROWS];
        for (int slot = 0; slot < snapshots.length; slot++) {
            int[] d = OreMap.offset(slot);
            // Folia: only chunks of the player's own region (the loaded ring around him); others stay unscanned
            if (world.isChunkLoaded(cx + d[0], cz + d[1]) && (!Ticks.folia()
                    || VeinsRuntime.ticks(plugin).owns(new Location(world, (cx + d[0]) << 4, 0, (cz + d[1]) << 4))))
                snapshots[slot] = world.getChunkAt(cx + d[0], cz + d[1]).getChunkSnapshot(false, false, false);
        }
        restrict(player, chest, options, request, world, cx, cz, fromY, toY, minY, maxY, snapshots,
                new java.util.BitSet(snapshots.length), 0);
    }

    private void restrict(Player player, boolean chest, OreMap.Options options, Object request, World world,
                          int cx, int cz, int fromY, int toY, int minY, int maxY, ChunkSnapshot[] snapshots,
                          java.util.BitSet restricted, int cursor) {
        if (scanning.get(player.getUniqueId()) != request) return;
        if (!player.isOnline() || !world.equals(player.getWorld()) || plugin.oreMap() != options) {
            scanning.remove(player.getUniqueId());
            return;
        }
        int volume = (toY - fromY + 1) * 256;
        if (plugin.hasProspectingFlags() && volume > 0) {
            int budget = 8192;
            long deadline = System.nanoTime() + 1_000_000;
            while (cursor / volume < snapshots.length && budget-- > 0 && (budget % 32 != 0 || System.nanoTime() < deadline)) {
                int slot = cursor / volume, offset = cursor % volume;
                if (snapshots[slot] == null) { cursor = (slot + 1) * volume; continue; }
                int[] delta = OreMap.offset(slot);
                var location = new Location(world, ((cx + delta[0]) << 4) + (offset & 15),
                        fromY + (offset >> 8), ((cz + delta[1]) << 4) + ((offset >> 4) & 15));
                if (plugin.denied(VeinsFlags.Key.PROSPECTING, player, location, false)) {
                    restricted.set(slot);
                    snapshots[slot] = null;
                    cursor = (slot + 1) * volume;
                } else cursor++;
            }
            if (cursor / volume < snapshots.length) {
                int next = cursor;
                VeinsRuntime.ticks(plugin).entity(player, () -> {
                    try { restrict(player, chest, options, request, world, cx, cz, fromY, toY, minY, maxY, snapshots, restricted, next); }
                    catch (RuntimeException failure) { failedScan(player, request, failure); }
                });
                return;
            }
        }
        Set<String> extra = plugin.depositOres(), hidden = plugin.prospectingOptions().hidden();
        VeinsRuntime.ticks(plugin).async(() -> {
            List<OreMap.Tile> tiles;
            try {
                tiles = count(snapshots, cx, cz, fromY, toY, minY, maxY, extra, hidden, restricted);
            } catch (RuntimeException failure) {
                if (plugin.owner.isEnabled())
                    VeinsRuntime.ticks(plugin).now(() -> failedScan(player, request, failure));
                return;
            }
            if (!plugin.owner.isEnabled()) return;
            VeinsRuntime.ticks(plugin).entity(player, () -> {
                if (!scanning.remove(player.getUniqueId(), request)) return;
                if (!player.isOnline() || !player.getWorld().equals(world) || !plugin.owner.isEnabled()
                        || plugin.oreMap() != options || !player.hasPermission("vystormveins.map")) return;
                View view = new View(tiles, world.getUID(), cx, cz, fromY, toY);
                view.filter = filters.get(player.getUniqueId());
                if (!chest && screen != null) {
                    try { if (screen.open(player, view)) return; }
                    catch (RuntimeException unavailable) {
                        plugin.owner.getLogger().fine("Ore map panel failed to open: " + unavailable);
                    }
                }
                showChest(player, view);
            });
        });
    }

    private static List<OreMap.Tile> count(ChunkSnapshot[] snapshots, int cx, int cz,
                                          int fromY, int toY, int minY, int maxY,
                                          Set<String> extra, Set<String> hidden, java.util.BitSet restricted) {
        List<OreMap.Tile> tiles = new ArrayList<>();
        for (int slot = 0; slot < snapshots.length; slot++) {
            int[] d = OreMap.offset(slot);
            ChunkSnapshot snapshot = snapshots[slot];
            tiles.add(snapshot == null ? new OreMap.Tile(cx + d[0], cz + d[1], false, Map.of(), restricted.get(slot))
                    : new OreMap.Tile(cx + d[0], cz + d[1], true, OreMap.tally((x, by, z) -> snapshot.getBlockType(x, by, z).getKey().toString(),
                            fromY, toY, minY, maxY, extra, hidden)));
        }
        return tiles;
    }

    void showChest(Player player, View view) {
        if (!allowed(player, view)) return;
        Inventory inventory = core.gui().createInventory(plugin.owner, null, player.getUniqueId(), view.personal() ? 9 : SIZE,
                plugin.word(player, view.personal() ? "mine-tab" : "map-title"), new GuiCallbacks() {
                    @Override public void click(InventoryClickEvent event) {
                        event.setCancelled(true);
                        int slot = event.getRawSlot();
                        if (slot < 0 || slot >= event.getInventory().getSize()) return;
                        int action = view.personal() ? slot + INFO : slot;
                        ClickType type = event.getClick();
                        Inventory clicked = event.getInventory();
                        VeinsRuntime.ticks(plugin).entity(player, () -> clicked(player, clicked, view, action, type));
                    }
                });
        render(player, inventory, view);
        player.openInventory(inventory);
        if (!view.personal()) tickChest(player, inventory, view);
    }

    private void clicked(Player player, Inventory inventory, View view, int slot, ClickType type) {
        if (!player.isOnline() || core.compat().inventory().top(player.getOpenInventory()) != inventory) return;
        view.disarmUnlessClaim(slot);
        if (slot == HUB) { hub(player); return; }
        if (slot == CLOSE) { player.closeInventory(); return; }
        if (!allowed(player, view)) return;
        if (!view.personal() && slot == REFRESH) { render(player, inventory, view); openChest(player); return; }
        if (!view.personal() && slot == FILTER) {
            view.filter = OreMap.cycle(OreMap.families(view.tiles), view.filter, type.isRightClick() ? -1 : 1);
            rememberFilter(player, view.filter);
            render(player, inventory, view);
            return;
        }
        if (slot == VEIN || slot == JOURNAL || slot == CLAIM) {
            MyMining mine = MyMining.of(plugin, player);
            if (slot == VEIN && mine.veinMining() != null) MyMining.setVeinMining(plugin, player, !mine.veinMining());
            if (slot == CLAIM && mine.claims() && mine.claim() != null) {
                MiningClaims.Claim current = mine.claim().source();
                if (view.confirmClaim(current, System.currentTimeMillis())) plugin.releaseClaim(player, current);
                else if (view.release != null) tickChest(player, inventory, view);
            }
            if (slot == JOURNAL && mine.journal() != null) plugin.journal(player);
            render(player, inventory, view);
            return;
        }
        mine(player, inventory, view, MyMining.of(plugin, player));
        if (view.personal()) return;
        describe(player, view, slot);
    }

    boolean allowed(Player player, View view) {
        if (view.personal()) return player.isOnline() && canMine(player);
        return plugin.owner.isEnabled() && player.isOnline() && plugin.oreMap().enabled()
                && player.hasPermission("vystormveins.map") && player.getWorld().getUID().equals(view.world);
    }

    void rememberFilter(Player player, String family) {
        if (family == null) filters.remove(player.getUniqueId());
        else filters.put(player.getUniqueId(), family);
    }

    /** Internal, not API. */
    public static boolean here(Player player, OreMap.Tile tile) {
        var at = player.getLocation();
        return at != null && tile.chunkX() == (at.getBlockX() >> 4) && tile.chunkZ() == (at.getBlockZ() >> 4);
    }

    void describe(Player player, View view, int slot) {
        if (!allowed(player, view) || slot < 0 || slot >= view.tiles.size()) return;
        OreMap.Tile tile = view.tiles.get(slot);
        if (!tile.loaded()) { plugin.say(player, tile.restricted() ? "map-restricted" : "map-chunk-unloaded"); return; }
        String ores = tile.ores().isEmpty() ? plugin.word(player, "map-none")
                : String.join(", ", tile.ores().entrySet().stream().map(e -> plugin.oreName(player, e.getKey()) + " " + e.getValue()).toList());
        var at = player.getLocation();
        int dx = tile.chunkX() - (at.getBlockX() >> 4), dz = tile.chunkZ() - (at.getBlockZ() >> 4);
        if (dx == 0 && dz == 0) { plugin.say(player, "map-chunk-here", ores); return; }
        String heading = Prospecting.heading(dx, dz);
        plugin.say(player, "map-chunk", tile.chunkX(), tile.chunkZ(), Math.round(Math.sqrt(dx * dx + dz * dz) * 16),
                plugin.word(player, "directions." + heading), ores);
    }

    private void render(Player player, Inventory inventory, View view) {
        inventory.setItem(view.slot(HUB), item(Material.COMPASS, plugin.texts().component(player, "map-hub"), List.of()));
        inventory.setItem(view.slot(CLOSE), item(Material.BARRIER, plugin.texts().component(player, "map-close"), List.of()));
        mine(player, inventory, view, MyMining.of(plugin, player));
        if (view.personal()) return;
        for (int slot = 0; slot < view.tiles.size(); slot++) inventory.setItem(slot, tile(player, view, slot));
        inventory.setItem(INFO, item(Material.COMPASS, plugin.texts().component(player, "map-info"),
                List.of(plugin.texts().component(player, "map-info-band", view.fromY, view.toY),
                        plugin.texts().component(player, "map-info-north"),
                        plugin.texts().component(player, "map-info-click"))));
        refreshButton(player, inventory, view);
        String filter = view.filter == null ? plugin.word(player, "map-filter-all") : plugin.oreName(player, view.filter);
        inventory.setItem(FILTER, item(view.filter == null ? Material.HOPPER : OreMap.icon(view.filter),
                plugin.texts().component(player, "map-filter", filter), List.of(plugin.texts().component(player, "map-filter-hint"))));
    }

    private void refreshButton(Player player, Inventory inventory, View view) {
        long seconds = remaining(player);
        view.lastSeconds = seconds;
        Component label = seconds > 0 ? plugin.texts().component(player, "map-refresh-wait", seconds)
                : plugin.texts().component(player, "map-refresh");
        inventory.setItem(REFRESH, item(Material.SPYGLASS, label, List.of()));
    }

    private void tickChest(Player player, Inventory inventory, View view) {
        if (view.ticking || (view.lastSeconds == 0 && view.release == null)) return;
        view.ticking = true;
        VeinsRuntime.ticks(plugin).entityLater(player, 20L, () -> {
            if (!player.isOnline() || core.compat().inventory().top(player.getOpenInventory()) != inventory) return;
            view.ticking = false;
            if (!view.personal() && remaining(player) != view.lastSeconds) refreshButton(player, inventory, view);
            if (view.release != null && System.currentTimeMillis() >= view.release.expires()) {
                view.release = null;
                mine(player, inventory, view, MyMining.of(plugin, player));
            }
            tickChest(player, inventory, view);
        });
    }

    /** The "My mining" buttons of the chest (1.24.0); a part the player may not use stays empty. */
    private void mine(Player player, Inventory inventory, View view, MyMining mine) {
        var t = plugin.texts();
        inventory.setItem(view.slot(VEIN), null);
        inventory.setItem(view.slot(JOURNAL), null);
        inventory.setItem(view.slot(CLAIM), null);
        if (mine.veinMining() != null) {
            List<Component> lore = new ArrayList<>();
            lore.add(t.component(player, "mine-vein-text"));
            if (mine.serverOff()) lore.add(t.component(player, "veinmine-server-off"));
            else lore.add(t.component(player, "mine-click-switch"));
            inventory.setItem(view.slot(VEIN), item(mine.veinMining() ? Material.DIAMOND_PICKAXE : Material.WOODEN_PICKAXE,
                    t.component(player, mine.veinMining() ? "mine-vein-on" : "mine-vein-off"), lore));
        }
        if (mine.journal() != null) {
            MyMining.Journal j = mine.journal();
            List<Component> lore = new ArrayList<>();
            for (MyMining.Line line : j.lines())
                lore.add(t.component(player, "journal-line", line.ore(), line.count(), line.tier(), j.goals(),
                        line.next() == null ? plugin.word(player, "journal-complete") : line.next()));
            lore.add(t.component(player, "journal-goals", j.collectionTier()));
            inventory.setItem(view.slot(JOURNAL), item(Material.WRITABLE_BOOK, t.component(player, "journal-header", j.total(), j.discovered(), j.families()), lore));
        }
        view.displayed = mine.claim() == null ? null : mine.claim().source();
        boolean armed = view.release != null && view.release.matches(view.displayed, System.currentTimeMillis());
        if (!armed) view.release = null;
        if (mine.claims()) {
            List<Component> lore = new ArrayList<>();
            if (mine.claim() == null) lore.add(t.component(player, "claim-none"));
            else {
                lore.add(t.component(player, "mine-claim-status", mine.claim().blocks(), mine.claim().ore(), mine.claim().minutes()));
                lore.add(t.component(player, armed ? "mine-release-again" : "mine-release-click"));
            }
            inventory.setItem(view.slot(CLAIM), item(armed ? Material.REDSTONE : Material.IRON_SHOVEL, t.component(player, "mine-claim"), lore));
        }
    }

    private ItemStack tile(Player player, View view, int slot) {
        OreMap.Tile tile = view.tiles.get(slot);
        boolean here = here(player, tile);
        if (!tile.loaded()) return item(Material.BLACK_STAINED_GLASS_PANE, plugin.texts().component(player, tile.restricted() ? "map-restricted" : "map-unloaded"), List.of());
        String shown = tile.shown(view.filter);
        List<Component> lore = new ArrayList<>();
        for (var ore : tile.ores().entrySet())
            lore.add(plugin.texts().component(player, "map-tile-line", plugin.oreName(player, ore.getKey()), ore.getValue()));
        lore.add(plugin.texts().component(player, slot == OreMap.CENTRE ? "scan-origin" : "map-tile-chunk", tile.chunkX(), tile.chunkZ()));
        Component name = shown == null
                ? emptyLabel(player, tile, here, view.filter)
                : plugin.texts().component(player, here ? "map-here" : "map-tile", plugin.oreName(player, shown), tile.count(shown));
        ItemStack stack = item(shown == null ? (here ? Material.LIME_STAINED_GLASS_PANE : Material.GRAY_STAINED_GLASS_PANE) : OreMap.icon(shown), name, lore);
        if (shown != null) stack.setAmount(OreMap.amount(tile.count(shown)));
        if (here && shown != null) core.compat().platform().editMeta(stack, meta -> meta.setEnchantmentGlintOverride(true));
        return stack;
    }

    Component emptyLabel(Player player, OreMap.Tile tile, boolean here, String filter) {
        if (filter != null && !tile.ores().isEmpty())
            return plugin.texts().component(player, "map-filter-miss", plugin.oreName(player, filter));
        return plugin.texts().component(player, here ? "map-here-empty" : "map-empty");
    }

    private ItemStack item(Material material, Component name, List<Component> lore) {
        ItemStack stack = new ItemStack(material);
        core.compat().platform().editMeta(stack, meta -> {
            CoreComponents.displayName(core, meta, name.decoration(TextDecoration.ITALIC, false));
            CoreComponents.lore(core, meta, lore.stream().map(line -> line.decoration(TextDecoration.ITALIC, false)).toList());
        });
        return stack;
    }
}
