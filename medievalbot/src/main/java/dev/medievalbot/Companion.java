package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.animal.Animal;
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

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.function.Predicate;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/** Satu bot milik satu pemain. */
public class Companion {
    private enum Mode { FOLLOW, STAY }

    private final Config config;
    private final Role role;
    private int fedTick = -6000;
    private final Brain brain;
    private final Builder builder = new Builder();
    private final Walker walker = new Walker();
    private final Random random = new Random();
    private final UUID owner;
    private final Map<Item, Integer> bag; // satu tas untuk bertiga
    private final Planner planner;
    private final List<Entity> hat = new ArrayList<>();
    private BlockPos ranch;
    private final Set<BlockPos> unreachable = new HashSet<>();

    private LivingEntity body;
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
    private BlockPos base;        // base yang dijaga
    private ServerLevel baseLevel;
    private BlockPos patrol;
    private BlockPos farm;        // pusat kebun
    private BlockPos plot;

    public Companion(Config config, UUID owner, Role role, Map<Item, Integer> bag) {
        this.bag = bag;
        this.planner = new Planner(bag);
        this.config = config;
        this.owner = owner;
        this.role = role;
        this.brain = new Brain(config, role);
    }

    private ServerLevel level() { return (ServerLevel) body.level(); }

    public void spawn(ServerPlayer player) {
        remove();
        ServerLevel level = (ServerLevel) player.level();
        // mannequin = entity berbentuk player, skinnya dari file di dalam mod
        UUID id = UUID.randomUUID();
        long hi = id.getMostSignificantBits(), lo = id.getLeastSignificantBits();
        String command = String.format(java.util.Locale.ROOT,
                "summon minecraft:mannequin %.2f %.2f %.2f {UUID:[I;%d,%d,%d,%d],CustomName:\"%s\",CustomNameVisible:1b,"
                        + "profile:{texture:\"medievalbot:entity/%s\",model:\"wide\"},immovable:1b,hide_description:1b,"
                        + "Invulnerable:1b,NoGravity:1b}",
                player.getX() + role.ordinal() - 1, player.getY(), player.getZ() + 1.5,
                (int) (hi >> 32), (int) hi, (int) (lo >> 32), (int) lo, role.displayName, role.skin);
        MinecraftServer server = level.getServer();
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
        body = (LivingEntity) level.getEntity(id);
        if (body != null) wearHat(level);
        mode = Mode.FOLLOW;
    }

    public void remove() {
        stopWork();
        hat.forEach(Entity::discard);
        hat.clear();
        if (body != null) body.discard();
        body = null;
    }

    /** Putar suara dari posisi bot: halo, ok, done, no, fight. */
    public void voice(String key) {
        if (body == null || body.isRemoved()) return;
        ServerLevel level = level();
        MinecraftServer server = level.getServer();
        String command = String.format(java.util.Locale.ROOT,
                "playsound medievalbot:%s.%s neutral @a %.2f %.2f %.2f 1 1",
                role.skin, key, body.getX(), body.getY(), body.getZ());
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
    }

    public void say(ServerPlayer player, String text) {
        player.sendSystemMessage(Component.literal("<" + role.displayName + "> "
                + (config.hasAi() ? "" : role.opener) + text));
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
        farm = null;
        plot = null;
        ranch = null;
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
        brain.think(input.replaceAll("(?i)" + java.util.regex.Pattern.quote(role.displayName), "").trim(), situation)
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
        if (!reply.action().equals("none")) voice("ok");
        switch (reply.action()) {
            case "follow" -> { stopWork(); base = null; mode = Mode.FOLLOW; }
            case "come" -> { stopWork(); base = null; mode = Mode.FOLLOW; }
            case "stay" -> { stopWork(); base = null; mode = Mode.STAY; }
            case "stop" -> { stopWork(); base = null; guarding = false; mode = Mode.STAY; }
            case "guard" -> {
                guarding = true;
                if (target[0].equals("base")) {
                    stopWork();
                    base = player.blockPosition();
                    baseLevel = (ServerLevel) player.level();
                    say(player, "Base ini aku jaga, radius 24 blok.");
                }
            }
            case "ranch" -> {
                if (role != Role.BAHAN) { say(player, "Ternak itu urusannya Hana."); return; }
                stopWork();
                base = null;
                ranch = player.blockPosition();
                say(player, "Hewan-hewannya aku urus!");
            }
            case "hit" -> {
                if (role != Role.MINING) { say(player, "Yang suka mukul itu Yuki."); return; }
                ServerPlayer victim = target[0].isEmpty() || target[0].equals("aku") ? player
                        : ((ServerLevel) player.level()).getServer().getPlayerList().getPlayerByName(target[0]);
                if (victim == null || victim.level() != body.level() || body.distanceTo(victim) > 5) {
                    say(player, "Orangnya nggak ada di dekatku.");
                } else if (victim.getHealth() > 4) { // cuma jitakan, tidak pernah mematikan
                    Walker.look(body, victim.getEyePosition());
                    body.swing(InteractionHand.MAIN_HAND);
                    victim.hurtServer(level(), level().damageSources().mobAttack(body), 2.0f);
                }
            }
            case "farm" -> {
                if (role != Role.TANI) { say(player, "Kebun itu bagiannya Sora."); return; }
                stopWork();
                base = null;
                farm = player.blockPosition();
                say(player, "Siap, aku urus kebunnya.");
            }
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
                Role expert = Role.forItem(Planner.id(item));
                if (expert != null && expert != role) {
                    say(player, "Itu tugasnya " + expert.displayName + ". Panggil dia ya.");
                    return;
                }
                wanted = item;
                wantedCount = bag.getOrDefault(item, 0) + Math.max(1, Math.min(count, 256));
            }
            case "attack" -> { stopWork(); hunting = target[0].equals("semua") ? "monster" : target[0]; }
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
            say(player, "Mendekat dulu.");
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
        say(player, "Ini buat kamu.");
    }

    private void pause(ServerPlayer player, String why) {
        voice("no");
        say(player, why + " Bilang 'lanjut' kalau sudah siap.");
        paused = true;
        step = null;
        ore = null;
    }

    private void finished(ServerPlayer player) {
        voice("done");
        say(player, "Sudah beres: " + Planner.id(wanted) + ".");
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
                if (step.station() != null && !atStation(player, step.station())) return;
                int time = step.kind() == Planner.Kind.SMELT ? 200 : 30;
                if (++workTicks % 8 == 0) body.swing(InteractionHand.MAIN_HAND);
                if (workTicks >= time) {
                    // tasnya dipakai bersama: cek dulu bahannya masih ada
                    if (step.take().entrySet().stream().anyMatch(e -> bag.getOrDefault(e.getKey(), 0) < e.getValue())) {
                        step = null;
                        return;
                    }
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

    /** Datangi meja crafting / furnace terdekat; kalau tidak ada, pasang punya sendiri. */
    private boolean atStation(ServerPlayer player, Block block) {
        ServerLevel level = level();
        BlockPos found = Resources.nearest(level, body.blockPosition(), s -> s.is(block), unreachable);
        if (found != null) {
            if (body.blockPosition().distSqr(found) <= 9) {
                walker.reset();
                Walker.look(body, Vec3.atCenterOf(found));
                return true;
            }
            if (walker.go(body, found, 3) == Walker.Result.STUCK) unreachable.add(found);
            return false;
        }
        Item item = block.asItem();
        if (bag.getOrDefault(item, 0) == 0) {
            step = null; // rencanakan ulang
            return false;
        }
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos spot = body.blockPosition().relative(d);
            if (level.getBlockState(spot).canBeReplaced() && !level.getBlockState(spot.below()).canBeReplaced()) {
                level.setBlock(spot, block.defaultBlockState(), Block.UPDATE_ALL);
                bag.merge(item, -1, Integer::sum);
                return false;
            }
        }
        pause(player, "Nggak ada tempat buat naruh " + Planner.id(item) + ".");
        return false;
    }

    private BlockPos findPlot(Predicate<BlockPos> wanted) {
        BlockPos best = null;
        for (BlockPos p : BlockPos.betweenClosed(farm.offset(-10, -3, -10), farm.offset(10, 3, 10)))
            if (!unreachable.contains(p) && wanted.test(p)
                    && (best == null || p.distSqr(body.blockPosition()) < best.distSqr(body.blockPosition())))
                best = p.immutable();
        return best;
    }

    private Item seed() {
        for (Item item : new Item[]{Items.WHEAT_SEEDS, Items.CARROT, Items.POTATO, Items.BEETROOT_SEEDS})
            if (bag.getOrDefault(item, 0) > 0) return item;
        return null;
    }

    private boolean hasHoe() {
        return bag.entrySet().stream().anyMatch(e -> e.getValue() > 0 && Planner.id(e.getKey()).endsWith("_hoe"));
    }

    private boolean nearWater(ServerLevel level, BlockPos pos) {
        for (BlockPos p : BlockPos.betweenClosed(pos.offset(-4, 0, -4), pos.offset(4, 0, 4)))
            if (level.getFluidState(p).is(FluidTags.WATER)) return true;
        return false;
    }

    /** Panen, tanam ulang, tanam lahan kosong, dan cangkul tanah dekat air. */
    private void farm() {
        ServerLevel level = level();
        if (plot == null) {
            plot = findPlot(p -> level.getBlockState(p).getBlock() instanceof CropBlock crop
                    && crop.isMaxAge(level.getBlockState(p)));
            if (plot == null && seed() != null)
                plot = findPlot(p -> level.getBlockState(p).is(Blocks.FARMLAND) && level.getBlockState(p.above()).isAir());
            if (plot == null && hasHoe())
                plot = findPlot(p -> (level.getBlockState(p).is(Blocks.GRASS_BLOCK) || level.getBlockState(p).is(Blocks.DIRT))
                        && level.getBlockState(p.above()).isAir() && nearWater(level, p));
            workTicks = 0;
            if (plot == null) {
                // siapkan alat dan bibit; selain itu tunggu tanaman tumbuh
                if (!hasHoe()) { wanted = Items.WOODEN_HOE; wantedCount = 1; }
                else if (seed() == null) { wanted = Items.WHEAT_SEEDS; wantedCount = 4; }
                return;
            }
        }
        if (body.blockPosition().distSqr(plot) > 9) {
            if (walker.go(body, plot, 2) == Walker.Result.STUCK || ++workTicks > 400) {
                unreachable.add(plot);
                plot = null;
            }
            return;
        }
        walker.reset();
        Walker.look(body, Vec3.atCenterOf(plot));
        if (++workTicks % 15 != 0) return;
        body.swing(InteractionHand.MAIN_HAND);
        BlockState state = level.getBlockState(plot);
        if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state)) {
            for (ItemStack drop : Block.getDrops(state, level, plot, null, body, ItemStack.EMPTY))
                bag.merge(drop.getItem(), drop.getCount(), Integer::sum);
            level.destroyBlock(plot, false);
            Item again = crop.asItem() == Items.AIR ? null : crop.asItem();
            if (state.is(Blocks.WHEAT)) again = Items.WHEAT_SEEDS;
            if (again != null && bag.getOrDefault(again, 0) > 0) plant(level, plot, again);
        } else if (state.is(Blocks.FARMLAND)) {
            Item seed = seed();
            if (seed != null) plant(level, plot.above(), seed);
        } else {
            level.setBlock(plot, Blocks.FARMLAND.defaultBlockState(), Block.UPDATE_ALL);
        }
        plot = null;
    }

    private void plant(ServerLevel level, BlockPos pos, Item seed) {
        Block crop = seed == Items.WHEAT_SEEDS ? Blocks.WHEAT : seed == Items.BEETROOT_SEEDS ? Blocks.BEETROOTS
                : seed == Items.CARROT ? Blocks.CARROTS : Blocks.POTATOES;
        level.setBlock(pos, crop.defaultBlockState(), Block.UPDATE_ALL);
        bag.merge(seed, -1, Integer::sum);
    }

    /** Lawan monster di sekitar base, lalu patroli. Tidak menggali. */
    private boolean defend() {
        ServerLevel level = level();
        if (level != baseLevel) return false;
        walker.canDig = false;
        Mob enemy = null;
        for (Mob m : level.getEntitiesOfClass(Mob.class, new AABB(base).inflate(24),
                m -> m != body && m instanceof Enemy && m.isAlive()))
            if (enemy == null || m.distanceTo(body) < enemy.distanceTo(body)) enemy = m;
        if (enemy == null) return false;
        if (body.distanceTo(enemy) > 2.8) walker.go(body, enemy.blockPosition(), 2);
        else {
            hit(level, enemy);
            if (!enemy.isAlive()) collect(level, enemy.position());
        }
        return true;
    }

    /** Dimanja: kalau pemain lapar, Sora membawakan roti (paling sering 5 menit sekali). */
    private void spoil(MinecraftServer server, ServerPlayer player) {
        if (server.getTickCount() - fedTick < 6000 || player.getFoodData().getFoodLevel() >= 14
                || body.level() != player.level() || body.distanceTo(player) > 8) return;
        fedTick = server.getTickCount();
        ItemStack bread = new ItemStack(Items.BREAD, 4);
        if (!player.getInventory().add(bread)) player.drop(bread, false);
        say(player, "Kamu kelihatan lapar. Ini roti, dimakan ya.");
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
            voice("fight");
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
        behave(server);
        moveHat();
    }

    // bagian topi: blok, x, y, z (dari atas kepala), lebar, tinggi, panjang
    private Object[][] hatParts() {
        return switch (role) {
            case MINING -> new Object[][]{ // helm proyek dengan senter
                    {"yellow_concrete", 0.0, -0.08, 0.0, 0.56, 0.22, 0.56},
                    {"yellow_concrete", 0.0, -0.08, 0.05, 0.62, 0.05, 0.72},
                    {"yellow_concrete", 0.0, 0.14, 0.0, 0.36, 0.08, 0.36},
                    {"sea_lantern", 0.0, 0.0, 0.31, 0.14, 0.11, 0.08},
                    // ekor kuda, poni, sabuk alat
                    {"black_wool", 0.0, -0.30, -0.33, 0.22, 0.22, 0.18},
                    {"black_wool", 0.0, -0.95, -0.38, 0.16, 0.68, 0.12},
                    {"black_wool", -0.17, -0.17, 0.27, 0.16, 0.14, 0.04},
                    {"black_wool", 0.29, -0.55, 0.05, 0.07, 0.50, 0.20},
                    {"black_wool", -0.29, -0.55, 0.05, 0.07, 0.50, 0.20},
                    {"yellow_terracotta", 0.0, -1.18, 0.0, 0.56, 0.10, 0.32},
                    {"iron_block", 0.20, -1.34, 0.17, 0.08, 0.18, 0.06}};
            case BAHAN -> new Object[][]{ // topi koboi
                    {"dark_oak_planks", 0.0, -0.04, 0.0, 0.95, 0.05, 0.80},
                    {"dark_oak_planks", -0.46, 0.0, 0.0, 0.08, 0.09, 0.70},
                    {"dark_oak_planks", 0.46, 0.0, 0.0, 0.08, 0.09, 0.70},
                    {"brown_terracotta", 0.0, 0.01, 0.0, 0.46, 0.26, 0.46},
                    {"red_concrete", 0.0, 0.02, 0.0, 0.48, 0.06, 0.48},
                    // twintail pendek, poni, rok dua tingkat
                    {"oxidized_copper", 0.36, -0.62, -0.10, 0.18, 0.52, 0.20},
                    {"oxidized_copper", -0.36, -0.62, -0.10, 0.18, 0.52, 0.20},
                    {"oxidized_copper", 0.12, -0.15, 0.27, 0.26, 0.12, 0.04},
                    {"brown_terracotta", 0.0, -1.22, 0.0, 0.58, 0.14, 0.36},
                    {"brown_terracotta", 0.0, -1.38, 0.0, 0.66, 0.17, 0.44},
                    {"red_concrete", 0.0, -0.62, 0.15, 0.20, 0.12, 0.06}};
            case TANI -> new Object[][]{ // topi jerami
                    {"hay_block", 0.0, -0.05, 0.0, 1.00, 0.05, 1.00},
                    {"hay_block", 0.0, 0.0, 0.0, 0.52, 0.20, 0.52},
                    {"green_wool", 0.0, 0.01, 0.0, 0.54, 0.05, 0.54},
                    // dua kepang berpita, poni, celemek
                    {"brown_wool", 0.27, -0.75, 0.08, 0.13, 0.58, 0.13},
                    {"brown_wool", -0.27, -0.75, 0.08, 0.13, 0.58, 0.13},
                    {"yellow_wool", 0.27, -0.84, 0.08, 0.15, 0.09, 0.15},
                    {"yellow_wool", -0.27, -0.84, 0.08, 0.15, 0.09, 0.15},
                    {"brown_wool", 0.0, -0.16, 0.27, 0.44, 0.12, 0.04},
                    {"green_concrete", 0.0, -1.38, 0.0, 0.60, 0.30, 0.34},
                    {"white_wool", 0.0, -1.36, 0.18, 0.32, 0.34, 0.03}};
        };
    }

    private void wearHat(ServerLevel level) {
        MinecraftServer server = level.getServer();
        for (Object[] part : hatParts()) {
            UUID id = UUID.randomUUID();
            long hi = id.getMostSignificantBits(), lo = id.getLeastSignificantBits();
            double w = (double) part[4], h = (double) part[5], d = (double) part[6];
            String command = String.format(java.util.Locale.ROOT,
                    "summon minecraft:block_display %.2f %.2f %.2f {UUID:[I;%d,%d,%d,%d],block_state:{Name:\"minecraft:%s\"},"
                            + "teleport_duration:2,transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],"
                            + "translation:[%.3ff,%.3ff,%.3ff],scale:[%.3ff,%.3ff,%.3ff]}}",
                    body.getX(), body.getY() + 1.85, body.getZ(), (int) (hi >> 32), (int) hi, (int) (lo >> 32), (int) lo,
                    part[0], (double) part[1] - w / 2, (double) part[2], (double) part[3] - d / 2, w, h, d);
            server.getCommands().performPrefixedCommand(
                    server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
            Entity piece = level.getEntity(id);
            if (piece != null) hat.add(piece);
        }
    }

    private void moveHat() {
        if (body == null || body.isRemoved()) return;
        for (Entity piece : hat)
            piece.snapTo(body.getX(), body.getY() + 1.85, body.getZ(), body.getYHeadRot(), 0);
    }

    /** Beri makan hewan supaya berkembang biak, dan punguti hasilnya. */
    private void ranchWork(ServerPlayer player) {
        ServerLevel level = level();
        AABB area = new AABB(ranch).inflate(14);
        if (level.getServer().getTickCount() % 100 == 0) collect(level, body.position());
        Animal hungry = null;
        Item food = null;
        for (Animal animal : level.getEntitiesOfClass(Animal.class, area, a -> a.getAge() == 0 && a.canFallInLove())) {
            Item item = switch (EntityType.getKey(animal.getType()).getPath()) {
                case "cow", "sheep" -> Items.WHEAT;
                case "pig" -> Items.CARROT;
                case "chicken" -> Items.WHEAT_SEEDS;
                default -> null;
            };
            // batasi 16 ekor per jenis supaya kandang tidak meledak
            if (item == null || bag.getOrDefault(item, 0) == 0
                    || level.getEntitiesOfClass(Animal.class, area, a -> a.getType() == animal.getType()).size() >= 16)
                continue;
            if (hungry == null || animal.distanceTo(body) < hungry.distanceTo(body)) {
                hungry = animal;
                food = item;
            }
        }
        if (hungry == null) {
            walker.go(body, ranch, 3);
        } else if (body.distanceTo(hungry) > 2.5) {
            walker.go(body, hungry.blockPosition(), 2);
        } else if (++workTicks % 20 == 0) {
            Walker.look(body, hungry.getEyePosition());
            body.swing(InteractionHand.MAIN_HAND);
            hungry.setInLove(null);
            bag.merge(food, -1, Integer::sum);
        }
    }

    private void behave(MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player == null || body == null || body.isRemoved()) return;
        walker.canDig = true;
        if (role == Role.TANI) spoil(server, player);
        if (base != null && defend()) return;
        walker.canDig = true;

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
        if (!paused && ranch != null) {
            walker.canDig = false;
            ranchWork(player);
            return;
        }
        if (!paused && farm != null) {
            farm();
            return;
        }
        if (builder.busy() && !building) {
            if (server.getTickCount() % 2 == 0) {
                BlockPos placed = builder.tick(2);
                if (placed != null) {
                    Walker.look(body, Vec3.atCenterOf(placed));
                    body.swing(InteractionHand.MAIN_HAND);
                }
                if (!builder.busy()) {
                    voice("done");
                    say(player, "Selesai! Gimana menurutmu?");
                }
            }
            return;
        }

        if (base != null && body.level() == baseLevel) {
            walker.canDig = false;
            if (patrol == null || server.getTickCount() % 200 == 0)
                patrol = base.offset(random.nextInt(13) - 6, 0, random.nextInt(13) - 6);
            walker.go(body, patrol, 2);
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
                say(player, "Kamu nggak capek? Mau dibantu apa?");
            }
        }
    }
}
