package dev.medievalbot.client;

import com.mojang.blaze3d.platform.NativeImage;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

/** Skin buatan pemain: file PNG 64x64 di folder config/medievalbot-skin. */
final class Skins {
    private static final Map<String, Optional<Identifier>> LOADED = new HashMap<>();
    private static int counter;

    static Path folder() {
        Path dir = FabricLoader.getInstance().getConfigDir().resolve("medievalbot-skin");
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            System.err.println("[medievalbot] folder skin tidak bisa dibuat: " + e.getMessage());
        }
        return dir;
    }

    static List<String> list() {
        try (Stream<Path> files = Files.list(folder())) {
            return new ArrayList<>(files.map(p -> p.getFileName().toString())
                    .filter(n -> n.toLowerCase().endsWith(".png")).sorted().toList());
        } catch (IOException e) {
            return new ArrayList<>();
        }
    }

    /** null = file tidak ada atau bukan skin 64x64. */
    static Identifier texture(String file) {
        return LOADED.computeIfAbsent(file, Skins::load).orElse(null);
    }

    static void reload() {
        LOADED.values().forEach(id -> id.ifPresent(Minecraft.getInstance().getTextureManager()::release));
        LOADED.clear();
    }

    private static Optional<Identifier> load(String file) {
        try (InputStream in = Files.newInputStream(folder().resolve(file))) {
            NativeImage image = NativeImage.read(in);
            if (image.getWidth() != 64 || image.getHeight() != 64) {
                image.close();
                return Optional.empty();
            }
            Identifier id = Identifier.fromNamespaceAndPath("medievalbot", "skin_pemain/" + counter++);
            Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(id::toString, image));
            return Optional.of(id);
        } catch (IOException | RuntimeException e) {
            return Optional.empty();
        }
    }
}
