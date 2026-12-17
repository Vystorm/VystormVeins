package at.esoren.vystormveins.command;

import at.esoren.vystormveins.Feature;
import at.esoren.vystormveins.Settings;
import at.esoren.vystormveins.VeinsRuntime;
import at.esoren.vystormveins.VeinsSettings;
import at.esoren.vystormveins.language.VeinsTexts;
import at.esoren.vystormveins.mining.DeepVeins;
import at.esoren.vystormveins.mining.MiningSafety;
import at.esoren.vystormveins.mining.VeinMining;
import at.esoren.vystormveins.prospecting.Prospecting;

import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

/** Dispatches fallback commands, preset previews and completions on the server thread only. Internal, not API. */
public final class StandaloneCommands {
    private final VeinsRuntime runtime;

    /** Internal, not API. */
    public StandaloneCommands(VeinsRuntime runtime) { this.runtime = runtime; }

    /** Retains a proposed configuration until confirmation. Any thread. */
    private record PresetPreview(String name, String before, String after, long expires) {}
    private final Map<UUID, PresetPreview> presetPreviews = new java.util.concurrent.ConcurrentHashMap<>();

    private void preset(CommandSender sender, String[] args) {
        if (!sender.hasPermission("vystormveins.admin")) { runtime.say(sender, "denied"); return; }
        if (args.length < 1 || args.length > 2 || !DensityPreset.NAMES.contains(args[0])
                || (args.length == 2 && !args[1].equalsIgnoreCase("apply"))) {
            runtime.say(sender, "command-usage", "/veinpreset mixed | rare-large | frequent-small | deep-rebalance [apply]");
            return;
        }
        try {
            var file = runtime.owner.getDataFolder().toPath().resolve("config.yml");
            String before = java.nio.file.Files.readString(file);
            var proposed = new YamlConfiguration();
            proposed.loadFromString(before);
            List<String> changes;
            if (args[0].equals("deep-rebalance")) changes = DensityPreset.rebalance(proposed);
            else {
                var preset = new YamlConfiguration();
                preset.load(runtime.owner.getDataFolder().toPath().resolve("presets/" + args[0] + ".yml").toFile());
                changes = DensityPreset.overlay(proposed, preset);
            }
            String after = proposed.saveToString();
            if (changes.isEmpty()) { runtime.say(sender, "preset-plan", 0, args[0]); return; }
            proposed.setDefaults(runtime.bundledConfig());
            var checked = Settings.read(proposed);
            DeepVeins.Options.read(proposed);
            Prospecting.Options.read(proposed);
            VeinMining.Options.read(proposed);
            MiningSafety.Options.read(proposed);
            runtime.warnConfiguration(checked);
            if (args.length == 1) {
                for (String change : changes) sender.sendMessage(change);
                if (sender instanceof Player p) presetPreviews.put(p.getUniqueId(),
                        new PresetPreview(args[0], before, after, System.currentTimeMillis() + 60_000));
                runtime.say(sender, "preset-plan", changes.size(), args[0]);
                return;
            }
            if (sender instanceof Player p) {
                var preview = presetPreviews.remove(p.getUniqueId());
                if (preview == null || !preview.name.equals(args[0]) || !before.equals(preview.before)
                        || !after.equals(preview.after) || System.currentTimeMillis() > preview.expires) {
                    runtime.say(sender, "command-usage", "/veinpreset " + args[0]); return;
                }
            }
            var tmp = java.nio.file.Files.createTempFile(file.getParent(), "preset-", ".tmp");
            try {
                java.nio.file.Files.writeString(tmp, after);
                if (!before.equals(java.nio.file.Files.readString(file))) { runtime.say(sender, "failed"); return; }
                java.nio.file.Files.move(tmp, file, java.nio.file.StandardCopyOption.ATOMIC_MOVE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } finally { java.nio.file.Files.deleteIfExists(tmp); }
            runtime.reloadCommand(sender);
        } catch (Exception failure) {
            runtime.say(sender, "reload-failed", VeinsSettings.reason(failure));
        }
    }


    /** Internal, not API. */
    public void forget(UUID id) { presetPreviews.remove(id); }

    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (runtime.recovering()) {
            if (command != null && command.getName().equalsIgnoreCase("vveins") && args.length == 1
                    && args[0].equalsIgnoreCase("reload") && sender.hasPermission("vystormveins.admin")) {
                runtime.retryStart(sender);
                return true;
            }
            // before 1.26.2 every other command answered nothing at all while config.yml was broken
            VeinsTexts.bundledOnly(runtime.owner).say(sender, "config-paused");
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinpreset")) { preset(sender, args); return true; }
        if (command != null && command.getName().equalsIgnoreCase("veinreconcile")) {
            return runtime.reconcile(sender, args);
        }
        if (command != null && command.getName().equalsIgnoreCase("veinclaimadmin")) {
            return runtime.claimAdmin(sender, args);
        }
        if (command != null && command.getName().equalsIgnoreCase("veinfeedback")) {
            if (!(sender instanceof Player player)) { runtime.say(sender, "player-only"); return true; }
            if (args.length != 1 || !List.of("sound", "trail", "details", "rewards").contains(args[0])) {
                runtime.say(player, "command-usage", "/veinfeedback sound | trail | details | rewards");
            } else {
                boolean next = !VeinsRuntime.feedback(player, args[0]);
                runtime.setFeedback(player, args[0], next);
                runtime.say(player, next ? "feedback-on" : "feedback-off", args[0]);
            }
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinjournal")) {
            if (args.length == 0) runtime.journal(sender);
            else if (args.length == 1 && args[0].equalsIgnoreCase("full") && sender instanceof Player) runtime.fullJournal(sender); else runtime.say(sender, "command-usage", "/" + label);
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinclaim")) {
            if (!sender.hasPermission("vystormveins.claim")) runtime.say(sender, "denied");
            else if (args.length == 0) runtime.claimCommand(sender, false);
            else if (args.length == 1 && args[0].equalsIgnoreCase("release")) runtime.claimCommand(sender, true);
            else runtime.say(sender, "command-usage", "/" + label + " [release]");
            return true;
        }
        // Fallback without Vystorm Core 0.45.0; with it, VeinsCommands runs the commands through Core's tree.
        if (command != null && command.getName().equalsIgnoreCase("veinmap")) {
            if (args.length == 0) runtime.veinMap(sender); else runtime.say(sender, "command-usage", "/" + label);
            return true;
        }
        if (command != null && command.getName().equalsIgnoreCase("veinmine")) {
            if (!sender.hasPermission("vystormveins.veinmine")) runtime.say(sender, "denied");
            else if (args.length != 0) runtime.say(sender, "veinmine-usage");
            else runtime.toggleVeinMining(sender);
            return true;
        }
        if (!sender.hasPermission("vystormveins.admin")) {
            runtime.say(sender, "denied");
            return true;
        }
        if (args.length > 1) {
            runtime.say(sender, "usage", label, String.join(" | ", adminActions(sender)));
            return true;
        }
        String action = args.length == 0 ? "status" : args[0].toLowerCase(Locale.ROOT);
        switch (action) {
            case "status" -> runtime.status(sender);
            case "reload" -> runtime.reloadCommand(sender);
            case "preview", "cancel", "apply" -> {
                if (!(sender instanceof Player player)) {
                    runtime.say(sender, "player-only");
                    break;
                }
                if (action.equals("preview")) runtime.preview(player);
                else if (action.equals("cancel")) runtime.cancel(player);
                else runtime.apply(player);
            }
            default -> runtime.say(sender, "usage", label, String.join(" | ", adminActions(sender)));
        }
        return true;
    }
    private List<String> adminActions(CommandSender sender) {
        return sender instanceof Player && runtime.on(Feature.CHUNK_PREVIEW)
                ? List.of("status", "reload", "preview", "apply", "cancel") : List.of("status", "reload");
    }
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (runtime.recovering()) return command != null && command.getName().equalsIgnoreCase("vveins") && sender.hasPermission("vystormveins.admin")
                && args.length == 1 && "reload".startsWith(args[0].toLowerCase(Locale.ROOT)) ? List.of("reload") : List.of();
        if (command != null && command.getName().equalsIgnoreCase("veinclaim")) {
            return sender instanceof Player && runtime.claimsEnabled() && sender.hasPermission("vystormveins.claim")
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
                && args.length == 1 ? runtime.owner.getServer().getOnlinePlayers().stream().map(Player::getName).filter(n -> n.startsWith(args[0])).toList() : List.of();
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
