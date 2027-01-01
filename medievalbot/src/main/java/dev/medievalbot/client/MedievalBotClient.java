package dev.medievalbot.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.medievalbot.MeiEntity;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.minecraft.client.KeyMapping;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

public class MedievalBotClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(MeiEntity.TYPE, MeiRenderer::new);
        KeyMapping menu = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.medievalbot.menu",
                InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_M,
                KeyMapping.Category.register(Identifier.fromNamespaceAndPath("medievalbot", "utama"))));
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (menu.consumeClick())
                if (client.screen == null) client.setScreen(new MeiScreen());
        });
    }
}
