package dev.medievalbot;

import com.google.gson.Gson;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Menyimpan letak kasur tiap bot supaya tidak hilang saat game ditutup. */
public final class Homes {
    private Homes() {}

    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("medievalbot-kasur.json");

    private static Map<String, Long> all() {
        try {
            if (Files.exists(FILE)) {
                Map<String, Long> map = new Gson().fromJson(Files.readString(FILE),
                        new TypeToken<Map<String, Long>>() {}.getType());
                if (map != null) return map;
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[medievalbot] data kasur tidak bisa dibaca: " + e.getMessage());
        }
        return new HashMap<>();
    }

    public static BlockPos get(String key) {
        Long packed = all().get(key);
        return packed == null ? null : BlockPos.of(packed);
    }

    public static void set(String key, BlockPos pos) {
        Map<String, Long> map = all();
        map.put(key, pos.asLong());
        try {
            Files.writeString(FILE, new Gson().toJson(map));
        } catch (IOException e) {
            System.err.println("[medievalbot] data kasur tidak bisa disimpan: " + e.getMessage());
        }
    }
}
