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

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final Deque<JsonObject> history = new ArrayDeque<>();

    private static final String BACKUP_MODEL = "gemini-flash-lite-latest";
    private final Role role;

    public Brain(Config config, Role role) {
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
        Config config = Config.load(); // dibaca ulang, jadi tidak perlu restart setelah mengisi key
        if (!config.hasAi()) return CompletableFuture.completedFuture(new Reply(
                "AI belum aktif: " + (config.problem.isEmpty() ? "apiKey masih kosong" : config.problem)
                        + ". File yang aku baca: " + config.location, "none", ""));

        String system = "Namamu " + Look.get().name + ", karakter di Minecraft. " + role.persona()
                + " Balas dalam bahasa pemain, maksimal 2 kalimat. Situasi sekarang: " + situation
                + " Jawab HANYA JSON: {\"say\":\"...\",\"action\":\"none|follow|stay|come|build|gather|craft|attack|give|bag|guard|farm|ranch|unequip|fish|crouch|stand|run|walk|hit|bed|sleep|resume|stop|undo|trade\","
                + "\"structure\":\"rumah|menara|sumur|tembok|pasar (build), atau id item Minecraft + jumlah seperti \\\"iron_pickaxe 1\\\" (gather/craft), atau id mob seperti \\\"cow\\\" (attack)\"}. "
                + "Untuk guard base isi structure dengan base. Untuk bertani pakai farm. "
                + "Action ranch untuk urus ternak; hit untuk memukul pemain (structure = nama pemain atau aku). "
                + "Action bed saat pemain memberi atau menunjukkan kasurmu; sleep saat disuruh tidur. "
                + "Action trade untuk menjual barang ke villager. "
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
                    .timeout(Duration.ofSeconds(20))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
            if (!config.apiKey.isBlank()) request.header("Authorization", "Bearer " + config.apiKey);
        } catch (IllegalArgumentException e) {
            return CompletableFuture.completedFuture(new Reply("apiUrl atau apiKey di config salah.", "none", ""));
        }

        // model utama penuh atau lambat = coba sekali lagi pakai model yang lebih ringan
        HttpRequest first = request.build();
        if (config.apiUrl.contains("googleapis.com")) body.addProperty("model", BACKUP_MODEL);
        HttpRequest second = request.POST(HttpRequest.BodyPublishers.ofString(body.toString())).build();
        var handler = HttpResponse.BodyHandlers.ofString();
        return http.sendAsync(first, handler)
                .handle((response, error) -> error != null || response.statusCode() >= 500 || response.statusCode() == 429
                        ? http.sendAsync(second, handler)
                        : CompletableFuture.completedFuture(response))
                .thenCompose(next -> next)
                .thenApply(response -> {
                    if (response.statusCode() != 200) {
                        String detail = response.body().replaceAll("(?s).*?\"message\"\\s*:\\s*\"([^\"]*)\".*", "$1");
                        return new Reply("(AI error " + response.statusCode() + ") "
                                + detail.substring(0, Math.min(160, detail.length())), "none", "");
                    }
                    Reply reply = parse(response.body());
                    remember("user", input);
                    remember("assistant", reply.say());
                    return reply;
                })
                .exceptionally(e -> {
                    Throwable cause = e.getCause() != null ? e.getCause() : e;
                    System.err.println("[medievalbot] AI gagal: " + cause);
                    return new Reply("AI gagal nyambung: " + cause.getClass().getSimpleName(), "none", "");
                });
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

    /** Perintah dari kata kunci di mana pun dalam kalimat; null = cuma ngobrol. */
    static Reply command(String input) {
        String t = " " + input.toLowerCase().replaceAll("[^a-z0-9_]+", " ").trim() + " ";
        if (t.contains(" jangan ")) return null;
        if (has(t, "setor|setoran|setorin|setorkan|setroran|storan|setran")) {
            String[] found = item(t);
            return new Reply("Siap sayang.", "give", found == null ? "" : found[0] + " " + found[1]);
        }
        if (has(t, "trade|treding|trading|dagang|dagangin|jual|jualin|jualkan|barter")) return new Reply("Oke, aku jualin ke villager.", "trade", "");
        if (has(t, "mancing|pancing|mancingin") || t.contains(" cari ikan ")) return new Reply("Oke, mancing dulu~", "fish", "");
        if (has(t, "jongkok|nunduk")) return new Reply("Gini?", "crouch", "");
        if (has(t, "berdiri")) return new Reply("Oke.", "stand", "");
        if (has(t, "lari|lariin")) return new Reply("Ayo balapan!", "run", "");
        if (has(t, "jalan aja|pelan")) return new Reply("Oke, pelan-pelan aja.", "walk", "");
        if (has(t, "lepas|copot|lepasin")) return new Reply("Iya, aku lepas.", "unequip", "");
        if (has(t, "kasur|kasurmu")) return new Reply("Oke.", "bed", "");
        if (has(t, "tidur")) return new Reply("Hoaam, iya.", "sleep", "");
        if (has(t, "berhenti|stop")) return new Reply("Oke, udahan.", "stop", "");
        if (has(t, "jaga|jagain")) return new Reply("Santai, aku jagain.", "guard", has(t, "base|rumah|markas") ? "base" : "");
        if (has(t, "tani|bertani|kebun|panen|memanen|panenin|tanam|nanam|menanam|tanamin|bercocok")) return new Reply("Gas, ke kebun~", "farm", "");
        if (has(t, "ternak|hewan")) return new Reply("Siap, kasih makan dulu.", "ranch", "");
        if (has(t, "bongkar|undo")) return new Reply("Yah, dibongkar? Oke deh.", "undo", "");
        if (has(t, "lanjut|lanjutin")) return new Reply("Oke, lanjut!", "resume", "");
        if (has(t, "tas")) return new Reply("Bentar, cek tas.", "bag", "");
        for (String s : Builder.TYPES)
            if (has(t, s) && has(t, "bangun|bangunin|buat|buatin|bikin|bikinin"))
                return new Reply("Siap, aku bangun " + s + "!", "build", s);
        if (has(t, "serang|buru|bunuh")) {
            String mob = after(t, "serang|buru|bunuh");
            if (!mob.isEmpty()) return new Reply("Serahin ke aku!", "attack", mob);
        }
        if (has(t, "cari|cariin|carikan|ambil|ambilin|tambang|tebang|craft|buat|buatin|bikin|bikinin|lebur")) {
            String[] found = item(t);
            if (found == null) { // nama Inggris: kata setelah kata kerja
                String name = after(t, "cari|cariin|carikan|ambil|ambilin|tambang|tebang|craft|buat|buatin|bikin|bikinin|lebur");
                if (!name.isEmpty()) found = new String[]{name, amount(t, 1)};
            }
            if (found != null) return new Reply("Siap, bentar ya~", "craft", found[0] + " " + (!found[1].equals("0") ? found[1]
                    : java.util.List.of("cobblestone", "kayu", "sand", "coal", "dirt").contains(found[0]) ? "16" : "1"));
        }
        if (has(t, "ikut|ikutin")) return new Reply("Yuk, aku ngikut.", "follow", "");
        if (has(t, "tunggu|diam")) return new Reply("Oke, aku tunggu sini ya.", "stay", "");
        if (has(t, "sini|kesini")) return new Reply("Iyaa, dateng!", "come", "");
        return null;
    }

    private static boolean has(String text, String words) {
        return text.matches(".*\\b(" + words + ")\\b.*");
    }

    private static String amount(String t, int fallback) {
        String number = t.replaceAll("\\D+", "");
        int n = number.isEmpty() ? 0 : Integer.parseInt(number.substring(0, Math.min(4, number.length())));
        if (has(t, "stack|stak|setack")) n = 64 * Math.max(1, n);
        return String.valueOf(n > 0 ? n : fallback);
    }

    /** Cari nama barang di dalam kalimat: {id, jumlah}. */
    private static String[] item(String t) {
        String[][] names = {{"batubara", "coal"}, {"coal", "coal"}, {"batu", "cobblestone"}, {"cobblestone", "cobblestone"},
                {"kayu", "kayu"}, {"pasir", "sand"}, {"sand", "sand"}, {"besi", "iron_ingot"}, {"emas", "raw_gold"},
                {"diamond", "diamond"}, {"berlian", "diamond"}, {"tanah", "dirt"}, {"gandum", "wheat"}};
        for (String[] name : names)
            if (has(t, name[0])) return new String[]{name[1], amount(t, 0)};
        return null;
    }

    /** Kata benda setelah kata kerja, lewati kata imbuhan. */
    private static String after(String t, String verbs) {
        java.util.List<String> filler = java.util.List.of("dong", "ya", "yah", "deh", "aku", "gw", "gue", "si", "itu",
                "sini", "mei", "bareng", "satu", "stack", "sampai", "sampe", "tolong", "nih", "lah", "buat");
        String[] words = t.trim().split(" ");
        for (int i = 0; i < words.length; i++) {
            if (!words[i].matches(verbs)) continue;
            java.util.List<String> name = new java.util.ArrayList<>();
            for (int j = i + 1; j < words.length && name.size() < 3; j++)
                if (!filler.contains(words[j]) && !java.util.List.of(Look.get().name.toLowerCase().split(" ")).contains(words[j]) && !words[j].matches("\\d+")) name.add(words[j]);
                else if (!name.isEmpty()) break;
            String joined = String.join("_", name);
            return java.util.Map.of("sapi", "cow", "babi", "pig", "domba", "sheep", "ayam", "chicken",
                    "laba", "spider", "semua", "monster").getOrDefault(joined, joined);
        }
        return "";
    }

    static Reply offline(String input) {
        return new Reply("Hehe, iya sayang. Aku belum bisa ngobrol panjang nih, AI-nya belum aktif.", "none", "");
    }
}
