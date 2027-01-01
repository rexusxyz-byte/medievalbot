package dev.medievalbot.client;

import dev.medievalbot.Look;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;

import java.util.List;

/** Menu ganti nama dan skin. */
public class MeiScreen extends Screen {
    private EditBox nameBox;
    private List<String> skins;
    private String name = Look.get().name;
    private String skin = Look.get().skin;
    private boolean slim = Look.get().slim;

    public MeiScreen() {
        super(Component.literal("Pengaturan teman"));
    }

    @Override
    protected void init() {
        skins = Skins.list();
        if (!skins.contains(skin)) skin = "";
        int x = width / 2 - 100, y = height / 2 - 70;

        nameBox = new EditBox(font, x, y, 200, 20, Component.literal("Nama"));
        nameBox.setMaxLength(16);
        nameBox.setValue(name);
        nameBox.setResponder(value -> name = value);
        addRenderableWidget(nameBox);

        addRenderableWidget(Button.builder(skinLabel(), button -> {
            int next = skins.indexOf(skin) + 1; // -1 = bawaan, jadi urutannya: bawaan, file 1, file 2, ...
            skin = next < skins.size() ? skins.get(next) : "";
            button.setMessage(skinLabel());
        }).bounds(x, y + 28, 200, 20).build());

        addRenderableWidget(Button.builder(armLabel(), button -> {
            slim = !slim;
            button.setMessage(armLabel());
        }).bounds(x, y + 52, 200, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Buka folder skin"),
                button -> Util.getPlatform().openPath(Skins.folder())).bounds(x, y + 80, 98, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Muat ulang"), button -> {
            Skins.reload();
            rebuildWidgets();
        }).bounds(x + 102, y + 80, 98, 20).build());

        addRenderableWidget(Button.builder(Component.literal("Simpan"), button -> {
            Look.save(name, skin, slim);
            onClose();
        }).bounds(x, y + 108, 98, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Batal"), button -> onClose())
                .bounds(x + 102, y + 108, 98, 20).build());
    }

    private Component skinLabel() {
        if (skin.isEmpty()) return Component.literal("Skin: bawaan");
        return Component.literal("Skin: " + skin + (Skins.texture(skin) == null ? " (harus 64x64)" : ""));
    }

    private Component armLabel() {
        return Component.literal("Lengan: " + (slim ? "ramping (Alex)" : "lebar (Steve)"));
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, height / 2 - 92, 0xFFFFFFFF);
        graphics.drawCenteredString(font, "Taruh file .png di folder skin, lalu klik Muat ulang",
                width / 2, height / 2 + 66, 0xFFAAAAAA);
    }
}
