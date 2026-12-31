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
import net.minecraft.sounds.SoundSource;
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
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.BedPart;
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

    private static final double NECK = 1.41; // tinggi poros kepala
    private static final Map<Companion, BlockPos> claims = new HashMap<>(); // blok yang sedang digarap
    private boolean together;     // perintah untuk "kalian": semua ikut membantu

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
    private String shownMood = "";
    private BlockPos bed;          // bagian kepala kasur
    private String homeKey;
    private boolean sleeping;
    private Vec3 dropSpot;
    private int breaking;
    private int pickupTicks;
    private BlockPos placedNear;   // kasur yang baru dipasang pemain
    private boolean stayUp;        // disuruh begadang sampai pagi
    private int age;
    private int petAge = -1000;
    private Vec3 lastPos = Vec3.ZERO;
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
        this.planner = new Planner(bag, role);
        this.config = config;
        this.owner = owner;
        this.role = role;
        this.brain = new Brain(config, role);
    }

    private ServerLevel level() { return (ServerLevel) body.level(); }

    static String tag(UUID owner, Role role) { return "mb_" + owner.toString().replace("-", "") + "_" + role.skin; }

    public void spawn(ServerPlayer player) {
        remove();
        ServerLevel level = (ServerLevel) player.level();
        // mannequin = entity berbentuk player, skinnya dari file di dalam mod
        UUID id = UUID.randomUUID();
        long hi = id.getMostSignificantBits(), lo = id.getLeastSignificantBits();
        String command = String.format(java.util.Locale.ROOT,
                "summon minecraft:mannequin %.2f %.2f %.2f {UUID:[I;%d,%d,%d,%d],CustomName:\"%s\",CustomNameVisible:1b,"
                        + "profile:{texture:\"medievalbot:entity/%s\",model:\"slim\"},immovable:1b,hide_description:1b,"
                        + "Invulnerable:1b,NoGravity:1b,Tags:[\"" + tag(owner, role) + "\"]}",
                player.getX() + role.ordinal() - 1, player.getY(), player.getZ() + 1.5,
                (int) (hi >> 32), (int) hi, (int) (lo >> 32), (int) lo, role.displayName, role.skin);
        MinecraftServer server = level.getServer();
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
        body = (LivingEntity) level.getEntity(id);
        if (body == null) say(player, "Aku gagal muncul. Kirim latest.log ke pembuat mod ya.");
        homeKey = level.getServer().getWorldData().getLevelName() + "/" + level.dimension() + "/" + owner + "/" + role;
        bed = Homes.get(homeKey);
        sleeping = false;
        if (body != null) {
            wearHat(level);
            shownMood = "";
            String tool = switch (role) {
                case MINING -> "iron_pickaxe";
                case BAHAN -> "iron_axe";
                case TANI -> "iron_hoe";
            };
            run("item replace entity " + body.getUUID() + " weapon.mainhand with minecraft:" + tool);
        }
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
        claims.remove(this);
        wanted = null;
        building = false;
        hunting = null;
        step = null;
        ore = null;
        prey = null;
        dropSpot = null;
        breaking = 0;
        paused = false;
        workTicks = 0;
        farm = null;
        plot = null;
        ranch = null;
    }

    public void hear(MinecraftServer server, String input, boolean forAll) {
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
                    together = forAll;
                    act(now, reply);
                }));
    }

    private void act(ServerPlayer player, Brain.Reply reply) {
        String[] target = reply.structure().trim().toLowerCase().split("\\s+");
        if (!reply.action().equals("none")) voice("ok");
        if (sleeping && !reply.action().equals("none") && !reply.action().equals("sleep")) wake();
        if (!reply.action().equals("none") && !reply.action().equals("sleep") && !reply.action().equals("bed")) stayUp = true;
        switch (reply.action()) {
            case "follow" -> { stopWork(); base = null; mode = Mode.FOLLOW; }
            case "come" -> { stopWork(); base = null; mode = Mode.FOLLOW; }
            case "stay" -> { stopWork(); base = null; mode = Mode.STAY; }
            case "stop" -> { stopWork(); base = null; guarding = false; mode = Mode.STAY; }
            case "bed" -> claimBed(player);
            case "sleep" -> {
                stayUp = false;
                if (bed == null) say(player, "Aku belum punya kasur. Dekatkan aku ke kasur, lalu bilang 'ini kasurmu'.");
            }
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
                if (target[0].equals("kayu") || target[0].equals("log")) { // jenis pohon yang ada di dekat sini
                    BlockPos tree = Resources.nearest(level(), body.blockPosition(), s -> s.is(BlockTags.LOGS), Set.of());
                    target[0] = tree == null ? "oak_log"
                            : Planner.id(level().getBlockState(tree).getBlock().asItem());
                }
                Item item = Planner.byName(target[0]);
                if (item == null || item == Items.AIR) {
                    say(player, "Aku nggak kenal '" + target[0] + "'. Pakai nama Inggrisnya, misal iron_pickaxe.");
                    return;
                }
                int count = 1;
                if (target.length > 1) try { count = Integer.parseInt(target[1]); } catch (NumberFormatException ignored) { }
                stopWork();
                Role expert = Role.forItem(Planner.id(item));
                if (!together && expert != null && expert != role) {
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
        if (pickingUp()) return;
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
        return role == Role.TANI // Sora sudah memegang cangkul
                || bag.entrySet().stream().anyMatch(e -> e.getValue() > 0 && Planner.id(e.getKey()).endsWith("_hoe"));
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
            Set<BlockPos> skip = new HashSet<>(unreachable);
            claims.forEach((bot, pos) -> { if (bot != this) skip.add(pos); });
            ore = Resources.nearest(level, body.blockPosition(), step.blocks(), skip);
            while (ore != null && level.getBlockState(ore).is(BlockTags.LOGS)
                    && step.blocks().test(level.getBlockState(ore.below()))) ore = ore.below();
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
        if (body.getEyePosition().distanceTo(Vec3.atCenterOf(ore)) > 4.5) {
            // jalan sampai terjangkau; kalau mentok, cari yang lain
            if (walker.go(body, ore, 2) == Walker.Result.STUCK || ++workTicks > 600) {
                unreachable.add(ore);
                ore = null;
            }
            breaking = 0;
            return;
        }
        claims.put(this, ore);
        walker.reset();
        Walker.look(body, Vec3.atCenterOf(ore));
        BlockState state = level.getBlockState(ore);
        ItemStack tool = ItemStack.EMPTY;
        for (Item item : bag.keySet())
            if (bag.get(item) > 0 && new ItemStack(item).isCorrectToolForDrops(state)) tool = new ItemStack(item);
        // alat bawaan di tangan ikut dipakai
        Item own = role == Role.MINING ? Items.IRON_PICKAXE : role == Role.BAHAN ? Items.IRON_AXE : Items.IRON_HOE;
        if (tool.isEmpty() && (new ItemStack(own).isCorrectToolForDrops(state)
                || role == Role.BAHAN && state.is(BlockTags.LOGS))) tool = new ItemStack(own);
        // lama memukul tergantung kerasnya blok, mirip pemain
        int needed = Math.max(12, (int) (state.getDestroySpeed(level, ore) * (tool.isEmpty() ? 30 : 15)));
        if (++breaking % 5 == 1) {
            body.swing(InteractionHand.MAIN_HAND);
            var sound = state.getSoundType();
            level.playSound(null, ore, sound.getHitSound(), SoundSource.BLOCKS, 0.4f, sound.getPitch() * 0.6f);
        }
        level.destroyBlockProgress(body.getId(), ore, Math.min(9, breaking * 10 / needed));
        if (breaking < needed) return;
        level.destroyBlockProgress(body.getId(), ore, -1);
        for (ItemStack drop : Block.getDrops(state, level, ore, level.getBlockEntity(ore), body, tool))
            Block.popResource(level, ore, drop); // barang jatuh ke tanah dulu
        level.destroyBlock(ore, false);
        dropSpot = Vec3.atCenterOf(ore);
        pickupTicks = 0;
        breaking = 0;
        // pohon: lanjut ke batang di atasnya
        BlockPos above = ore.above();
        ore = state.is(BlockTags.LOGS) && step.blocks().test(level.getBlockState(above)) ? above : null;
        if (ore == null) step = null;
    }

    /** Tunggu sebentar, dekati, lalu pungut barang yang jatuh. true = masih memungut. */
    private boolean pickingUp() {
        if (dropSpot == null) return false;
        pickupTicks++;
        BlockPos spot = BlockPos.containing(dropSpot);
        if (pickupTicks < 80 && body.position().distanceTo(dropSpot) > 2.5
                && walker.go(body, spot, 1.5) == Walker.Result.MOVING) return true;
        if (pickupTicks < 15) return true;
        collect(level(), dropSpot);
        collect(level(), body.position());
        dropSpot = null;
        return false;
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

    // potongan 3D: blok, x, y (dari puncak kepala), z, lebar, tinggi, panjang, goyangan
    private Object[][] hatParts() {
        return switch (role) {
            case MINING -> new Object[][]{
                    {"yellow_concrete", 0.000, -0.060, 0.000, 0.620, 0.060, 0.341, 0.0},
                    {"yellow_concrete", 0.000, -0.058, 0.000, 0.341, 0.060, 0.620, 0.0},
                    {"yellow_concrete", 0.000, -0.056, 0.000, 0.508, 0.060, 0.508, 0.0},
                    {"yellow_concrete", 0.000, 0.000, 0.000, 0.520, 0.140, 0.286, 0.0},
                    {"yellow_concrete", 0.000, 0.002, 0.000, 0.286, 0.140, 0.520, 0.0},
                    {"yellow_concrete", 0.000, 0.004, 0.000, 0.426, 0.140, 0.426, 0.0},
                    {"yellow_concrete", 0.000, 0.140, 0.000, 0.360, 0.080, 0.198, 0.0},
                    {"yellow_concrete", 0.000, 0.142, 0.000, 0.198, 0.080, 0.360, 0.0},
                    {"yellow_concrete", 0.000, 0.144, 0.000, 0.295, 0.080, 0.295, 0.0},
                    {"orange_concrete", 0.000, 0.215, 0.000, 0.080, 0.030, 0.400, 0.0},
                    {"iron_block", 0.000, 0.000, 0.300, 0.180, 0.130, 0.050, 0.0},
                    {"sea_lantern", 0.000, 0.020, 0.330, 0.120, 0.090, 0.030, 0.0}};
            case BAHAN -> new Object[][]{
                    {"dark_oak_planks", 0.000, -0.050, 0.000, 0.900, 0.040, 0.495, 0.0},
                    {"dark_oak_planks", 0.000, -0.048, 0.000, 0.495, 0.040, 0.900, 0.0},
                    {"dark_oak_planks", 0.000, -0.046, 0.000, 0.738, 0.040, 0.738, 0.0},
                    {"dark_oak_planks", 0.430, -0.010, 0.000, 0.070, 0.060, 0.500, 0.0},
                    {"dark_oak_planks", -0.430, -0.010, 0.000, 0.070, 0.060, 0.500, 0.0},
                    {"dark_oak_planks", 0.470, 0.040, 0.000, 0.050, 0.050, 0.340, 0.0},
                    {"dark_oak_planks", -0.470, 0.040, 0.000, 0.050, 0.050, 0.340, 0.0},
                    {"brown_terracotta", 0.000, -0.010, 0.000, 0.500, 0.200, 0.275, 0.0},
                    {"brown_terracotta", 0.000, -0.008, 0.000, 0.275, 0.200, 0.500, 0.0},
                    {"brown_terracotta", 0.000, -0.006, 0.000, 0.410, 0.200, 0.410, 0.0},
                    {"brown_terracotta", 0.120, 0.190, 0.000, 0.170, 0.060, 0.400, 0.0},
                    {"brown_terracotta", -0.120, 0.190, 0.000, 0.170, 0.060, 0.400, 0.0},
                    {"red_concrete", 0.000, 0.020, 0.000, 0.520, 0.055, 0.286, 0.0},
                    {"red_concrete", 0.000, 0.022, 0.000, 0.286, 0.055, 0.520, 0.0},
                    {"red_concrete", 0.000, 0.024, 0.000, 0.426, 0.055, 0.426, 0.0},
                    {"gold_block", 0.000, 0.020, 0.270, 0.080, 0.070, 0.030, 0.0}};
            case TANI -> new Object[][]{
                    {"bamboo_planks", 0.000, -0.070, 0.000, 1.040, 0.035, 0.572, 0.0},
                    {"bamboo_planks", 0.000, -0.068, 0.000, 0.572, 0.035, 1.040, 0.0},
                    {"bamboo_planks", 0.000, -0.066, 0.000, 0.853, 0.035, 0.853, 0.0},
                    {"bamboo_mosaic", 0.000, -0.045, 0.000, 0.900, 0.035, 0.495, 0.0},
                    {"bamboo_mosaic", 0.000, -0.043, 0.000, 0.495, 0.035, 0.900, 0.0},
                    {"bamboo_mosaic", 0.000, -0.041, 0.000, 0.738, 0.035, 0.738, 0.0},
                    {"bamboo_mosaic", 0.000, -0.010, 0.000, 0.540, 0.140, 0.297, 0.0},
                    {"bamboo_mosaic", 0.000, -0.008, 0.000, 0.297, 0.140, 0.540, 0.0},
                    {"bamboo_mosaic", 0.000, -0.006, 0.000, 0.443, 0.140, 0.443, 0.0},
                    {"bamboo_mosaic", 0.000, 0.130, 0.000, 0.460, 0.070, 0.253, 0.0},
                    {"bamboo_mosaic", 0.000, 0.132, 0.000, 0.253, 0.070, 0.460, 0.0},
                    {"bamboo_mosaic", 0.000, 0.134, 0.000, 0.377, 0.070, 0.377, 0.0},
                    {"bamboo_planks", 0.000, 0.190, 0.000, 0.320, 0.040, 0.176, 0.0},
                    {"bamboo_planks", 0.000, 0.192, 0.000, 0.176, 0.040, 0.320, 0.0},
                    {"bamboo_planks", 0.000, 0.194, 0.000, 0.262, 0.040, 0.262, 0.0},
                    {"green_wool", 0.000, 0.000, 0.000, 0.565, 0.065, 0.311, 0.0},
                    {"green_wool", 0.000, 0.002, 0.000, 0.311, 0.065, 0.565, 0.0},
                    {"green_wool", 0.000, 0.004, 0.000, 0.463, 0.065, 0.463, 0.0},
                    {"green_wool", 0.070, 0.000, -0.310, 0.130, 0.090, 0.060, 0.0},
                    {"green_wool", -0.070, 0.000, -0.310, 0.130, 0.090, 0.060, 0.0},
                    {"green_wool", 0.080, -0.260, -0.330, 0.070, 0.270, 0.030, 2.0},
                    {"green_wool", -0.080, -0.260, -0.330, 0.070, 0.270, 0.030, 2.0},
                    {"yellow_wool", 0.220, 0.020, 0.220, 0.090, 0.090, 0.090, 0.0},
                    {"white_wool", 0.290, 0.020, 0.190, 0.070, 0.070, 0.070, 0.0}};
        };
    }

    private void run(String command) {
        ServerLevel level = level();
        MinecraftServer server = level.getServer();
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
    }

    private void face(String mood) {
        if (mood.equals(shownMood)) return;
        shownMood = mood;
        run("data merge entity " + body.getUUID() + " {profile:{texture:\"medievalbot:entity/" + role.skin + mood
                + "\",model:\"slim\"}}");
    }

    public void expectBed(BlockPos clicked) { placedNear = clicked; }

    /** Dipanggil satu tick setelah pemain memasang kasur bernama. */
    private void checkPlacedBed(ServerPlayer player) {
        ServerLevel level = (ServerLevel) player.level();
        Block color = switch (role) {
            case MINING -> Blocks.YELLOW_BED;
            case BAHAN -> Blocks.BROWN_BED;
            case TANI -> Blocks.GREEN_BED;
        };
        BlockPos found = Resources.nearest(level, placedNear, s -> s.is(color), Set.of());
        if (found != null && found.distSqr(placedNear) <= 9 && homeKey.contains("/" + level.dimension() + "/")) {
            BlockState state = level.getBlockState(found);
            bed = state.getValue(BedBlock.PART) == BedPart.HEAD ? found : found.relative(state.getValue(BedBlock.FACING));
            Homes.set(homeKey, bed);
            stayUp = false;
            voice("ok");
            say(player, "Kasur baru buatku? Makasih!");
        }
        placedNear = null;
    }

    private void claimBed(ServerPlayer player) {
        ServerLevel level = (ServerLevel) player.level();
        BlockPos found = Resources.nearest(level, player.blockPosition(),
                s -> s.getBlock() instanceof BedBlock, Set.of());
        if (found == null || found.distSqr(player.blockPosition()) > 36) {
            say(player, "Berdiri dekat kasurnya dulu, ya.");
            return;
        }
        BlockState state = level.getBlockState(found);
        bed = state.getValue(BedBlock.PART) == BedPart.HEAD ? found : found.relative(state.getValue(BedBlock.FACING));
        Homes.set(homeKey, bed);
        stayUp = false;
        say(player, "Ini kasurku? Makasih, nanti malam aku tidur di sini.");
    }

    /** true = sedang tidur atau sedang jalan pulang ke kasur. */
    private boolean bedtime() {
        ServerLevel level = level();
        long time = level.getDayTime() % 24000;
        boolean night = time > 12500 && time < 23500;
        if (!night) stayUp = false;
        boolean wants = night && !stayUp && base == null && bed != null && homeKey.contains("/" + level.dimension() + "/");
        if (wants && level.isLoaded(bed) && !(level.getBlockState(bed).getBlock() instanceof BedBlock)) wants = false;
        if (!wants) {
            if (sleeping) wake();
            return false;
        }
        if (sleeping) return true;
        if (body.blockPosition().distSqr(bed) > 8) {
            walker.canDig = false;
            walker.go(body, bed, 2);
            return true;
        }
        sleep(level);
        return true;
    }

    private void sleep(ServerLevel level) {
        sleeping = true;
        walker.reset();
        Direction facing = level.getBlockState(bed).getValue(BedBlock.FACING);
        float yaw = switch (facing) {
            case SOUTH -> 90;
            case WEST -> 0;
            case NORTH -> 270;
            default -> 180;
        };
        hat.forEach(Entity::discard); // topi dilepas saat tidur
        hat.clear();
        body.snapTo(bed.getX() + 0.5 - facing.getStepX() * 1.5, bed.getY() + 0.69,
                bed.getZ() + 0.5 - facing.getStepZ() * 1.5, yaw, 0);
        body.setYBodyRot(yaw);
        body.setYHeadRot(yaw);
        run("data merge entity " + body.getUUID() + " {pose:\"sleeping\"}");
    }

    private void wake() {
        sleeping = false;
        run("data merge entity " + body.getUUID() + " {pose:\"standing\"}");
        if (bed != null) { // berdiri di samping kasur
            ServerLevel level = level();
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos spot = bed.relative(d);
                if (level.getBlockState(spot).getCollisionShape(level, spot).isEmpty()
                        && level.getBlockState(spot.above()).getCollisionShape(level, spot.above()).isEmpty()) {
                    body.snapTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, body.getYRot(), 0);
                    break;
                }
            }
        }
        wearHat(level());
    }

    public boolean is(Entity entity) { return body != null && body == entity; }

    /** Dielus: senyum, muncul hati, bersuara. */
    public void pet(ServerPlayer player) {
        if (age - petAge < 60) return;
        petAge = age;
        Walker.look(body, player.getEyePosition());
        face("_happy");
        run(String.format(java.util.Locale.ROOT, "particle minecraft:heart %.2f %.2f %.2f 0.3 0.2 0.3 0 7",
                body.getX(), body.getY() + 2.3, body.getZ()));
        voice("pet");
        say(player, switch (role) {
            case MINING -> "H-hei! Jangan elus-elus... sebentar aja ya.";
            case BAHAN -> "Hehe! Lagi, lagi!";
            case TANI -> "M-malu... tapi makasih.";
        });
    }

    private void wearHat(ServerLevel level) {
        MinecraftServer server = level.getServer();
        for (Object[] part : hatParts()) {
            UUID id = UUID.randomUUID();
            long hi = id.getMostSignificantBits(), lo = id.getLeastSignificantBits();
            double w = (double) part[4], h = (double) part[5], d = (double) part[6];
            String command = String.format(java.util.Locale.ROOT,
                    "summon minecraft:block_display %.2f %.2f %.2f {UUID:[I;%d,%d,%d,%d],block_state:{Name:\"minecraft:%s\"},"
                            + "Tags:[\"" + tag(owner, role) + "\"],teleport_duration:2,transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],"
                            + "translation:[%.3ff,%.3ff,%.3ff],scale:[%.3ff,%.3ff,%.3ff]}}",
                    body.getX(), body.getY() + NECK, body.getZ(), (int) (hi >> 32), (int) hi, (int) (lo >> 32), (int) lo,
                    part[0], (double) part[1] - w / 2, 1.85 - NECK + (double) part[2], (double) part[3] - d / 2, w, h, d);
            server.getCommands().performPrefixedCommand(
                    server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
            Entity piece = level.getEntity(id);
            if (piece != null) hat.add(piece);
        }
    }

    private void moveHat() {
        if (body == null || body.isRemoved()) return;
        age++;
        boolean walking = body.position().distanceToSqr(lastPos) > 0.0004;
        lastPos = body.position();
        // ekspresi: senyum setelah dielus, sesekali berkedip
        if (!sleeping) {
            ServerLevel level = level();
            BlockPos below = BlockPos.containing(body.getX(), body.getY() - 0.05, body.getZ());
            if (level.getBlockState(below).getCollisionShape(level, below).isEmpty()
                    && level.getFluidState(below).isEmpty())
                body.snapTo(body.getX(), body.getY() - Math.min(0.25, body.getY() - below.getY()), body.getZ(),
                        body.getYRot(), body.getXRot());
        }
        if (sleeping) {
            face("_blink");
            return;
        }
        face(age - petAge < 60 ? "_happy" : age % 70 < 3 ? "_blink" : "");
        double yaw = Math.toRadians(body.getYHeadRot());
        double rightX = Math.cos(yaw), rightZ = Math.sin(yaw);
        double frontX = -Math.sin(yaw), frontZ = Math.cos(yaw);
        // jalan: rambut dan rok berayun; dielus: aksesori ikut bergoyang senang
        boolean happy = age - petAge < 40;
        double side = walking ? Math.sin(age * 0.45) * 0.035 : happy ? Math.sin(age * 0.9) * 0.03 : Math.sin(age * 0.08) * 0.006;
        double back = walking ? 0.035 + Math.abs(Math.sin(age * 0.45)) * 0.02 : 0;
        Object[][] parts = hatParts();
        for (int i = 0; i < hat.size() && i < parts.length; i++) {
            double sway = (double) parts[i][7];
            hat.get(i).snapTo(body.getX() + (rightX * side - frontX * back) * sway, body.getY() + NECK,
                    body.getZ() + (rightZ * side - frontZ * back) * sway, body.getYHeadRot(), body.getXRot());
        }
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
        if (placedNear != null) checkPlacedBed(player);
        if (bedtime()) return;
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
        if (mode == Mode.FOLLOW && body.level() == player.level()) {
            // tiap bot punya tempat sendiri di sekitar pemain supaya tidak menumpuk
            BlockPos slot = switch (role) {
                case MINING -> player.blockPosition().offset(-3, 0, -1);
                case BAHAN -> player.blockPosition().offset(3, 0, -1);
                case TANI -> player.blockPosition().offset(0, 0, 3);
            };
            if (body.blockPosition().distSqr(slot) > 4
                    && walker.go(body, slot, 1.5) == Walker.Result.MOVING) return;
        }
        Walker.look(body, player.getEyePosition());

        // pikiran sendiri: mulai ngobrol kalau lama sepi
        if (!paused && config.initiativeMinutes > 0 && ++idleTicks >= config.initiativeMinutes * 1200) {
            idleTicks = 0;
            if (config.hasAi()) {
                hear(server, "(Pemain diam saja. Mulai obrolan atau usulkan sesuatu atas kemauanmu sendiri. action harus none.)", false);
            } else {
                say(player, "Kamu nggak capek? Mau dibantu apa?");
            }
        }
    }
}
