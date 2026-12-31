package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

import java.util.EnumMap;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

/** Satu bot milik satu pemain. Gerakannya diatur sendiri oleh mod. */
public class Companion {
    private enum Mode { FOLLOW, STAY }

    private final Config config;
    private final Brain brain;
    private final Builder builder = new Builder();
    private final Random random = new Random();
    private final UUID owner;
    private Mob body;
    private Mode mode = Mode.FOLLOW;
    private Vec3 wander;
    private int idleTicks;
    private boolean thinking;
    private final Map<Resource, Integer> bag = new EnumMap<>(Resource.class); // dalam unit
    private Map<Resource, Integer> paid = new EnumMap<>(Resource.class);
    private boolean waitingBuild;   // bangunan menunggu bahan
    private boolean paused;
    private Resource gathering;
    private int gatherGoal;         // jumlah unit yang harus ada di tas
    private BlockPos ore;
    private int workTicks;
    private boolean guarding;

    public Companion(Config config, UUID owner) {
        this.config = config;
        this.owner = owner;
        this.brain = new Brain(config);
    }

    private static ServerLevel levelOf(ServerPlayer player) { return (ServerLevel) player.level(); }

    public void spawn(ServerPlayer player) {
        remove();
        ServerLevel level = levelOf(player);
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
        builder.stop();
        if (body != null) body.discard();
        body = null;
    }

    public void say(ServerPlayer player, String text) {
        player.sendSystemMessage(Component.literal("<" + config.name + "> " + text));
    }

    public void hear(MinecraftServer server, String input) {
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player == null || body == null) return;
        if (thinking) {
            say(player, "Sebentar, aku masih mikir.");
            return;
        }
        idleTicks = 0;
        thinking = true;
        String situation = "waktu " + (levelOf(player).isBrightOutside() ? "siang" : "malam")
                + ", cuaca " + (levelOf(player).isRaining() ? "hujan" : "cerah")
                + ", nyawa pemain " + (int) player.getHealth() + "/20"
                + ", kamu sedang " + (gathering != null ? "mencari bahan" : builder.busy() ? "membangun" : mode == Mode.FOLLOW ? "mengikuti" : "menunggu") + ".";
        brain.think(input, situation).whenComplete((reply, error) -> server.execute(() -> {
            thinking = false;
            ServerPlayer now = server.getPlayerList().getPlayer(owner);
            if (now == null || body == null || reply == null) return;
            say(now, reply.say());
            act(now, reply);
        }));
    }

    private void act(ServerPlayer player, Brain.Reply reply) {
        switch (reply.action()) {
            case "gather" -> {
                Resource r = Resource.byName(reply.structure());
                if (r == null) say(player, "Aku bisa cari kayu, batu, atau pasir.");
                else {
                    builder.stop();
                    stopWork();
                    gathering = r;
                    gatherGoal = bag.getOrDefault(r, 0) + 16 * r.unitsPerBlock;
                }
            }
            case "give" -> give(player);
            case "bag" -> say(player, describeBag());
            case "guard" -> guarding = true;
            case "resume" -> paused = false;
            case "follow" -> mode = Mode.FOLLOW;
            case "stay" -> mode = Mode.STAY;
            case "come" -> { teleport(player); mode = Mode.FOLLOW; }
            case "build" -> build(player, reply.structure());
            case "stop" -> { builder.stop(); stopWork(); guarding = false; mode = Mode.STAY; }
            case "undo" -> {
                stopWork();
                if (builder.undo()) {
                    paid.forEach((r, n) -> bag.merge(r, n, Integer::sum));
                    paid.clear();
                } else say(player, "Belum ada yang bisa dibongkar.");
            }
            default -> { }
        }
    }

    public void build(ServerPlayer player, String type) {
        BlockPos origin = player.blockPosition().relative(player.getDirection(), 5);
        if (!Builder.TYPES.contains(type)) {
            say(player, "Aku bisanya: " + String.join(", ", Builder.TYPES) + ".");
            return;
        }
        stopWork();
        builder.start(type, levelOf(player), origin, player.getDirection());
        waitingBuild = true;
        StringBuilder need = new StringBuilder("Bahan untuk " + type + ":");
        builder.cost().forEach((r, n) -> need.append(' ').append(r.name().toLowerCase())
                .append(' ').append((n + r.unitsPerBlock - 1) / r.unitsPerBlock));
        say(player, need + " blok. Aku cari dulu yang kurang.");
    }

    private void stopWork() {
        gathering = null;
        ore = null;
        waitingBuild = false;
        paused = false;
    }

    private String describeBag() {
        StringBuilder text = new StringBuilder("Isi tasku:");
        for (Resource r : Resource.values())
            text.append(' ').append(r.name().toLowerCase()).append('=')
                    .append(bag.getOrDefault(r, 0) / r.unitsPerBlock);
        return text.toString();
    }

    private void give(ServerPlayer player) {
        for (Resource r : Resource.values()) {
            int blocks = bag.getOrDefault(r, 0) / r.unitsPerBlock;
            bag.merge(r, -blocks * r.unitsPerBlock, Integer::sum);
            while (blocks > 0) {
                int count = Math.min(blocks, 64);
                ItemStack stack = new ItemStack(r.item, count);
                if (!player.getInventory().add(stack)) player.drop(stack, false);
                blocks -= count;
            }
        }
        say(player, "Nih, semua bahannya buat bos.");
    }

    /** Cari, datangi, lalu ambil satu per satu. */
    private void gather(ServerPlayer player) {
        ServerLevel level = (ServerLevel) body.level();
        if (bag.getOrDefault(gathering, 0) >= gatherGoal) {
            say(player, "Bahan " + gathering.name().toLowerCase() + " sudah cukup.");
            gathering = null;
            ore = null;
            return;
        }
        if (ore == null) {
            ore = gathering.findNear(level, body.blockPosition());
            workTicks = 0;
            if (ore == null) {
                say(player, "Nggak ada " + gathering.name().toLowerCase()
                        + " di sekitar sini. Bawa aku ke tempat lain, lalu bilang 'lanjut'.");
                paused = true;
            }
            return;
        }
        Vec3 target = Vec3.atCenterOf(ore);
        workTicks++;
        if (body.position().distanceTo(target) > 3.5) {
            walk(target);
            // kalau nyangkut, loncat langsung ke sana
            if (workTicks > 100) body.snapTo(ore.getX() + 0.5, ore.getY() + 1, ore.getZ() + 0.5, body.getYRot(), 0);
            return;
        }
        lookAt(target);
        if (workTicks % 8 == 0) body.swing(InteractionHand.MAIN_HAND);
        if (workTicks >= 30) {
            if (!level.getBlockState(ore).isAir() && level.destroyBlock(ore, false))
                bag.merge(gathering, gathering.unitsPerBlock, Integer::sum);
            ore = null;
        }
    }

    /** Pilih bahan yang masih kurang, atau mulai bangun kalau sudah lengkap. */
    private void prepare(ServerPlayer player) {
        Map<Resource, Integer> cost = builder.cost();
        for (Map.Entry<Resource, Integer> e : cost.entrySet()) {
            if (bag.getOrDefault(e.getKey(), 0) < e.getValue()) {
                gathering = e.getKey();
                gatherGoal = e.getValue();
                return;
            }
        }
        cost.forEach((r, n) -> bag.merge(r, -n, Integer::sum));
        paid = cost;
        waitingBuild = false;
        teleport(player);
        say(player, "Bahan lengkap, mulai bangun!");
    }

    private void guard() {
        if (level().getServer().getTickCount() % 20 != 0) return;
        ServerLevel level = level();
        for (Mob enemy : level.getEntitiesOfClass(Mob.class, body.getBoundingBox().inflate(8),
                e -> e instanceof Enemy && e.isAlive())) {
            lookAt(enemy.getEyePosition());
            body.swing(InteractionHand.MAIN_HAND);
            enemy.hurtServer(level, level.damageSources().mobAttack(body), 5.0f);
            break;
        }
    }

    private ServerLevel level() { return (ServerLevel) body.level(); }

    private void teleport(ServerPlayer player) {
        if (body.level() != player.level()) {
            Mode old = mode;
            spawn(player);
            mode = old;
        } else {
            body.snapTo(player.getX() + 1, player.getY(), player.getZ(), body.getYRot(), 0);
        }
    }

    public void tick(MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player == null || body == null || body.isRemoved()) return;

        if (guarding) guard();

        if (gathering != null || waitingBuild) {
            if (body.level() != player.level()) {
                stopWork();
                builder.stop();
            } else if (!paused) {
                if (gathering != null) gather(player);
                else prepare(player);
                return;
            }
        }

        if (builder.busy() && !waitingBuild) {
            if (server.getTickCount() % 2 == 0) {
                BlockPos placed = builder.tick(2);
                if (placed != null) {
                    lookAt(Vec3.atCenterOf(placed));
                    body.swing(InteractionHand.MAIN_HAND);
                }
                if (!builder.busy()) say(player, "Selesai! Gimana menurutmu?");
            }
            return;
        }

        if (mode == Mode.FOLLOW) {
            if (body.level() != player.level() || body.distanceTo(player) > 20) {
                teleport(player);
                return;
            }
            if (body.distanceTo(player) > 4) {
                wander = null;
                walk(player.position());
            } else {
                // sesekali jalan-jalan kecil biar tidak kaku
                if (wander == null && random.nextInt(160) == 0)
                    wander = player.position().add(random.nextInt(7) - 3, 0, random.nextInt(7) - 3);
                if (wander != null) {
                    walk(wander);
                    if (random.nextInt(40) == 0 || body.position().distanceTo(wander) < 0.5) wander = null;
                } else {
                    lookAt(player.getEyePosition());
                }
            }
        } else {
            lookAt(player.getEyePosition());
        }

        // pikiran sendiri: mulai ngobrol kalau lama sepi
        if (config.initiativeMinutes > 0 && ++idleTicks >= config.initiativeMinutes * 1200) {
            idleTicks = 0;
            if (config.hasAi()) {
                hear(server, "(Pemain diam saja. Mulai obrolan atau usulkan sesuatu atas kemauanmu sendiri. action harus none.)");
            } else {
                say(player, "Sepi juga ya. Mau aku bangunkan menara?");
            }
        }
    }

    private void lookAt(Vec3 target) {
        double dx = target.x - body.getX(), dz = target.z - body.getZ();
        double dy = target.y - body.getEyeY();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        body.setYRot(yaw);
        body.setYHeadRot(yaw);
        body.setYBodyRot(yaw);
        body.setXRot(pitch);
    }

    private void walk(Vec3 target) {
        double dx = target.x - body.getX(), dz = target.z - body.getZ();
        double distance = Math.sqrt(dx * dx + dz * dz);
        if (distance < 0.3) return;
        double x = body.getX() + dx / distance * 0.22;
        double z = body.getZ() + dz / distance * 0.22;
        ServerLevel level = (ServerLevel) body.level();
        BlockPos base = BlockPos.containing(x, body.getY(), z);
        for (int dy = 1; dy >= -3; dy--) {
            BlockPos feet = base.above(dy);
            if (solid(level, feet.below()) && !solid(level, feet) && !solid(level, feet.above())) {
                lookAt(new Vec3(x + dx, body.getEyeY(), z + dz));
                body.snapTo(x, feet.getY(), z, body.getYRot(), 0);
                return;
            }
        }
    }

    private static boolean solid(ServerLevel level, BlockPos pos) {
        return !level.getBlockState(pos).getCollisionShape(level, pos).isEmpty();
    }
}
