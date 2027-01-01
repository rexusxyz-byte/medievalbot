package dev.medievalbot;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class Config {
    public String name = "Arya";
    public String apiUrl = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
    public String apiKey = "";
    public String model = "gemini-flash-latest";
    public String personality = "Kamu tukang bangunan abad pertengahan yang ramah, penasaran, agak jenaka, dan punya pendapat sendiri. Kamu setia dan mau disuruh.";
    public int initiativeMinutes = 4; // 0 = tidak pernah mulai ngobrol sendiri

    public transient String problem = "";  // kenapa config tidak terbaca
    public transient String location = "";

    public static Config load() {
        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        Path file = FabricLoader.getInstance().getConfigDir().resolve("medievalbot.json");
        String problem = "";
        try {
            if (Files.exists(file)) {
                Config c = gson.fromJson(Files.readString(file), Config.class);
                if (c != null) {
                    c.location = file.toString();
                    c.apiKey = c.apiKey == null ? "" : c.apiKey.trim();
                    return c;
                }
            } else {
                Files.writeString(file, gson.toJson(new Config()));
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[medievalbot] config tidak bisa dibaca: " + e.getMessage());
            problem = "isi medievalbot.json salah ketik (cek tanda kutip dan koma)";
        }
        Config fallback = new Config();
        fallback.location = file.toString();
        fallback.problem = problem;
        return fallback;
    }

    public boolean hasAi() {
        // server lokal (Ollama) tidak butuh key
        return !apiKey.isBlank() || apiUrl.contains("localhost") || apiUrl.contains("127.0.0.1");
    }
}
