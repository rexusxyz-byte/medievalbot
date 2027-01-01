package dev.medievalbot.client;

import dev.medievalbot.Look;
import dev.medievalbot.MeiEntity;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.Util;
import net.minecraft.world.entity.EntitySpawnReason;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Menu ala Skin Overrides: pratinjau, daftar skin, seret file, ambil dari username. */
public class MeiScreen extends Screen {
    private static final int ROWS = 5;

    /** Pilihan yang belum disimpan, supaya pratinjau langsung berubah. */
    static Look preview;

    private final Look draft = new Look();
    private final List<String> skins = new ArrayList<>();
    private MeiEntity model;
    private String username = "";
    private String status = "Seret file skin .png ke jendela game";
    private int page;

    public MeiScreen() {
        super(Component.literal("Nama & Skin"));
        draft.name = Look.get().name;
        draft.skin = Look.get().skin;
        draft.slim = Look.get().slim;
        preview = draft;
    }

    private int left() { return width / 2 - 160; }

    private int list() { return width / 2 - 50; }

    private int top() { return Math.max(4, height / 2 - 116); }

    @Override
    protected void init() {
        skins.clear();
        skins.add(""); // bawaan
        skins.addAll(Skins.list());
        if (!skins.contains(draft.skin)) draft.skin = "";
        int pages = (skins.size() + ROWS - 1) / ROWS;
        page = Math.max(0, Math.min(page, pages - 1));
        if (model == null && minecraft.level != null)
            model = MeiEntity.TYPE.create(minecraft.level, EntitySpawnReason.LOAD);

        int x = list(), y = top();

        EditBox nameBox = new EditBox(font, x, y + 20, 210, 20, Component.literal("Nama"));
        nameBox.setMaxLength(16);
        nameBox.setValue(draft.name);
        nameBox.setResponder(value -> draft.name = value);
        addRenderableWidget(nameBox);

        for (int i = 0; i < ROWS && page * ROWS + i < skins.size(); i++) {
            String file = skins.get(page * ROWS + i);
            String label = file.isEmpty() ? "Bawaan" : file.substring(0, file.length() - 4);
            if (label.length() > 24) label = label.substring(0, 24);
            if (file.equals(draft.skin)) label = "> " + label + " <";
            addRenderableWidget(Button.builder(Component.literal(label), button -> {
                draft.skin = file;
                if (!file.isEmpty() && Skins.texture(file) == null) status = "Skin harus PNG ukuran 64x64";
                rebuildWidgets();
            }).bounds(x, y + 44 + i * 22, 210, 20).build());
        }

        addRenderableWidget(Button.builder(Component.literal("<"), b -> { page--; rebuildWidgets(); })
                .bounds(x, y + 156, 24, 20).build()).active = page > 0;
        addRenderableWidget(Button.builder(Component.literal(">"), b -> { page++; rebuildWidgets(); })
                .bounds(x + 26, y + 156, 24, 20).build()).active = page < pages - 1;
        addRenderableWidget(Button.builder(Component.literal("Buka folder"),
                b -> Util.getPlatform().openPath(Skins.folder())).bounds(x + 54, y + 156, 76, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Muat ulang"), b -> {
            Skins.reload();
            rebuildWidgets();
        }).bounds(x + 134, y + 156, 76, 20).build());

        EditBox userBox = new EditBox(font, x, y + 180, 130, 20, Component.literal("Username"));
        userBox.setMaxLength(16);
        userBox.setHint(Component.literal("username Minecraft"));
        userBox.setValue(username);
        userBox.setResponder(value -> username = value);
        addRenderableWidget(userBox);
        addRenderableWidget(Button.builder(Component.literal("Ambil skin"), b -> download())
                .bounds(x + 134, y + 180, 76, 20).build());

        addRenderableWidget(Button.builder(armLabel(), b -> {
            draft.slim = !draft.slim;
            b.setMessage(armLabel());
        }).bounds(left(), y + 180, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Simpan"), b -> {
            Look.save(draft.name, draft.skin, draft.slim);
            onClose();
        }).bounds(x, y + 206, 103, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Batal"), b -> onClose())
                .bounds(x + 107, y + 206, 103, 20).build());
    }

    private Component armLabel() {
        return Component.literal("Lengan: " + (draft.slim ? "ramping" : "lebar"));
    }

    private void download() {
        String wanted = username.trim();
        status = "Mengambil skin " + wanted + "...";
        Skins.download(wanted).whenComplete((result, error) -> minecraft.execute(() -> {
            if (error != null || result == null) {
                status = "Skin tidak ketemu, cek username dan internet";
                return;
            }
            Skins.reload();
            draft.skin = result.file();
            draft.slim = result.slim();
            status = "Skin " + wanted + " ditambahkan";
            if (minecraft.screen == this) rebuildWidgets();
        }));
    }

    @Override
    public void onFilesDrop(List<Path> files) {
        for (Path file : files) {
            String name = file.getFileName().toString();
            if (!name.toLowerCase().endsWith(".png")) {
                status = "Cuma bisa file .png";
                continue;
            }
            name = name.substring(0, name.length() - 4) + ".png";
            try {
                Path target = Skins.folder().resolve(name);
                if (!file.toAbsolutePath().equals(target.toAbsolutePath()))
                    Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING);
                Skins.reload();
                draft.skin = name;
                status = Skins.texture(name) == null ? "Skin harus PNG ukuran 64x64" : "Ditambahkan: " + name;
            } catch (IOException e) {
                status = "Gagal menyalin file";
            }
        }
        rebuildWidgets();
    }

    @Override
    public void removed() {
        preview = null;
        super.removed();
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        int y = top();
        graphics.drawCenteredString(font, title, width / 2, y + 6, 0xFFFFFFFF);

        graphics.fill(left(), y + 20, left() + 100, y + 176, 0x80000000);
        if (model != null)
            InventoryScreen.renderEntityInInventoryFollowsMouse(graphics, left(), y + 20, left() + 100, y + 176,
                    64, 0.0625f, mouseX, mouseY, model);
        graphics.drawString(font, status, left(), y + 230, 0xFFAAAAAA);

        // ikon wajah di tiap baris
        for (int i = 0; i < ROWS && page * ROWS + i < skins.size(); i++) {
            String file = skins.get(page * ROWS + i);
            Identifier texture = file.isEmpty() ? MeiRenderer.DEFAULT : Skins.texture(file);
            if (texture == null) continue;
            int x = list() + 3, row = y + 46 + i * 22;
            graphics.blit(RenderPipelines.GUI_TEXTURED, texture, x, row, 8, 8, 16, 16, 8, 8, 64, 64);
            graphics.blit(RenderPipelines.GUI_TEXTURED, texture, x, row, 40, 8, 16, 16, 8, 8, 64, 64);
        }
    }
}
