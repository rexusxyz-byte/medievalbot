package dev.medievalbot;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class MedievalBot implements ModInitializer {
    private final Map<UUID, Companion> companions = new HashMap<>();
    private Config config;

    @Override
    public void onInitialize() {
        config = Config.load();

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> dispatcher.register(
                Commands.literal("bot")
                        .then(Commands.literal("panggil").executes(ctx -> {
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            config = Config.load();
                            Companion old = companions.remove(player.getUUID());
                            if (old != null) old.remove();
                            Companion bot = new Companion(config, player.getUUID());
                            companions.put(player.getUUID(), bot);
                            bot.spawn(player);
                            bot.say(player, "Halo! Panggil namaku di chat kalau mau ngobrol.");
                            return 1;
                        }))
                        .then(Commands.literal("pergi").executes(ctx -> {
                            Companion bot = companions.remove(ctx.getSource().getPlayerOrException().getUUID());
                            if (bot != null) bot.remove();
                            return 1;
                        }))
                        .then(Commands.literal("bangun")
                                .then(Commands.argument("jenis", StringArgumentType.word()).executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    Companion bot = companions.get(player.getUUID());
                                    if (bot == null) player.sendSystemMessage(Component.literal("Ketik /bot panggil dulu."));
                                    else bot.build(player, StringArgumentType.getString(ctx, "jenis").toLowerCase());
                                    return 1;
                                })))));

        // bot menjawab kalau namanya disebut di chat
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            Companion bot = companions.get(sender.getUUID());
            String text = message.signedContent();
            if (bot == null || !text.toLowerCase().contains(config.name.toLowerCase())) return;
            MinecraftServer server = ((net.minecraft.server.level.ServerLevel) sender.level()).getServer();
            server.execute(() -> bot.hear(server, text));
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> companions.values().forEach(bot -> bot.tick(server)));

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            companions.values().forEach(Companion::remove);
            companions.clear();
        });
    }
}
