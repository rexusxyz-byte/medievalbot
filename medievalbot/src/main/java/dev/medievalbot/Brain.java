package dev.medievalbot;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CompletableFuture;

/** Otak bot: memanggil AI (format OpenAI) dan mengingat percakapan terakhir. */
public class Brain {
    public record Reply(String say, String action, String structure) {}

    private final Config config;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Deque<JsonObject> history = new ArrayDeque<>();

    private final Role role;

    public Brain(Config config, Role role) {
        this.config = config;
        this.role = role;
    }

    private static JsonObject message(String role, String content) {
        JsonObject o = new JsonObject();
        o.addProperty("role", role);
        o.addProperty("content", content);
        return o;
    }

    private synchronized void remember(String role, String content) {
        history.addLast(message(role, content));
        while (history.size() > 16) history.removeFirst();
    }

    public CompletableFuture<Reply> think(String input, String situation) {
        if (!config.hasAi()) return CompletableFuture.completedFuture(offline(input));

        String system = "Namamu " + role.displayName + ", karakter di Minecraft. " + role.persona()
                + " Balas dalam bahasa pemain, maksimal 2 kalimat. Situasi sekarang: " + situation
                + " Jawab HANYA JSON: {\"say\":\"...\",\"action\":\"none|follow|stay|come|build|gather|craft|attack|give|bag|guard|farm|ranch|hit|bed|sleep|resume|stop|undo\","
                + "\"structure\":\"rumah|menara|sumur|tembok|pasar (build), atau id item Minecraft + jumlah seperti \\\"iron_pickaxe 1\\\" (gather/craft), atau id mob seperti \\\"cow\\\" (attack)\"}. "
                + "Untuk guard base isi structure dengan base. Untuk bertani pakai farm. "
                + "Action ranch untuk urus ternak; hit untuk memukul pemain (structure = nama pemain atau aku). "
                + "Action bed saat pemain memberi atau menunjukkan kasurmu; sleep saat disuruh tidur. "
                + "Satu stack = 64. Untuk kayu tanpa jenis, pakai id kayu. "
                + "Kamu pembantu setia pemain: kalau disuruh, langsung kerjakan. "
                + "Pakai action selain none hanya kalau pemain memang menyuruh.";

        JsonArray messages = new JsonArray();
        messages.add(message("system", system));
        synchronized (this) { history.forEach(messages::add); }
        messages.add(message("user", input));

        JsonObject body = new JsonObject();
        body.addProperty("model", config.model);
        body.add("messages", messages);

        HttpRequest.Builder request;
        try {
            request = HttpRequest.newBuilder(URI.create(config.apiUrl))
                    .timeout(Duration.ofSeconds(45))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
            if (!config.apiKey.isBlank()) request.header("Authorization", "Bearer " + config.apiKey);
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(new Reply("apiUrl atau apiKey di config salah.", "none", ""));
        }

        return http.sendAsync(request.build(), HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> {
                    if (response.statusCode() != 200) {
                        Reply fallback = offline(input);
                        return new Reply("(AI error " + response.statusCode() + ") " + fallback.say(),
                                fallback.action(), fallback.structure());
                    }
                    Reply reply = parse(response.body());
                    remember("user", input);
                    remember("assistant", reply.say());
                    return reply;
                })
                .exceptionally(e -> offline(input));
    }

    private static Reply parse(String raw) {
        String content = JsonParser.parseString(raw).getAsJsonObject()
                .getAsJsonArray("choices").get(0).getAsJsonObject()
                .getAsJsonObject("message").get("content").getAsString();
        int start = content.indexOf('{'), end = content.lastIndexOf('}');
        if (start >= 0 && end > start) {
            try {
                JsonObject o = JsonParser.parseString(content.substring(start, end + 1)).getAsJsonObject();
                return new Reply(text(o, "say"), text(o, "action"), text(o, "structure"));
            } catch (RuntimeException ignored) {
                // bukan JSON valid: anggap obrolan biasa
            }
        }
        return new Reply(content, "none", "");
    }

    private static String text(JsonObject o, String key) {
        return o.has(key) && !o.get(key).isJsonNull() ? o.get(key).getAsString() : "";
    }

    /** Tanpa AI: kenali perintah dari kata kunci. */
    static Reply offline(String input) {
        String t = input.toLowerCase();
        if (t.contains("kasur")) return new Reply("Oke.", "bed", "");
        if (t.contains("tidur")) return new Reply("Hoaam, oke.", "sleep", "");
        java.util.List<String> words = java.util.List.of(t.split("\\W+"));
        if (words.contains("setor")) return new Reply("Siap.", "give", "");
        if (words.contains("tas")) return new Reply("Cek tas dulu.", "bag", "");
        if (t.contains("jaga")) return new Reply("Tenang, aku jagain.", "guard", t.contains("base") || t.contains("rumah") ? "base" : "");
        if (t.contains("tani") || t.contains("kebun") || t.contains("panen")) return new Reply("Oke.", "farm", "");
        if (t.contains("lanjut")) return new Reply("Lanjut kerja.", "resume", "");
        for (String s : Builder.TYPES) {
            if (t.contains(s) && (t.contains("bangun") || t.contains("buat") || t.contains("bikin")))
                return new Reply("Siap, aku bangun " + s + "!", "build", s);
        }
        if (t.contains("ternak") || t.contains("hewan")) return new Reply("Oke.", "ranch", "");
        if (words.contains("pukul")) return new Reply("Oke.", "hit", t.substring(t.indexOf("pukul") + 5).trim());
        String[] parts = t.trim().split("\\s+", 2);
        if (parts.length == 2) {
            String verb = parts[0];
            String rest = parts[1].replaceAll("\\b(bareng|dong|ya|sampai|sampe|sebanyak)\\b", "");
            boolean stack = rest.matches(".*\\bstac?k\\b.*");
            String count = rest.replaceAll("\\D+", "");
            if (stack) count = String.valueOf(64 * (count.isEmpty() ? 1 : Integer.parseInt(count)));
            String name = rest.replaceAll("\\b(satu|stac?k)\\b|\\d+", "").trim().replaceAll("\\s+", "_");
            name = java.util.Map.ofEntries(java.util.Map.entry("batu", "cobblestone"),
                    java.util.Map.entry("pasir", "sand"), java.util.Map.entry("besi", "iron_ingot"),
                    java.util.Map.entry("batubara", "coal"), java.util.Map.entry("sapi", "cow"),
                    java.util.Map.entry("babi", "pig"), java.util.Map.entry("domba", "sheep"),
                    java.util.Map.entry("ayam", "chicken"), java.util.Map.entry("laba", "spider")).getOrDefault(name, name);
            if (java.util.List.of("serang", "buru", "bunuh").contains(verb))
                return new Reply("Oke, aku serang " + name + ".", "attack", name);
            if (java.util.List.of("cari", "ambil", "tambang", "tebang", "craft", "buat", "bikin", "lebur").contains(verb))
                return new Reply("Oke.", "craft", name + " " + (count.isEmpty() ? "1" : count));
        }
        if (t.contains("ikut")) return new Reply("Ayo, aku di belakangmu.", "follow", "");
        if (t.contains("tunggu") || t.contains("diam")) return new Reply("Aku tunggu di sini.", "stay", "");
        if (t.contains("sini")) return new Reply("Datang!", "come", "");
        if (words.contains("stop") || t.contains("berhenti")) return new Reply("Oke, berhenti.", "stop", "");
        if (t.contains("undo") || t.contains("bongkar")) return new Reply("Aku bongkar yang terakhir.", "undo", "");
        return new Reply("Otak AI-ku belum aktif, tapi aku paham: ikut, tunggu, sini, bangun rumah.", "none", "");
    }
}
