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
            question.add("text", gson.toJsonTree(Map.ofEntries(Map.entry("en", "Where should deposits generate?"), Map.entry("de", "Wo sollen Erze entstehen?"),
                    Map.entry("fr", "Où générer les filons ?"), Map.entry("es", "¿Dónde generar los yacimientos?"), Map.entry("it", "Dove generare i giacimenti?"), Map.entry("pt_br", "Onde gerar jazidas?"),
                    Map.entry("ru", "Где создавать залежи?"), Map.entry("zh_cn", "要在哪个世界生成矿床？"),
                    Map.entry("nl", "Waar moeten ertsafzettingen ontstaan?"), Map.entry("pl", "Gdzie mają powstawać złoża?"), Map.entry("id", "Di mana endapan harus dibuat?"),
                    Map.entry("ja", "鉱床をどこに生成しますか？"), Map.entry("ko", "광상을 어디에 생성할까요?"), Map.entry("tr", "Yataklar nerede oluşsun?"),
                    Map.entry("vi", "Tạo mỏ khoáng ở đâu?"), Map.entry("el", "Πού να δημιουργούνται τα κοιτάσματα;"))));
            var choices = new JsonArray();
            choices.add(gson.toJsonTree(Map.of("id", "keep", "label", Map.ofEntries(Map.entry("en", "Keep configured worlds"), Map.entry("de", "Konfigurierte Welten behalten"),
                    Map.entry("fr", "Garder les mondes configurés"), Map.entry("es", "Mantener los mundos configurados"), Map.entry("it", "Mantieni i mondi configurati"), Map.entry("pt_br", "Manter mundos configurados"),
                    Map.entry("ru", "Сохранить выбор миров"), Map.entry("zh_cn", "保留已配置的世界"),
                    Map.entry("nl", "Ingestelde werelden behouden"), Map.entry("pl", "Zachowaj skonfigurowane światy"), Map.entry("id", "Pertahankan dunia yang dikonfigurasi"),
                    Map.entry("ja", "設定済みのワールドを維持"), Map.entry("ko", "설정된 월드 유지"), Map.entry("tr", "Yapılandırılmış dünyaları koru"),
                    Map.entry("vi", "Giữ các thế giới đã cấu hình"), Map.entry("el", "Διατήρηση των ρυθμισμένων κόσμων")), "set", Map.of("config.yml:worlds", configured))));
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
