package dev.medievalbot;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.Items;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Armor dan tameng yang diberikan pemain, disimpan supaya tidak hilang. */
public final class Gear {
    private Gear() {}

    static final List<EquipmentSlot> SLOTS = List.of(EquipmentSlot.HEAD, EquipmentSlot.CHEST,
            EquipmentSlot.LEGS, EquipmentSlot.FEET, EquipmentSlot.OFFHAND);

    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("medievalbot-armor.json");

    private static final Identifier HAT = Identifier.fromNamespaceAndPath("medievalbot", "topi_jerami");

    /** Topi jerami bawaan: item biasa dengan model 3D sendiri, dipakai di slot kepala. */
    static ItemStack hat() {
        ItemStack stack = new ItemStack(Items.PAPER);
        stack.set(DataComponents.ITEM_MODEL, HAT);
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Topi Jerami"));
        return stack;
    }

    static boolean isHat(ItemStack stack) {
        return HAT.equals(stack.get(DataComponents.ITEM_MODEL));
    }

    private static JsonObject all() throws IOException {
        return Files.exists(FILE) ? JsonParser.parseString(Files.readString(FILE)).getAsJsonObject() : new JsonObject();
    }

    static void save(String key, ServerLevel level, LivingEntity body) {
        var ops = level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        JsonObject gear = new JsonObject();
        for (EquipmentSlot slot : SLOTS) {
            ItemStack stack = body.getItemBySlot(slot);
            if (!stack.isEmpty() && !isHat(stack))
                ItemStack.CODEC.encodeStart(ops, stack).result().ifPresent(json -> gear.add(slot.getName(), json));
        }
        try {
            JsonObject data = all();
            data.add(key, gear);
            Files.writeString(FILE, data.toString());
        } catch (IOException | RuntimeException e) {
            System.err.println("[medievalbot] armor tidak bisa disimpan: " + e.getMessage());
        }
    }

    static void load(String key, ServerLevel level, LivingEntity body) {
        var ops = level.registryAccess().createSerializationContext(JsonOps.INSTANCE);
        try {
            JsonElement gear = all().get(key);
            if (gear == null) return;
            for (EquipmentSlot slot : SLOTS) {
                JsonElement json = gear.getAsJsonObject().get(slot.getName());
                if (json != null)
                    ItemStack.CODEC.parse(ops, json).result().ifPresent(stack -> body.setItemSlot(slot, stack));
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[medievalbot] armor tidak bisa dibaca: " + e.getMessage());
        }
    }
}
