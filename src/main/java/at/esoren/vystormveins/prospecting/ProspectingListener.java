package at.esoren.vystormveins.prospecting;

import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.core.VeinsFlags;

import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;

/** Scans for deposits and delivers mining feedback on the server thread only. Internal, not API. */
public final class ProspectingListener {
    private final VeinsRuntime runtime;

    /** Internal, not API. */
    public ProspectingListener(VeinsRuntime runtime) { this.runtime = runtime; }

    private final Map<UUID, Long> prospectCooldowns = new java.util.concurrent.ConcurrentHashMap<>();
    private final Map<UUID, Map<String, Long>> claimNotices = new java.util.concurrent.ConcurrentHashMap<>();

    /** Internal, not API. */
    public void forgetCooldown(UUID id) { prospectCooldowns.remove(id); }
    /** Internal, not API. */
    public void forgetNotices(UUID id) { claimNotices.remove(id); }
    /** Internal, not API. */
    public void clearCooldowns() { prospectCooldowns.clear(); }

    /** The "claimed" line at most every three seconds per player, so breaking attempts do not flood the chat. Internal, not API. */
    public void sayBar(Player player, String key, Object... args) {
        long now = System.currentTimeMillis();
        var reasons = claimNotices.computeIfAbsent(player.getUniqueId(), id -> new HashMap<>());
        Long last = reasons.get(key);
        if (last != null && now - last < 3000) return;
        reasons.put(key, now);
        bar(player, key, args);
    }

    private final Map<UUID, Integer> rewards = new java.util.concurrent.ConcurrentHashMap<>();
    /** Internal, not API. */
    public void queueReward(Player miner, int amount) {
        if (!feedback(miner, "rewards")) return;
        UUID id = miner.getUniqueId();
        boolean schedule = !rewards.containsKey(id);
        rewards.merge(id, amount, Integer::sum);
        if (schedule) runtime.ticks().entityLater(miner, 20, () -> {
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
        bar(player, runtime.texts().component(player, key, args));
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
        Prospecting.Options options = runtime.prospectingOptions();
        if (!options.enabled() || event.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        if (event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_AIR && event.getAction() != org.bukkit.event.block.Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (event.getItem() == null || event.getItem().getType() != options.item() || (options.sneak() && !player.isSneaking())
                || !player.hasPermission("vystormveins.prospect")) return;
        if (!player.isSneaking() && runtime.claimsEnabled() && player.hasPermission("vystormveins.claim")
                && event.getClickedBlock() != null
                && Prospecting.family(event.getClickedBlock().getType().getKey().toString(), runtime.depositOres()) != null) return;
        Location action = event.getClickedBlock() == null ? player.getLocation() : event.getClickedBlock().getLocation();
        if (runtime.denied(VeinsFlags.Key.PROSPECTING, player, action, true)) return;
        long now = System.currentTimeMillis();
        Long ready = prospectCooldowns.get(player.getUniqueId());
        if (ready != null && now < ready) {
            sayBar(player, "prospect-cooldown", (ready - now + 999) / 1000);
            return;
        }
        prospectCooldowns.put(player.getUniqueId(), now + options.cooldownMillis());
        World world = player.getWorld();
        Location at = player.getLocation();
        Set<String> extra = runtime.depositOres();
        boolean[] incomplete = {false};
        List<Prospecting.Find> finds = Prospecting.rodScan((x, y, z) -> {
            if (!world.isChunkLoaded(x >> 4, z >> 4)) { incomplete[0] = true; return null; }
            var block = world.getBlockAt(x, y, z);
            String key = block.getType().getKey().toString();
            return Prospecting.family(key, extra) != null && runtime.denied(VeinsFlags.Key.PROSPECTING, player, block.getLocation(), false)
                    ? null : key;
        },
                at.getBlockX(), at.getBlockY(), at.getBlockZ(), options.radius(), world.getMinHeight(), world.getMaxHeight(), extra);
        finds = Prospecting.visible(finds, options.hidden());
        if (finds.isEmpty()) {
            runtime.say(player, incomplete[0] ? "prospect-incomplete" : "prospect-none", options.radius());
            return;
        }
        Prospecting.Find nearest = finds.getFirst();
        String family = nearest.family();
        String name = runtime.oreName(player, family);
        var nearestLine = runtime.texts().component(player, "prospect-line", name, Math.round(nearest.distance()), direction(player, nearest), nearest.count());
        if (runtime.core() == null && runtime.texts().custom("ore-names." + family) == null)
            nearestLine = nearestLine.replaceText(builder -> builder.matchLiteral(name).once()
                    .replacement(net.kyori.adventure.text.Component.translatable(Prospecting.translationKey(family))));
        bar(player, nearestLine);
        if (feedback(player, "details")) for (var find : finds.subList(0, Math.min(options.lines(), finds.size())))
            runtime.say(player, "prospect-line", runtime.oreName(player, find.family()), Math.round(find.distance()), direction(player, find), find.count());
        float pitch = (float) (0.6 + 1.2 * Math.max(0, 1 - nearest.distance() / options.radius()));
        if (feedback(player, "sound")) player.playSound(at, "minecraft:block.amethyst_block.chime", 1f, pitch);
        // The ore position is fixed at scan time, so the later trail bursts still point at it after the player moves.
        int tx = at.getBlockX() + nearest.dx(), ty = at.getBlockY() + nearest.dy(), tz = at.getBlockZ() + nearest.dz();
        if (options.particles() && feedback(player, "trail")) for (long delay : new long[]{0, 10, 20})
            runtime.ticks().entityLater(player, delay, () -> trail(player, world, nearest.family(), tx, ty, tz));
        // One click from the rod to the ore map instead of typing /veinmap.
        if (runtime.oreMapMenu() != null && runtime.oreMap().enabled() && player.hasPermission("vystormveins.map") && !feedback(player, "invited")) {
            runtime.oreMapMenu().hint(player);
            setFeedback(player, "invited", true);
        }
    }
    /** Internal, not API. */
    public static boolean feedback(Player player, String setting) {
        var key = new NamespacedKey("vystormveins", "feedback_" + setting);
        boolean defaultOn = Set.of("sound", "trail", "rewards").contains(setting);
        return player.getPersistentDataContainer().getOrDefault(key, org.bukkit.persistence.PersistentDataType.BYTE,
                (byte)(defaultOn ? 1 : 0)) != 0;
    }

    /** Internal, not API. */
    public void setFeedback(Player player, String setting, boolean value) {
        player.getPersistentDataContainer().set(new NamespacedKey("vystormveins", "feedback_" + setting),
                org.bukkit.persistence.PersistentDataType.BYTE, (byte)(value ? 1 : 0));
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
    /** Internal, not API. */
    public String direction(Prospecting.Find find) {
        return direction(null, find);
    }
    String direction(CommandSender viewer, Prospecting.Find find) {
        String heading = Prospecting.heading(find.dx(), find.dz());
        if (heading == null) return runtime.word(viewer, "directions." + (find.dy() > 0 ? "above" : "below"));
        return runtime.word(viewer, "directions." + heading) + ", " + runtime.word(viewer, "directions." + Prospecting.vertical(find.dy()));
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
}
