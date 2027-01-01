package dev.medievalbot.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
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

    record Downloaded(String file, boolean slim) {}

    /** Ambil skin pemain asli lewat API resmi Mojang, simpan sebagai username.png. */
    static CompletableFuture<Downloaded> download(String username) {
        if (!username.matches("[A-Za-z0-9_]{1,16}")) return CompletableFuture.completedFuture(null);
        Path dir = folder();
        return CompletableFuture.supplyAsync(() -> {
            try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
                String id = json(http, "https://api.mojang.com/users/profiles/minecraft/" + username)
                        .get("id").getAsString();
                String encoded = json(http, "https://sessionserver.mojang.com/session/minecraft/profile/" + id)
                        .getAsJsonArray("properties").get(0).getAsJsonObject().get("value").getAsString();
                JsonObject skin = JsonParser.parseString(new String(Base64.getDecoder().decode(encoded),
                        StandardCharsets.UTF_8)).getAsJsonObject().getAsJsonObject("textures").getAsJsonObject("SKIN");
                boolean slim = skin.has("metadata")
                        && "slim".equals(skin.getAsJsonObject("metadata").get("model").getAsString());
                HttpResponse<byte[]> image = http.send(request(skin.get("url").getAsString()
                        .replace("http://", "https://")), HttpResponse.BodyHandlers.ofByteArray());
                if (image.statusCode() != 200) return null;
                Files.write(dir.resolve(username + ".png"), image.body());
                return new Downloaded(username + ".png", slim);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        });
    }

    private static HttpRequest request(String url) {
        return HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15)).build();
    }

    private static JsonObject json(HttpClient http, String url) throws IOException, InterruptedException {
        return JsonParser.parseString(http.send(request(url), HttpResponse.BodyHandlers.ofString()).body())
                .getAsJsonObject();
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
