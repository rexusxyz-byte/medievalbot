package dev.medievalbot.client;

import dev.medievalbot.MeiEntity;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;

public class MedievalBotClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        EntityRendererRegistry.register(MeiEntity.TYPE, MeiRenderer::new);
    }
}
