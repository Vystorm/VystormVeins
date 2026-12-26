package at.esoren.vystormveins.language;

import at.esoren.vystormveins.mining.VeinMining;
import at.esoren.vystormveins.prospecting.Prospecting;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.google.gson.*;
import org.bukkit.configuration.file.YamlConfiguration;

/** Builds setup and tutorial resources from active settings. Server thread only. Internal, not API. */
public final class Guides {
    private Guides() {}
    private static InputStream bytes(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }

    /** Internal, not API. */
    public static InputStream setup(InputStream original, List<String> worlds, List<String> configured) {
        try (var reader = new InputStreamReader(original, StandardCharsets.UTF_8)) {
            var setup = JsonParser.parseReader(reader).getAsJsonObject();
            var question = new JsonObject();
            question.addProperty("id", "generation-world");
            question.addProperty("type", "choice");
            question.addProperty("recommended", "keep");
            Gson gson = new Gson();
            question.add("text", gson.toJsonTree(Map.of("en", "Where should deposits generate?", "de", "Wo sollen Erze entstehen?",
                    "fr", "Où générer les filons ?", "es", "¿Dónde generar los yacimientos?", "it", "Dove generare i giacimenti?", "pt_br", "Onde gerar jazidas?",
                    "ru", "Где создавать залежи?", "zh_cn", "要在哪个世界生成矿床？")));
            var choices = new JsonArray();
            choices.add(gson.toJsonTree(Map.of("id", "keep", "label", Map.of("en", "Keep configured worlds", "de", "Konfigurierte Welten behalten",
                    "fr", "Garder les mondes configurés", "es", "Mantener los mundos configurados", "it", "Mantieni i mondi configurati", "pt_br", "Manter mundos configurados",
                    "ru", "Сохранить выбор миров", "zh_cn", "保留已配置的世界"), "set", Map.of("config.yml:worlds", configured))));
            for (String world : worlds) choices.add(gson.toJsonTree(Map.of("id", "world-" + choices.size(),
                    "label", Map.of("en", world), "set", Map.of("config.yml:worlds", List.of(world)))));
            question.add("options", choices);
            setup.getAsJsonArray("questions").add(question);
            return bytes(gson.toJson(setup));
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    /** Internal, not API. */
    public static InputStream tutorial(InputStream original, YamlConfiguration words, Prospecting.Options rod,
                                VeinMining.Options mining, boolean map, boolean journal) {
        try (var reader = new InputStreamReader(original, StandardCharsets.UTF_8)) {
            var guide = YamlConfiguration.loadConfiguration(reader);
            var templates = guide.getMapList("pages");
            List<Map<String,Object>> pages = new ArrayList<>();
            if (rod.enabled()) pages.add(Map.of("title", templates.get(0).get("title"), "text",
                    VeinsTexts.fill(words.getString("guide-rod"), rod.item().name()) + (rod.sneak() ? " " + words.getString("guide-crouch") : "")));
            if (mining.enabled()) pages.add(Map.of("title", templates.get(1).get("title"), "text",
                    VeinsTexts.fill(words.getString("guide-mine"), mining.maxBlocks()) + (mining.sneak() ? " " + words.getString("guide-crouch") : "")));
            if (map || journal || pages.isEmpty()) pages.add(Map.of("title", templates.get(2).get("title"), "text",
                    map && journal ? templates.get(2).get("text") : map ? "/veinmap" : journal ? "/veinjournal" : words.getString("feature-off")));
            guide.set("pages", pages);
            return bytes(guide.saveToString());
        } catch (IOException failure) { throw new UncheckedIOException(failure); }
    }
}
