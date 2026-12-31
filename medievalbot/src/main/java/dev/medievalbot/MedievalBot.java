package dev.medievalbot;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.commands.Commands;
import net.minecraft.world.item.ItemStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class MedievalBot implements ModInitializer {
    private final Map<UUID, List<Companion>> teams = new HashMap<>(); // urutan sama dengan Role
    private Config config;
    private final Set<UUID> toSummon = new HashSet<>();

    private void summon(ServerPlayer player) {
        config = Config.load();
        dismiss(player.getUUID());
        MinecraftServer server = ((net.minecraft.server.level.ServerLevel) player.level()).getServer();
        // bersihkan bot tertinggal dari sebelumnya
        var source = server.createCommandSourceStack()
                .withLevel((net.minecraft.server.level.ServerLevel) player.level()).withSuppressedOutput();
        server.getCommands().performPrefixedCommand(source, "kill @e[tag=" + Companion.tag(player.getUUID()) + "]");
        for (Role role : Role.values())
            server.getCommands().performPrefixedCommand(source,
                    "kill @e[type=minecraft:mannequin,name=" + role.displayName + "]");
        List<Companion> team = new ArrayList<>();
        Map<net.minecraft.world.item.Item, Integer> bag = new HashMap<>();
        for (Role role : Role.values()) {
            Companion bot = new Companion(config, player.getUUID(), role, bag);
            team.add(bot);
            bot.spawn(player);
            if (role == Role.MINING) bot.voice("halo");
            bot.say(player, "Halo, aku " + role.displayName + ", " + role.job + " kamu.");
        }
        teams.put(player.getUUID(), team);
    }

    private void dismiss(UUID owner) {
        List<Companion> team = teams.remove(owner);
        if (team != null) team.forEach(Companion::remove);
    }

    @Override
    public void onInitialize() {
        config = Config.load();

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> dispatcher.register(
                Commands.literal("bot")
                        .then(Commands.literal("panggil").executes(ctx -> {
                            // dipanggil di tick berikutnya: di dalam perintah, summon tertunda
                            toSummon.add(ctx.getSource().getPlayerOrException().getUUID());
                            return 1;
                        }))
                        .then(Commands.literal("pergi").executes(ctx -> {
                            dismiss(ctx.getSource().getPlayerOrException().getUUID());
                            return 1;
                        }))
                        .then(Commands.literal("bangun")
                                .then(Commands.argument("jenis", StringArgumentType.word()).executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    List<Companion> team = teams.get(player.getUUID());
                                    if (team == null) player.sendSystemMessage(Component.literal("Ketik /bot panggil dulu."));
                                    else team.get(Role.BAHAN.ordinal())
                                            .build(player, StringArgumentType.getString(ctx, "jenis").toLowerCase());
                                    return 1;
                                })))));

        // sebut nama bot, atau "kalian" untuk ketiganya
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            List<Companion> team = teams.get(sender.getUUID());
            if (team == null) return;
            String text = message.signedContent();
            String lower = text.toLowerCase();
            MinecraftServer server = ((net.minecraft.server.level.ServerLevel) sender.level()).getServer();
            for (Role role : Role.values()) {
                if (!lower.contains("kalian") && !lower.matches("(?s).*\\b" + role.skin + "\\b.*")) continue;
                Companion bot = team.get(role.ordinal());
                String order = text.replaceAll("(?i)\\bkalian\\b", "").trim();
                server.execute(() -> bot.hear(server, order));
            }
        });

        // memasang "Kasur <nama>" hasil craft = bot itu otomatis memakainya
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            List<Companion> team = teams.get(player.getUUID());
            if (world.isClientSide() || team == null) return InteractionResult.PASS;
            String held = player.getItemInHand(hand).getHoverName().getString();
            for (Role role : Role.values())
                if (held.equals("Kasur " + role.displayName))
                    team.get(role.ordinal()).expectBed(hit.getBlockPos());
            return InteractionResult.PASS;
        });

        // klik kanan dengan tangan kosong = elus
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (world.isClientSide() || hand != InteractionHand.MAIN_HAND || !(player instanceof ServerPlayer serverPlayer)
                    || !player.getMainHandItem().isEmpty()) return InteractionResult.PASS;
            List<Companion> team = teams.get(player.getUUID());
            if (team != null)
                for (Companion bot : team)
                    if (bot.is(entity)) {
                        bot.pet(serverPlayer);
                        return InteractionResult.SUCCESS;
                    }
            return InteractionResult.PASS;
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            for (UUID id : toSummon) {
                ServerPlayer player = server.getPlayerList().getPlayer(id);
                if (player != null) summon(player);
            }
            toSummon.clear();
        });

        ServerTickEvents.END_SERVER_TICK.register(server ->
                teams.values().forEach(team -> team.forEach(bot -> bot.tick(server))));

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            teams.values().forEach(team -> team.forEach(Companion::remove));
            teams.clear();
        });
    }
}
