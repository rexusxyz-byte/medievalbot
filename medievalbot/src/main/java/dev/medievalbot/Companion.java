package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/** Satu bot milik satu pemain. */
public class Companion {
    private enum Mode { FOLLOW, STAY }

    private final Config config;
    private final Brain brain;
    private final Builder builder = new Builder();
    private final Walker walker = new Walker();
    private final Random random = new Random();
    private final UUID owner;
    private final Map<Item, Integer> bag = new HashMap<>();
    private final Planner planner = new Planner(bag);
    private final Set<BlockPos> unreachable = new HashSet<>();

    private Mob body;
    private Mode mode = Mode.FOLLOW;
    private int idleTicks;
    private boolean thinking;
    private boolean guarding;
    private boolean paused;

    private Item wanted;          // barang yang disuruh cari/buat
    private int wantedCount;
    private boolean building;     // bangunan menunggu bahan
    private BlockPos buildSite;
    private String hunting;       // mob yang disuruh serang
    private Planner.Step step;
    private BlockPos ore;
    private LivingEntity prey;
    private int workTicks;

    public Companion(Config config, UUID owner) {
        this.config = config;
        this.owner = owner;
        this.brain = new Brain(config);
    }

    private ServerLevel level() { return (ServerLevel) body.level(); }

    public void spawn(ServerPlayer player) {
        remove();
        ServerLevel level = (ServerLevel) player.level();
        body = (Mob) EntityType.VILLAGER.create(level, EntitySpawnReason.COMMAND);
        if (body == null) return;
        body.snapTo(player.getX() + 1, player.getY(), player.getZ() + 1, 0, 0);
        body.setCustomName(Component.literal(config.name));
        body.setCustomNameVisible(true);
        body.setNoAi(true);
        body.setInvulnerable(true);
        body.setPersistenceRequired();
        level.addFreshEntity(body);
        mode = Mode.FOLLOW;
    }

    public void remove() {
        stopWork();
        if (body != null) body.discard();
        body = null;
    }

    public void say(ServerPlayer player, String text) {
        player.sendSystemMessage(Component.literal("<" + config.name + "> " + text));
    }

    private void stopWork() {
        builder.stop();
        walker.reset();
        unreachable.clear();
        wanted = null;
        building = false;
        hunting = null;
        step = null;
        ore = null;
        prey = null;
        paused = false;
        workTicks = 0;
    }

    public void hear(MinecraftServer server, String input) {
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player == null || body == null) return;
        if (body.isRemoved()) {
            say(player, "Aku ketinggalan jauh. Ketik /bot panggil.");
            return;
        }
        if (thinking) {
            say(player, "Sebentar, aku masih mikir.");
            return;
        }
        idleTicks = 0;
        thinking = true;
        String situation = "waktu " + (level().isBrightOutside() ? "siang" : "malam")
                + ", cuaca " + (level().isRaining() ? "hujan" : "cerah")
                + ", nyawa pemain " + (int) player.getHealth() + "/20, " + describeBag();
        brain.think(input.replaceAll("(?i)" + java.util.regex.Pattern.quote(config.name), "").trim(), situation)
                .whenComplete((reply, error) -> server.execute(() -> {
                    thinking = false;
                    ServerPlayer now = server.getPlayerList().getPlayer(owner);
                    if (now == null || body == null || reply == null) return;
                    say(now, reply.say());
                    act(now, reply);
                }));
    }

    private void act(ServerPlayer player, Brain.Reply reply) {
        String[] target = reply.structure().trim().toLowerCase().split("\\s+");
        switch (reply.action()) {
            case "follow" -> { stopWork(); mode = Mode.FOLLOW; }
            case "come" -> { stopWork(); mode = Mode.FOLLOW; }
            case "stay" -> { stopWork(); mode = Mode.STAY; }
            case "stop" -> { stopWork(); guarding = false; mode = Mode.STAY; }
            case "guard" -> guarding = true;
            case "resume" -> { paused = false; unreachable.clear(); }
            case "bag" -> say(player, describeBag());
            case "give" -> give(player);
            case "undo" -> { stopWork(); if (!builder.undo()) say(player, "Belum ada yang bisa dibongkar."); }
            case "build" -> build(player, target[0]);
            case "gather", "craft" -> {
                Item item = Planner.byName(target[0]);
                if (item == null || item == Items.AIR) {
                    say(player, "Aku nggak kenal '" + target[0] + "'. Pakai nama Inggrisnya, misal iron_pickaxe.");
                    return;
                }
                int count = 1;
                if (target.length > 1) try { count = Integer.parseInt(target[1]); } catch (NumberFormatException ignored) { }
                stopWork();
                wanted = item;
                wantedCount = bag.getOrDefault(item, 0) + Math.max(1, Math.min(count, 256));
            }
            case "attack" -> { stopWork(); hunting = target[0]; }
            default -> { }
        }
    }

    public void build(ServerPlayer player, String type) {
        if (!Builder.TYPES.contains(type)) {
            say(player, "Aku bisanya: " + String.join(", ", Builder.TYPES) + ".");
            return;
        }
        stopWork();
        BlockPos origin = player.blockPosition().relative(player.getDirection(), 6);
        builder.start(type, (ServerLevel) player.level(), origin, player.getDirection());
        buildSite = player.blockPosition();
        building = true;
        say(player, "Siap. Aku kumpulin bahan dulu.");
    }

    private String describeBag() {
        StringBuilder text = new StringBuilder("isi tas:");
        bag.forEach((item, n) -> { if (n > 0) text.append(' ').append(Planner.id(item)).append('=').append(n); });
        return text.toString();
    }

    private void give(ServerPlayer player) {
        if (body.distanceTo(player) > 6) {
            say(player, "Kejauhan bos, deketin aku dulu.");
            return;
        }
        bag.forEach((item, n) -> {
            int left = n;
            while (left > 0) {
                ItemStack stack = new ItemStack(item, Math.min(left, new ItemStack(item).getMaxStackSize()));
                left -= stack.getCount();
                if (!player.getInventory().add(stack)) player.drop(stack, false);
            }
        });
        bag.clear();
        say(player, "Nih bos.");
    }

    private void pause(ServerPlayer player, String why) {
        say(player, why + " Bilang 'lanjut' kalau sudah siap.");
        paused = true;
        step = null;
        ore = null;
    }

    private void finished(ServerPlayer player) {
        say(player, "Beres bos: " + Planner.id(wanted) + ".");
        wanted = null;
    }

    /** Tentukan barang apa yang harus didapat sekarang. */
    private void work(ServerPlayer player) {
        if (step == null) {
            Item item = wanted;
            int count = wantedCount;
            if (building) {
                item = null;
                Map<Resource, Integer> cost = builder.cost();
                int logs = (cost.getOrDefault(Resource.KAYU, 0) + 3) / 4;
                int stone = cost.getOrDefault(Resource.BATU, 0);
                int sand = cost.getOrDefault(Resource.PASIR, 0);
                if (planner.logs() < logs) {
                    BlockPos tree = Resources.nearest(level(), body.blockPosition(), s -> s.is(BlockTags.LOGS), unreachable);
                    if (tree == null) { pause(player, "Nggak ada pohon di sekitar."); return; }
                    item = level().getBlockState(tree).getBlock().asItem();
                    count = bag.getOrDefault(item, 0) + 1;
                } else if (bag.getOrDefault(Items.COBBLESTONE, 0) < stone) {
                    item = Items.COBBLESTONE;
                    count = stone;
                } else if (bag.getOrDefault(Items.SAND, 0) < sand) {
                    item = Items.SAND;
                    count = sand;
                }
                if (item == null) {
                    if (walker.go(body, buildSite, 3) == Walker.Result.MOVING) return;
                    pay(logs, stone, sand);
                    building = false;
                    say(player, "Bahan lengkap, mulai bangun!");
                    return;
                }
            }
            step = planner.next(level(), body.blockPosition(), item, count);
            workTicks = 0;
            if (step == null) {
                if (!building) finished(player);
                return;
            }
        }
        switch (step.kind()) {
            case FAIL -> pause(player, "Waduh, " + step.problem() + ".");
            case CRAFT, SMELT -> {
                int time = step.kind() == Planner.Kind.SMELT ? 200 : 30;
                if (++workTicks % 8 == 0) body.swing(InteractionHand.MAIN_HAND);
                if (workTicks >= time) {
                    step.take().forEach((item, n) -> bag.merge(item, -n, Integer::sum));
                    bag.merge(step.item(), step.count(), Integer::sum);
                    step = null;
                }
            }
            case MINE -> mine(player);
            case HUNT -> {
                if (fight(player, step.mob())) step = null;
            }
        }
    }

    private void pay(int logs, int stone, int sand) {
        for (Item item : new HashSet<>(bag.keySet())) {
            if (!Planner.isLog(item)) continue;
            int used = Math.min(logs, bag.get(item));
            bag.merge(item, -used, Integer::sum);
            logs -= used;
        }
        bag.merge(Items.COBBLESTONE, -stone, Integer::sum);
        bag.merge(Items.SAND, -sand, Integer::sum);
    }

    private void mine(ServerPlayer player) {
        ServerLevel level = level();
        if (ore == null) {
            ore = Resources.nearest(level, body.blockPosition(), step.blocks(), unreachable);
            workTicks = 0;
            if (ore == null) {
                pause(player, "Nggak nemu " + Planner.id(step.item()) + " di sekitar.");
                return;
            }
        }
        if (!step.blocks().test(level.getBlockState(ore))) {
            ore = null;
            step = null;
            return;
        }
        if (body.getEyePosition().distanceTo(Vec3.atCenterOf(ore)) > 5) {
            // jalan sampai terjangkau; kalau mentok, cari yang lain
            if (walker.go(body, ore, 3) == Walker.Result.STUCK || ++workTicks > 600) {
                unreachable.add(ore);
                ore = null;
            }
            return;
        }
        walker.reset();
        Walker.look(body, Vec3.atCenterOf(ore));
        if (++workTicks % 8 == 0) body.swing(InteractionHand.MAIN_HAND);
        if (workTicks % 40 != 0) return;
        BlockState state = level.getBlockState(ore);
        ItemStack tool = ItemStack.EMPTY;
        for (Item item : bag.keySet())
            if (bag.get(item) > 0 && new ItemStack(item).isCorrectToolForDrops(state)) tool = new ItemStack(item);
        for (ItemStack drop : Block.getDrops(state, level, ore, level.getBlockEntity(ore), body, tool))
            bag.merge(drop.getItem(), drop.getCount(), Integer::sum);
        level.destroyBlock(ore, false);
        ore = null;
        step = null;
    }

    private boolean matches(Mob mob, String name) {
        if (mob == body || !mob.isAlive() || mob.hasCustomName()) return false;
        if (name.equals("monster")) return mob instanceof Enemy;
        return EntityType.getKey(mob.getType()).getPath().equals(name);
    }

    /** Datangi dan pukul satu mob. true kalau satu sudah mati. */
    private boolean fight(ServerPlayer player, String name) {
        ServerLevel level = level();
        if (prey == null || prey.isRemoved()) {
            prey = null;
            for (Mob mob : level.getEntitiesOfClass(Mob.class, body.getBoundingBox().inflate(40), m -> matches(m, name)))
                if (prey == null || mob.distanceTo(body) < prey.distanceTo(body)) prey = mob;
            if (prey == null) {
                pause(player, "Nggak ada " + name + " di sekitar.");
                return false;
            }
        }
        if (body.distanceTo(prey) > 2.8) {
            if (walker.go(body, prey.blockPosition(), 2) == Walker.Result.STUCK) {
                pause(player, "Aku nggak bisa nyampe ke " + name + ".");
                prey = null;
            }
            return false;
        }
        walker.reset();
        hit(level, prey);
        if (prey.isAlive()) return false;
        collect(level, prey.position());
        prey = null;
        return true;
    }

    private void hit(ServerLevel level, LivingEntity enemy) {
        Walker.look(body, enemy.getEyePosition());
        if (level.getServer().getTickCount() % 12 != 0) return;
        float damage = 4;
        for (Item item : bag.keySet())
            if (bag.get(item) > 0 && Planner.id(item).endsWith("_sword")) damage = 8;
        body.swing(InteractionHand.MAIN_HAND);
        enemy.hurtServer(level, level.damageSources().mobAttack(body), damage);
    }

    private void collect(ServerLevel level, Vec3 where) {
        for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class, new AABB(where, where).inflate(2.5))) {
            bag.merge(drop.getItem().getItem(), drop.getItem().getCount(), Integer::sum);
            drop.discard();
        }
    }

    public void tick(MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player == null || body == null || body.isRemoved()) return;

        if (guarding) {
            for (Mob enemy : level().getEntitiesOfClass(Mob.class, body.getBoundingBox().inflate(6),
                    m -> m != body && m instanceof Enemy && m.isAlive())) {
                hit(level(), enemy);
                if (!enemy.isAlive()) collect(level(), enemy.position());
                if (body.distanceTo(enemy) <= 3) return;
                break;
            }
        }

        if (!paused && (wanted != null || building)) {
            work(player);
            return;
        }
        if (!paused && hunting != null) {
            if (fight(player, hunting)) {
                say(player, "Satu " + hunting + " tumbang.");
                hunting = null;
            }
            return;
        }
        if (builder.busy() && !building) {
            if (server.getTickCount() % 2 == 0) {
                BlockPos placed = builder.tick(2);
                if (placed != null) {
                    Walker.look(body, Vec3.atCenterOf(placed));
                    body.swing(InteractionHand.MAIN_HAND);
                }
                if (!builder.busy()) say(player, "Selesai! Gimana menurutmu?");
            }
            return;
        }

        if (mode == Mode.FOLLOW && body.level() == player.level() && body.distanceTo(player) > 4) {
            walker.go(body, player.blockPosition(), 3);
            return;
        }
        Walker.look(body, player.getEyePosition());

        // pikiran sendiri: mulai ngobrol kalau lama sepi
        if (!paused && config.initiativeMinutes > 0 && ++idleTicks >= config.initiativeMinutes * 1200) {
            idleTicks = 0;
            if (config.hasAi()) {
                hear(server, "(Pemain diam saja. Mulai obrolan atau usulkan sesuatu atas kemauanmu sendiri. action harus none.)");
            } else {
                say(player, "Sepi juga ya. Mau aku bangunkan menara?");
            }
        }
    }
}
