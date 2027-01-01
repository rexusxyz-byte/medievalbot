package dev.medievalbot;

import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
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

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.Map;
import java.util.UUID;

public class MedievalBot implements ModInitializer {
    private final Map<UUID, Map<Role, Companion>> teams = new HashMap<>();
    private final Map<UUID, Map<net.minecraft.world.item.Item, Integer>> bags = new HashMap<>(); // tas bersama
    private final Set<UUID> away = new HashSet<>(); // pemain yang menyuruh bot pergi
    private Config config;

    private void dismiss(UUID owner) {
        Map<Role, Companion> team = teams.remove(owner);
        if (team != null) team.values().forEach(Companion::remove);
    }

    private static String key(MinecraftServer server, UUID owner, Role role) {
        return "unlock/" + server.getWorldData().getLevelName() + "/" + owner + "/" + role;
    }

    /** Bot muncul begitu pemain punya "Kasur <nama>" di inventory, lalu tetap ada seterusnya. */
    private void arrive(MinecraftServer server, ServerPlayer player) {
        UUID owner = player.getUUID();
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            String name = player.getInventory().getItem(i).getHoverName().getString();
            for (Role role : Role.values())
                if (name.equals("Kasur " + role.displayName) && Homes.get(key(server, owner, role)) == null) {
                    Homes.set(key(server, owner, role), player.blockPosition());
                    away.remove(owner);
                }
        }
        if (away.contains(owner) || !player.isAlive()) return;
        for (Role role : Role.values()) {
            Map<Role, Companion> team = teams.computeIfAbsent(owner, k -> new EnumMap<>(Role.class));
            if (team.containsKey(role) || Homes.get(key(server, owner, role)) == null) continue;
            var source = server.createCommandSourceStack()
                    .withLevel((net.minecraft.server.level.ServerLevel) player.level()).withSuppressedOutput();
            // bersihkan sisa dari sesi sebelumnya, termasuk tiga bot versi lama
            for (String old : new String[]{"yuki", "hana", "sora"})
                server.getCommands().performPrefixedCommand(source,
                        "kill @e[tag=mb_" + owner.toString().replace("-", "") + "_" + old + "]");
            for (String old : new String[]{"Yuki", "Hana", "Sora"})
                server.getCommands().performPrefixedCommand(source, "kill @e[type=minecraft:mannequin,name=" + old + "]");
            server.getCommands().performPrefixedCommand(source, "kill @e[tag=" + Companion.tag(owner, role) + "]");
            server.getCommands().performPrefixedCommand(source,
                    "kill @e[type=minecraft:mannequin,name=" + role.displayName + "]");
            Companion bot = new Companion(config, owner, role, bags.computeIfAbsent(owner, k -> new HashMap<>()));
            team.put(role, bot);
            bot.spawn(player);
            bot.say(player, "Halo sayang, aku " + Look.get().name + ".");
        }
    }

    @Override
    public void onInitialize() {
        MeiEntity.register();
        config = Config.load();

        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> dispatcher.register(
                Commands.literal("bot")
                        .then(Commands.literal("panggil").executes(ctx -> {
                            // bot yang kasurnya sudah dibuat muncul di tick berikutnya
                            ServerPlayer player = ctx.getSource().getPlayerOrException();
                            config = Config.load();
                            dismiss(player.getUUID());
                            away.remove(player.getUUID());
                            player.sendSystemMessage(Component.literal(
                                    "Mei muncul kalau kasurnya sudah kamu craft (Kasur Mei)."));
                            return 1;
                        }))
                        .then(Commands.literal("pergi").executes(ctx -> {
                            UUID owner = ctx.getSource().getPlayerOrException().getUUID();
                            dismiss(owner);
                            away.add(owner);
                            return 1;
                        }))
                        .then(Commands.literal("bangun")
                                .then(Commands.argument("jenis", StringArgumentType.word()).executes(ctx -> {
                                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                                    Map<Role, Companion> team = teams.get(player.getUUID());
                                    if (team == null || !team.containsKey(Role.MEI))
                                        player.sendSystemMessage(Component.literal("Craft Kasur Mei dulu."));
                                    else team.get(Role.MEI)
                                            .build(player, StringArgumentType.getString(ctx, "jenis").toLowerCase());
                                    return 1;
                                })))));

        // sebut "Mei" di chat; kata "setoran" tetap jalan walau tanpa nama
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> {
            Map<Role, Companion> team = teams.get(sender.getUUID());
            Companion bot = team == null ? null : team.get(Role.MEI);
            if (bot == null) return;
            String text = message.signedContent();
            if (!text.toLowerCase().matches("(?s).*\\b(mei+|" + java.util.regex.Pattern.quote(Look.get().name.toLowerCase())
                    + "|setor|setoran|setorin|setorkan|setroran|storan|setran)\\b.*")) return;
            MinecraftServer server = ((net.minecraft.server.level.ServerLevel) sender.level()).getServer();
            server.execute(() -> bot.hear(server, text, false));
        });

        // memasang "Kasur <nama>" hasil craft = bot itu otomatis memakainya
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            Map<Role, Companion> team = teams.get(player.getUUID());
            if (world.isClientSide() || team == null) return InteractionResult.PASS;
            String held = player.getItemInHand(hand).getHoverName().getString();
            for (Role role : Role.values())
                if (held.equals("Kasur " + role.displayName) && team.containsKey(role))
                    team.get(role).expectBed(hit.getBlockPos());
            return InteractionResult.PASS;
        });

        // dipukul pemain = dia kesel
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            Map<Role, Companion> team = teams.get(player.getUUID());
            if (!world.isClientSide() && team != null && player instanceof ServerPlayer serverPlayer)
                for (Companion bot : team.values())
                    if (bot.is(entity)) bot.annoy(serverPlayer);
            return InteractionResult.PASS;
        });

        // klik kanan: tangan kosong = elus, armor/tameng = dipakaikan
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            Map<Role, Companion> team = teams.get(player.getUUID());
            if (world.isClientSide() || hand != InteractionHand.MAIN_HAND || team == null
                    || !(player instanceof ServerPlayer serverPlayer)) return InteractionResult.PASS;
            for (Companion bot : team.values()) {
                if (!bot.is(entity)) continue;
                ItemStack held = player.getMainHandItem();
                if (held.isEmpty()) bot.pet(serverPlayer);
                else if (!bot.equipGear(serverPlayer, held)) return InteractionResult.PASS;
                return InteractionResult.SUCCESS;
            }
            return InteractionResult.PASS;
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 20 == 0)
                server.getPlayerList().getPlayers().forEach(player -> arrive(server, player));
            teams.values().forEach(team -> team.values().forEach(bot -> bot.tick(server)));
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            teams.values().forEach(team -> team.values().forEach(Companion::remove));
            teams.clear();
            bags.clear();
            away.clear();
        });
    }
}
