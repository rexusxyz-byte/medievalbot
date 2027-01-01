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
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.storage.loot.BuiltInLootTables;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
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
    private String heldTool = "";
    private boolean fishing;
    private String gearKey;
    private Vec3 glideTo;          // tujuan gerakan halus (naik/turun kasur)
    private int glideTicks;
    private BlockPos water;
    private int biteAt;
    private boolean crouchOrder;
    private boolean runOrder;
    private boolean crouching;
    private int angry;             // sisa tick lagi kesel
    private boolean delivering;
    private Item deliverItem;
    private String invite;
    private int inviteAge;
    private int nextChat = 2400;
    private int sleepAt;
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
                player.getX() + 1, player.getY(), player.getZ() + 1.5,
                (int) (hi >> 32), (int) hi, (int) (lo >> 32), (int) lo, role.displayName, role.skin);
        MinecraftServer server = level.getServer();
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
        body = (LivingEntity) level.getEntity(id);
        if (body == null) say(player, "Aku gagal muncul. Kirim latest.log ke pembuat mod ya.");
        homeKey = level.getServer().getWorldData().getLevelName() + "/" + level.dimension() + "/" + owner + "/" + role;
        bed = Homes.get(homeKey);
        sleeping = false;
        gearKey = level.getServer().getWorldData().getLevelName() + "/" + owner + "/" + role;
        if (body != null) {
            Gear.load(gearKey, level, body);
            wearHat(level);
            shownMood = "";
            heldTool = "";
            equip("iron_pickaxe");
        }
        mode = Mode.FOLLOW;
    }

    /** Ganti alat di tangan sesuai kerjaan. */
    private void equip(String tool) {
        if (body == null || tool.equals(heldTool)) return;
        heldTool = tool;
        run("item replace entity " + body.getUUID() + " weapon.mainhand with minecraft:" + tool);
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
                + text));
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
        delivering = false;
        invite = null;
        if (fishing) equip("iron_pickaxe");
        fishing = false;
        water = null;
        biteAt = 0;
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
        boolean spontaneous = input.startsWith("(");
        if (!spontaneous && input.toLowerCase().matches("(?s).*\\b(jelek|bodoh|bego|nyebelin|berisik)\\b.*")) {
            annoy(player);
            return;
        }
        if (!spontaneous && answerInvite(player, input)) return;
        // perintah yang jelas langsung dikerjakan, walau ada kata tambahan
        Brain.Reply order = spontaneous ? null : Brain.command(input);
        if (order != null) {
            say(player, order.say());
            act(player, order);
            return;
        }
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
            case "stop" -> { stopWork(); crouchOrder = false; runOrder = false; base = null; guarding = false; mode = Mode.STAY; }
            case "bed" -> claimBed(player);
            case "unequip" -> returnGear(player);
            case "fish" -> { stopWork(); base = null; fishing = true; }
            case "crouch" -> crouchOrder = true;
            case "stand" -> crouchOrder = false;
            case "run" -> { runOrder = true; mode = Mode.FOLLOW; }
            case "walk" -> runOrder = false;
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
                stopWork();
                base = null;
                ranch = player.blockPosition();
                say(player, "Hewan-hewannya aku urus!");
            }
            case "hit" -> {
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
                stopWork();
                base = null;
                farm = player.blockPosition();
                say(player, "Siap, aku urus kebunnya.");
            }
            case "resume" -> { paused = false; unreachable.clear(); }
            case "bag" -> say(player, describeBag());
            case "give" -> setoran(player, target);
            case "undo" -> { stopWork(); if (!builder.undo()) say(player, "Belum ada yang bisa dibongkar."); }
            case "build" -> build(player, target[0]);
            case "gather", "craft" -> {
                if (target[0].equals("kayu") || target[0].equals("log")) target[0] = nearbyLog();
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

    /** "setoran" = serahkan semua; "setoran batu" = batu saja (dicari dulu kalau belum punya). */
    private void setoran(ServerPlayer player, String[] target) {
        Item item = target[0].isEmpty() ? null : Planner.byName(target[0]);
        if (target[0].equals("kayu")) {
            item = bag.keySet().stream().filter(k -> Planner.isLog(k) && bag.get(k) > 0).findFirst().orElse(null);
            if (item == null) item = Planner.byName(nearbyLog());
        }
        int count = 0;
        if (target.length > 1) try { count = Integer.parseInt(target[1]); } catch (NumberFormatException ignored) { }
        stopWork();
        if (item != null && item != Items.AIR && bag.getOrDefault(item, 0) < Math.max(1, count)) {
            wanted = item;
            wantedCount = count > 0 ? Math.min(count, 256) : 16;
            say(player, "Aku carikan dulu ya, sayang.");
        }
        deliverItem = item == Items.AIR ? null : item;
        delivering = true;
    }

    private void deliver(ServerPlayer player) {
        if (body.level() != player.level()) return;
        if (body.distanceTo(player) > 3.5) {
            walker.go(body, player.blockPosition(), 2);
            return;
        }
        boolean any = false;
        for (Item item : new HashSet<>(bag.keySet())) {
            if (deliverItem != null && item != deliverItem) continue;
            int left = bag.getOrDefault(item, 0);
            while (left > 0) {
                ItemStack stack = new ItemStack(item, Math.min(left, new ItemStack(item).getMaxStackSize()));
                left -= stack.getCount();
                any = true;
                if (!player.getInventory().add(stack)) player.drop(stack, false);
            }
            bag.remove(item);
        }
        delivering = false;
        say(player, any ? "Nih setorannya, sayang." : "Tasku masih kosong, sayang.");
    }

    private String nearbyLog() {
        BlockPos tree = Resources.nearest(level(), body.blockPosition(), s -> s.is(BlockTags.LOGS), Set.of());
        return tree == null ? "oak_log" : Planner.id(level().getBlockState(tree).getBlock().asItem());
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
        return true; // Mei selalu bawa cangkul
    }

    private boolean nearWater(ServerLevel level, BlockPos pos) {
        for (BlockPos p : BlockPos.betweenClosed(pos.offset(-4, 0, -4), pos.offset(4, 0, 4)))
            if (level.getFluidState(p).is(FluidTags.WATER)) return true;
        return false;
    }

    /** Panen, tanam ulang, tanam lahan kosong, dan cangkul tanah dekat air. */
    private void farm() {
        ServerLevel level = level();
        equip("iron_hoe");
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

    /** Kalau pemain lapar, Mei membawakan roti (paling sering 5 menit sekali). */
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
        // pakai alat besi yang cocok dengan bloknya
        String own = state.is(BlockTags.LOGS) ? "iron_axe"
                : new ItemStack(Items.IRON_SHOVEL).isCorrectToolForDrops(state) ? "iron_shovel" : "iron_pickaxe";
        equip(own);
        if (tool.isEmpty() && (state.is(BlockTags.LOGS)
                || new ItemStack(Planner.byName(own)).isCorrectToolForDrops(state)))
            tool = new ItemStack(Planner.byName(own));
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
        equip("iron_sword");
        hit(level, prey);
        if (prey.isAlive()) return false;
        collect(level, prey.position());
        prey = null;
        return true;
    }

    private void hit(ServerLevel level, LivingEntity enemy) {
        Walker.look(body, enemy.getEyePosition());
        if (level.getServer().getTickCount() % 12 != 0) return;
        float damage = 8;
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
        if (player != null && body != null && !body.isRemoved()) chatter(server, player);
        behave(server);
        moveHat();
    }

    // potongan 3D: blok, x, y (dari puncak kepala), z, lebar, tinggi, panjang, goyangan
    private Object[][] hatParts() { // topi jerami
        return new Object[][]{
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
        Block color = Blocks.PINK_BED;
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

    /** Klik kanan sambil pegang armor atau tameng. false = bukan barang yang bisa dipakai. */
    public boolean equipGear(ServerPlayer player, ItemStack held) {
        var equippable = held.get(DataComponents.EQUIPPABLE);
        EquipmentSlot slot = held.is(Items.SHIELD) ? EquipmentSlot.OFFHAND
                : equippable == null ? null : equippable.slot();
        if (slot == null || !Gear.SLOTS.contains(slot)) return false;
        ItemStack old = body.getItemBySlot(slot).copy();
        body.setItemSlot(slot, held.split(1));
        if (!old.isEmpty() && !player.getInventory().add(old)) player.drop(old, false);
        if (slot == EquipmentSlot.HEAD) {
            hat.forEach(Entity::discard);
            hat.clear();
        }
        Gear.save(gearKey, level(), body);
        face("_happy");
        petAge = age;
        voice("ok");
        say(player, "Buat aku? Makasih, sayang!");
        return true;
    }

    private void returnGear(ServerPlayer player) {
        boolean any = false;
        for (EquipmentSlot slot : Gear.SLOTS) {
            ItemStack stack = body.getItemBySlot(slot).copy();
            if (stack.isEmpty()) continue;
            any = true;
            body.setItemSlot(slot, ItemStack.EMPTY);
            if (!player.getInventory().add(stack)) player.drop(stack, false);
        }
        Gear.save(gearKey, level(), body);
        if (any && !sleeping && hat.isEmpty()) wearHat(level());
        say(player, any ? "Nih, aku balikin." : "Aku lagi nggak pakai apa-apa buat dibalikin.");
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
        if (glideTicks > 0) {
            glideStep();
            return true;
        }
        ServerLevel level = level();
        long time = level.getDayTime() % 24000;
        boolean night = time > 12500 && time < 23500;
        if (!night) stayUp = false;
        boolean wants = night && !stayUp && base == null && bed != null && homeKey.contains("/" + level.dimension() + "/");
        if (wants && level.isLoaded(bed) && !(level.getBlockState(bed).getBlock() instanceof BedBlock)) wants = false;
        if (!wants) {
            sleepAt = 0;
            if (sleeping) wake();
            return false;
        }
        if (sleeping) return true;
        if (body.blockPosition().distSqr(bed) > 8) {
            walker.canDig = false;
            walker.go(body, bed, 2);
            return true;
        }
        if (sleepAt == 0) { // pamit dulu, baru rebahan
            walker.reset();
            ServerPlayer player = level.getServer().getPlayerList().getPlayer(owner);
            if (player != null) {
                Walker.look(body, player.getEyePosition());
                say(player, "Aku tidur dulu yah, sayang. Jangan begadang ya.");
            }
            sleepAt = age + 60;
        }
        if (age < sleepAt) return true;
        sleepAt = 0;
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
        body.setYRot(yaw);
        body.setYBodyRot(yaw);
        body.setYHeadRot(yaw);
        glide(new Vec3(bed.getX() + 0.5 - facing.getStepX() * 1.5, bed.getY() + 0.69,
                bed.getZ() + 0.5 - facing.getStepZ() * 1.5));
    }

    /** Pindah sedikit demi sedikit, bukan loncat. */
    private void glide(Vec3 target) {
        glideTo = target;
        glideTicks = 20;
    }

    private void glideStep() {
        Vec3 next = body.position().lerp(glideTo, 1.0 / glideTicks);
        body.snapTo(next.x, next.y, next.z, body.getYRot(), 0); // 1/20 jarak per tick
        if (--glideTicks == 0 && sleeping)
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
                    glide(new Vec3(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5));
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
        say(player, "Ehehe... elus lagi dong.");
    }

    private void wearHat(ServerLevel level) {
        if (!body.getItemBySlot(EquipmentSlot.HEAD).isEmpty()) return; // pakai helm = topi dilepas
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
        if (!sleeping && glideTicks == 0) {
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
            hat.get(i).snapTo(body.getX() + (rightX * side - frontX * back) * sway, body.getY() + NECK - (crouching ? 0.3 : 0),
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

    private static final String[] CHATS = {
            "Sayang, udah makan belum?", "Lagi mikirin apa? Cerita dong.", "Aku seneng nemenin kamu.",
            "Jangan lupa minum ya, sayang.", "Rumah kita enaknya ditambah apa lagi, ya?",
            "Pemandangannya bagus ya di sini.", "Kalau capek istirahat dulu aja, nggak apa-apa."};

    /** Tiap 2-4 menit Mei ngomong sendiri; sesekali ngajak cari bahan bareng. */
    private void chatter(MinecraftServer server, ServerPlayer player) {
        if (sleeping || config.initiativeMinutes <= 0 || ++idleTicks < nextChat) return;
        idleTicks = 0;
        nextChat = 2400 + random.nextInt(2400);
        boolean free = wanted == null && !building && !delivering && hunting == null && farm == null
                && ranch == null && !fishing && base == null && !builder.busy();
        if (free && random.nextInt(3) == 0) {
            String[][] ideas = {{"batu", "cobblestone"}, {"kayu", "kayu"}, {"batubara", "coal"}};
            String[] idea = ideas[random.nextInt(ideas.length)];
            invite = idea[1];
            inviteAge = age;
            voice("halo");
            say(player, "Sayang, cari " + idea[0] + " bareng yuk? Jawab 'Mei ayo' ya.");
        } else if (config.hasAi()) {
            hear(server, "(Pemain diam saja. Mulai obrolan singkat atas kemauanmu sendiri. action harus none.)", false);
        } else {
            say(player, CHATS[random.nextInt(CHATS.length)]);
        }
    }

    /** Jawaban atas ajakan Mei. */
    private boolean answerInvite(ServerPlayer player, String input) {
        if (invite == null || age - inviteAge > 2400) return false;
        String t = input.toLowerCase();
        if (t.matches(".*\\b(gak|ga|nggak|enggak|males|nanti|jangan)\\b.*")) {
            invite = null;
            say(player, "Oke, lain kali aja ya.");
            return true;
        }
        if (!t.matches(".*\\b(ayo|ayok|yuk|gas|oke|ok|boleh|iya)\\b.*")) return false;
        String what = invite;
        invite = null;
        voice("ok");
        say(player, "Asik! Ayo bareng.");
        act(player, new Brain.Reply("", "craft", what + " 32"));
        return true;
    }

    /** Dipukul atau diejek: dia kesel lalu membalas pelan. */
    public void annoy(ServerPlayer player) {
        if (sleeping) { say(player, "Hmm... jangan ganggu, aku ngantuk."); return; }
        if (angry > 0) return;
        angry = 120;
        voice("fight");
        say(player, "Ih, nyebelin! Sini kamu!");
    }

    private boolean sulk(ServerPlayer player) {
        if (angry <= 0 || body.level() != player.level()) return false;
        angry--;
        if (body.distanceTo(player) > 2.5) {
            walker.pace = 0.32;
            walker.go(body, player.blockPosition(), 2);
            return true;
        }
        Walker.look(body, player.getEyePosition());
        body.swing(InteractionHand.MAIN_HAND);
        if (player.getHealth() > 4) // cuma jitakan, tidak pernah mematikan
            player.hurtServer(level(), level().damageSources().mobAttack(body), 2.0f);
        say(player, "Rasain! Udah, aku nggak marah lagi.");
        angry = 0;
        return true;
    }

    private void updatePose(ServerPlayer player) {
        // jongkok kalau disuruh, atau ikut-ikutan saat pemain jongkok di dekatnya
        boolean wants = crouchOrder || (player.isShiftKeyDown() && body.distanceTo(player) < 5);
        if (wants == crouching) return;
        crouching = wants;
        run("data merge entity " + body.getUUID() + " {pose:\"" + (wants ? "crouching" : "standing") + "\"}");
    }

    private BlockPos findWater() {
        ServerLevel level = level();
        BlockPos center = body.blockPosition(), best = null;
        for (BlockPos p : BlockPos.betweenClosed(center.offset(-20, -6, -20), center.offset(20, 3, 20)))
            if (!unreachable.contains(p) && level.getFluidState(p).is(FluidTags.WATER) && level.getFluidState(p).isSource()
                    && level.getBlockState(p.above()).isAir() && (best == null || p.distSqr(center) < best.distSqr(center)))
                best = p.immutable();
        return best;
    }

    /** Mancing pakai tabel hasil pancingan asli game. */
    private void fish(ServerPlayer player) {
        ServerLevel level = level();
        walker.canDig = false;
        if (water == null) {
            water = findWater();
            biteAt = 0;
            workTicks = 0;
            if (water == null) {
                say(player, "Nggak ada air di sekitar sini, sayang.");
                fishing = false;
                return;
            }
        }
        if (body.position().distanceTo(Vec3.atCenterOf(water)) > 4.5) {
            if (walker.go(body, water, 3) == Walker.Result.STUCK || ++workTicks > 400) {
                unreachable.add(water);
                water = null;
            }
            return;
        }
        walker.reset();
        equip("fishing_rod");
        Walker.look(body, Vec3.atCenterOf(water));
        String spot = String.format(java.util.Locale.ROOT, "%.2f %.2f %.2f",
                water.getX() + 0.5, water.getY() + 1.0, water.getZ() + 0.5);
        if (biteAt == 0) {
            body.swing(InteractionHand.MAIN_HAND);
            biteAt = age + 100 + random.nextInt(200);
        }
        if (age % 10 == 0) run("particle minecraft:fishing " + spot + " 0.1 0 0.1 0.01 3");
        if (age < biteAt) return;
        biteAt = 0;
        body.swing(InteractionHand.MAIN_HAND);
        run("particle minecraft:splash " + spot + " 0.2 0 0.2 0.1 20");
        level.playSound(null, water, SoundEvents.FISHING_BOBBER_SPLASH, SoundSource.NEUTRAL, 0.6f, 1.0f);
        LootParams params = new LootParams.Builder(level)
                .withParameter(LootContextParams.ORIGIN, Vec3.atCenterOf(water))
                .withParameter(LootContextParams.TOOL, new ItemStack(Items.FISHING_ROD))
                .create(LootContextParamSets.FISHING);
        for (ItemStack catched : level.getServer().reloadableRegistries()
                .getLootTable(BuiltInLootTables.FISHING).getRandomItems(params)) {
            bag.merge(catched.getItem(), catched.getCount(), Integer::sum);
            say(player, "Dapet " + Planner.id(catched.getItem()) + "!");
        }
    }

    private void behave(MinecraftServer server) {
        ServerPlayer player = server.getPlayerList().getPlayer(owner);
        if (player == null || body == null || body.isRemoved()) return;
        walker.canDig = true;
        if (placedNear != null) checkPlacedBed(player);
        if (bedtime()) {
            crouching = false;
            return;
        }
        updatePose(player);
        boolean far = mode == Mode.FOLLOW && body.level() == player.level() && body.distanceTo(player) > 8;
        walker.pace = crouching ? 0.08 : runOrder || far ? 0.32 : 0.2;
        if (sulk(player)) return;
        spoil(server, player);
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

        if (delivering && wanted == null) {
            deliver(player);
            return;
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
        if (!paused && fishing) {
            fish(player);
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
            BlockPos slot = player.blockPosition().offset(2, 0, 1);
            if (body.blockPosition().distSqr(slot) > 4
                    && walker.go(body, slot, 1.5) == Walker.Result.MOVING) return;
        }
        Walker.look(body, player.getEyePosition());
    }
}
