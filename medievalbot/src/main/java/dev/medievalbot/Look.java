package dev.medievalbot;

import com.google.gson.Gson;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Nama dan skin pilihan pemain, diatur dari menu di dalam game. */
public class Look {
    public String name = "Mei";
    public String skin = "";    // nama file di folder skin; kosong = skin bawaan
    public boolean slim = true; // lengan ramping

    private static volatile Look current;

    private static Path file() {
        return FabricLoader.getInstance().getConfigDir().resolve("medievalbot-tampilan.json");
    }

    public static Look get() {
        if (current == null) {
            Look look = null;
            try {
                if (Files.exists(file())) look = new Gson().fromJson(Files.readString(file()), Look.class);
            } catch (IOException | RuntimeException e) {
                System.err.println("[medievalbot] tampilan tidak bisa dibaca: " + e.getMessage());
            }
            if (look == null) look = new Look();
            look.name = clean(look.name);
            if (look.skin == null) look.skin = "";
            current = look;
        }
        return current;
    }

    public static void save(String name, String skin, boolean slim) {
        Look look = new Look();
        look.name = clean(name);
        look.skin = skin;
        look.slim = slim;
        current = look;
        try {
            Files.writeString(file(), new Gson().toJson(look));
        } catch (IOException e) {
            System.err.println("[medievalbot] tampilan tidak bisa disimpan: " + e.getMessage());
        }
    }

    private static String clean(String name) {
        String s = name == null ? "" : name.replaceAll("[^\\p{L}\\p{N}_ ]", "").trim();
        if (s.length() > 16) s = s.substring(0, 16).trim();
        return s.isEmpty() ? "Mei" : s;
    }
}
