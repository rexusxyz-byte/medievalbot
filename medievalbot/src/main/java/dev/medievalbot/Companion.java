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
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.Pose;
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
import net.minecraft.world.item.trading.Merchant;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.EnumMap;
import java.util.ArrayList;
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
    private BlockPos ranch;
    private String shownMood = "";
    private String heldTool = "";
    private boolean fishing;
    private boolean following;
    private Vec3 glance;
    private int glanceUntil;
    private boolean farmIdle;
    private Mob foe;                // monster yang sedang dikejar
    private int chaseTicks;
    private final Set<UUID> ignored = new HashSet<>();
    private String gearKey;
    private boolean trading;
    private boolean sold;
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
        MeiEntity mei = MeiEntity.TYPE.create(level, EntitySpawnReason.COMMAND);
        if (mei != null) {
            mei.snapTo(player.getX() + 1, player.getY(), player.getZ() + 1, player.getYRot(), 0);
            mei.setCustomName(Component.literal(Look.get().name));
            mei.setCustomNameVisible(true);
            mei.setInvulnerable(true);
            mei.setPersistenceRequired();
            level.addFreshEntity(mei);
        }
        body = mei;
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
        if (body != null) body.discard();
        body = null;
    }

    public void say(ServerPlayer player, String text) {
        player.sendSystemMessage(Component.literal("<" + Look.get().name + "> "
                + text));
    }

    private void stopWork() {
        builder.stop();
        walker.reset();
        unreachable.clear();
        claims.remove(this);
        foe = null;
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
        trading = false;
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
            say(player, "Yah, aku ketinggalan jauh nih. Ketik /bot panggil dong.");
            return;
        }
        if (thinking) {
            say(player, "Bentar, lagi mikir~");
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
        brain.think(input.replaceAll("(?i)" + java.util.regex.Pattern.quote(Look.get().name), "").trim(), situation)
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
                if (bed == null) say(player, "Aku belum punya kasur nih. Ajak aku ke deket kasur, terus bilang 'ini kasurmu'.");
            }
            case "guard" -> {
                guarding = true;
                mode = Mode.FOLLOW;
                if (target[0].equals("base")) {
                    stopWork();
                    base = player.blockPosition();
                    baseLevel = (ServerLevel) player.level();
                    say(player, "Siap, base aku jagain. Santai aja.");
                }
            }
            case "ranch" -> {
                stopWork();
                base = null;
                ranch = player.blockPosition();
                say(player, "Hewannya biar aku yang urus~");
            }
            case "hit" -> {
                ServerPlayer victim = target[0].isEmpty() || target[0].equals("aku") ? player
                        : ((ServerLevel) player.level()).getServer().getPlayerList().getPlayerByName(target[0]);
                if (victim == null || victim.level() != body.level() || body.distanceTo(victim) > 5) {
                    say(player, "Orangnya nggak ada di sini, ih.");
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
                say(player, "Oke, kebunnya aku urusin ya.");
            }
            case "resume" -> { paused = false; unreachable.clear(); }
            case "bag" -> say(player, describeBag());
            case "trade" -> startTrade(player);
            case "give" -> setoran(player, target);
            case "undo" -> { stopWork(); if (!builder.undo()) say(player, "Belum ada yang bisa dibongkar, tau."); }
            case "build" -> build(player, target[0]);
            case "gather", "craft" -> {
                if (target[0].equals("kayu") || target[0].equals("log")) target[0] = nearbyLog();
                Item item = Planner.byName(target[0]);
                if (item == null || item == Items.AIR) {
                    say(player, "Hah, '" + target[0] + "' itu apa? Coba pakai nama Inggrisnya deh, misal iron pickaxe.");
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
            say(player, "Aku baru bisa bikin: " + String.join(", ", Builder.TYPES) + ".");
            return;
        }
        stopWork();
        BlockPos origin = player.blockPosition().relative(player.getDirection(), 6);
        builder.start(type, (ServerLevel) player.level(), origin, player.getDirection());
        buildSite = player.blockPosition();
        building = true;
        say(player, "Oke, aku cari bahannya dulu ya~");
    }

    private String describeBag() {
        List<String> items = new ArrayList<>();
        bag.forEach((item, n) -> { if (n > 0) items.add(n + " " + Planner.label(item)); });
        return items.isEmpty() ? "Tasku kosong" : "Isi tas: " + String.join(", ", items);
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
            say(player, "Bentar ya sayang, aku cariin dulu.");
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
        say(player, any ? "Nih setorannya, sayang~" : "Yah, tasku masih kosong.");
    }

    private String nearbyLog() {
        BlockPos tree = Resources.nearest(level(), body.blockPosition(), s -> s.is(BlockTags.LOGS), Set.of());
        return tree == null ? "oak_log" : Planner.id(level().getBlockState(tree).getBlock().asItem());
    }

    private void pause(ServerPlayer player, String why) {
        say(player, why + " Bilang 'lanjut' aja kalau mau diterusin.");
        paused = true;
        step = null;
        ore = null;
    }

    private void finished(ServerPlayer player) {
        say(player, "Beres! Dapet " + bag.getOrDefault(wanted, 0) + " " + Planner.label(wanted) + ".");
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
                    if (tree == null) { pause(player, "Nggak ada pohon di sini, nih."); return; }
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
                    say(player, "Bahannya udah komplit, gas bangun!");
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
            case FAIL -> pause(player, "Aduh, " + step.problem() + " nih.");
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
        pause(player, "Nggak ada tempat buat naruh nih " + Planner.label(item) + ".");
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
            if (plot == null) // tebu paling bawah disisakan; labu dan semangka dipanen
                plot = findPlot(p -> level.getBlockState(p).is(Blocks.PUMPKIN) || level.getBlockState(p).is(Blocks.MELON)
                        || level.getBlockState(p).is(Blocks.SUGAR_CANE) && level.getBlockState(p.below()).is(Blocks.SUGAR_CANE));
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
                else if (!farmIdle) {
                    ServerPlayer player = level.getServer().getPlayerList().getPlayer(owner);
                    if (player != null) say(player, "Kebunnya udah beres, tinggal nunggu tumbuh~");
                    farmIdle = true;
                }
                return;
            }
        }
        farmIdle = false;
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
        if (state.is(Blocks.PUMPKIN) || state.is(Blocks.MELON) || state.is(Blocks.SUGAR_CANE)) {
            for (ItemStack drop : Block.getDrops(state, level, plot, null, body, ItemStack.EMPTY))
                bag.merge(drop.getItem(), drop.getCount(), Integer::sum);
            level.destroyBlock(plot, false);
        } else if (state.getBlock() instanceof CropBlock crop && crop.isMaxAge(state)) {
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

    /** Monster jahat yang boleh diserang. Yang diberi name tag tidak disentuh. */
    private boolean hostile(Mob mob) {
        if (mob == body || !mob.isAlive() || mob.hasCustomName() || !(mob instanceof Enemy)) return false;
        String type = EntityType.getKey(mob.getType()).getPath();
        // yang netral atau terlalu berbahaya jangan dipancing
        return !type.equals("enderman") && !type.equals("zombified_piglin") && !type.equals("warden");
    }

    /** Lihat monster: datangi, baru tebas dari dekat. true = sedang bertarung. */
    private boolean engage() {
        ServerLevel level = level();
        int tick = level.getServer().getTickCount();
        if (tick % 600 == 0) ignored.clear();
        if (foe != null && (!hostile(foe) || foe.level() != level || body.distanceTo(foe) > 24)) foe = null;
        if (foe == null) {
            if (tick % 10 != 0) return false;
            AABB area = base != null && level == baseLevel ? new AABB(base).inflate(24)
                    : body.getBoundingBox().inflate(16, 6, 16);
            for (Mob mob : level.getEntitiesOfClass(Mob.class, area,
                    m -> hostile(m) && !ignored.contains(m.getUUID()) && body.hasLineOfSight(m)))
                if (foe == null || mob.distanceTo(body) < foe.distanceTo(body)) foe = mob;
            if (foe == null) return false;
            chaseTicks = 0;
        }
        walker.canDig = false;
        walker.pace = 0.28;
        if (body.distanceTo(foe) > 2.8 || !body.hasLineOfSight(foe)) {
            if (walker.go(body, foe.blockPosition(), 1.5) == Walker.Result.STUCK || ++chaseTicks > 200) {
                ignored.add(foe.getUUID()); // tidak terjangkau, tinggalkan
                foe = null;
            }
            return true;
        }
        chaseTicks = 0;
        walker.reset();
        equip("iron_sword");
        hit(level, foe);
        if (!foe.isAlive()) {
            collect(level, foe.position());
            foe = null;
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
        say(player, "Kamu laper ya? Nih roti, makan dulu.");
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
                pause(player, "Nggak nemu " + Planner.label(step.item()) + " di sekitar sini.");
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
        List<BlockPos> tree = state.is(BlockTags.LOGS) ? Timber.tree(level, ore) : List.of();
        if (!tree.isEmpty()) {
            fell(level, tree);
            return;
        }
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
        if (++breaking % 7 == 1) {
            body.swing(InteractionHand.MAIN_HAND);
            run(String.format(java.util.Locale.ROOT, "particle minecraft:block{block_state:\"%s\"} %.2f %.2f %.2f 0.3 0.3 0.3 0.05 12",
                    net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()),
                    ore.getX() + 0.5, ore.getY() + 0.5, ore.getZ() + 0.5));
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

    /** Sekali tebas, seluruh pohon rubuh; kayunya jatuh di pangkal lalu dipungut. */
    private void fell(ServerLevel level, List<BlockPos> tree) {
        equip("iron_axe");
        if (++breaking == 1) body.swing(InteractionHand.MAIN_HAND);
        if (breaking < 8) return;
        breaking = 0;
        BlockPos base = tree.get(0);
        for (BlockPos log : tree) {
            List<ItemStack> drops = Block.getDrops(level.getBlockState(log), level, log, null, body,
                    new ItemStack(Items.IRON_AXE));
            level.destroyBlock(log, false);
            drops.forEach(drop -> Block.popResource(level, base, drop));
        }
        dropSpot = Vec3.atCenterOf(base);
        pickupTicks = 0;
        ore = null;
        step = null;
    }

    /** Barang yang dilempar pemain di sekitar Mei. */
    private ItemEntity thrown(ServerPlayer player, Predicate<ItemStack> wanted) {
        ItemEntity best = null;
        for (ItemEntity drop : level().getEntitiesOfClass(ItemEntity.class, body.getBoundingBox().inflate(8, 3, 8),
                d -> d.getOwner() == player && d.getAge() > 10 && wanted.test(d.getItem())))
            if (best == null || drop.distanceTo(body) < best.distanceTo(body)) best = drop;
        return best;
    }

    /** Tawaran villager yang membeli barang di tas dengan emerald; null = tidak ada. */
    private MerchantOffer deal(Mob mob) {
        if (!(mob instanceof Merchant merchant) || !mob.isAlive() || mob.isSleeping()) return null;
        for (MerchantOffer offer : merchant.getOffers()) {
            ItemStack cost = offer.getCostA();
            if (!offer.isOutOfStock() && offer.getResult().is(Items.EMERALD) && offer.getCostB().isEmpty()
                    && bag.getOrDefault(cost.getItem(), 0) >= cost.getCount()) return offer;
        }
        return null;
    }

    /** Pungut lemparan pemain, jual ke villager, lalu antar emeraldnya. */
    private void trade(ServerPlayer player) {
        ServerLevel level = level();
        walker.canDig = false;
        ItemEntity drop = thrown(player, item -> true);
        if (drop != null) {
            if (body.distanceTo(drop) > 1.8) {
                walker.go(body, drop.blockPosition(), 1);
            } else {
                bag.merge(drop.getItem().getItem(), drop.getItem().getCount(), Integer::sum);
                drop.discard();
                body.swing(InteractionHand.MAIN_HAND);
            }
            return;
        }
        Mob seller = null;
        for (Mob mob : level.getEntitiesOfClass(Mob.class, body.getBoundingBox().inflate(32, 8, 32),
                m -> !unreachable.contains(m.blockPosition()) && deal(m) != null))
            if (seller == null || mob.distanceTo(body) < seller.distanceTo(body)) seller = mob;
        if (seller == null) {
            trading = false;
            if (sold) {
                delivering = true;
                deliverItem = Items.EMERALD;
                say(player, "Udah kejual semua, ini aku anterin emeraldnya~");
            } else {
                say(player, "Belum ada villager yang mau beli, sayang. Cari fisherman, atau fletcher level Journeyman, "
                        + "dan string-nya harus cukup buat satu kali trade. Barangnya aku simpen dulu ya.");
            }
            return;
        }
        if (body.distanceTo(seller) > 2.5) {
            if (walker.go(body, seller.blockPosition(), 2) == Walker.Result.STUCK) unreachable.add(seller.blockPosition());
            return;
        }
        walker.reset();
        Walker.look(body, seller.getEyePosition());
        if (++workTicks % 20 != 0) return;
        MerchantOffer offer = deal(seller);
        ItemStack cost = offer.getCostA();
        bag.merge(cost.getItem(), -cost.getCount(), Integer::sum);
        bag.merge(Items.EMERALD, offer.getResult().getCount(), Integer::sum);
        ((Merchant) seller).notifyTrade(offer);
        sold = true;
        body.swing(InteractionHand.MAIN_HAND);
        level.playSound(null, seller.blockPosition(), SoundEvents.VILLAGER_YES, SoundSource.NEUTRAL, 1.0f, 1.0f);
    }

    private void startTrade(ServerPlayer player) {
        stopWork();
        base = null;
        trading = true;
        sold = false;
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

    private static String mobLabel(String id) {
        return Map.of("cow", "sapi", "pig", "babi", "sheep", "domba", "chicken", "ayam", "spider", "laba-laba",
                "skeleton", "skeleton", "monster", "monster").getOrDefault(id, id.replace('_', ' '));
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
                pause(player, "Nggak ada " + mobLabel(name) + " di sekitar.");
                return false;
            }
        }
        if (body.distanceTo(prey) > 2.8) {
            if (walker.go(body, prey.blockPosition(), 2) == Walker.Result.STUCK) {
                pause(player, "Duh, aku nggak bisa nyamperin " + mobLabel(name) + ".");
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
        animate();
        rename();
    }

    // potongan 3D: blok, x, y (dari puncak kepala), z, lebar, tinggi, panjang, goyangan
    private void run(String command) {
        ServerLevel level = level();
        MinecraftServer server = level.getServer();
        server.getCommands().performPrefixedCommand(
                server.createCommandSourceStack().withLevel(level).withSuppressedOutput(), command);
    }

    private void face(String mood) {
        ((MeiEntity) body).setMood(mood.equals("_blink") ? 1 : mood.equals("_happy") ? 2 : 0);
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
            say(player, "Ih, kasur baru buat aku? Makasih~");
        }
        placedNear = null;
    }

    /** Klik kanan sambil pegang armor atau tameng. false = bukan barang yang bisa dipakai. */
    public boolean equipGear(ServerPlayer player, ItemStack held) {
        // dikasih bibit: masuk tas buat ditanam
        if (held.is(Items.WHEAT_SEEDS) || held.is(Items.CARROT) || held.is(Items.POTATO) || held.is(Items.BEETROOT_SEEDS)) {
            bag.merge(held.getItem(), held.getCount(), Integer::sum);
            held.setCount(0);
            say(player, "Bibitnya aku simpen ya, ntar aku tanam.");
            return true;
        }
        var equippable = held.get(DataComponents.EQUIPPABLE);
        EquipmentSlot slot = held.is(Items.SHIELD) ? EquipmentSlot.OFFHAND
                : equippable == null ? null : equippable.slot();
        if (slot == null || !Gear.SLOTS.contains(slot)) return false;
        ItemStack old = body.getItemBySlot(slot).copy();
        body.setItemSlot(slot, held.split(1));
        if (!old.isEmpty() && !Gear.isHat(old) && !player.getInventory().add(old)) player.drop(old, false);
        Gear.save(gearKey, level(), body);
        face("_happy");
        petAge = age;
        say(player, "Buat aku? Ihh makasih, sayang!");
        return true;
    }

    private void returnGear(ServerPlayer player) {
        boolean any = false;
        for (EquipmentSlot slot : Gear.SLOTS) {
            ItemStack stack = body.getItemBySlot(slot).copy();
            if (stack.isEmpty() || Gear.isHat(stack)) continue;
            any = true;
            body.setItemSlot(slot, ItemStack.EMPTY);
            if (!player.getInventory().add(stack)) player.drop(stack, false);
        }
        Gear.save(gearKey, level(), body);
        if (!sleeping) wearHat(level());
        say(player, any ? "Nih, aku balikin ya." : "Lah, aku lagi nggak pakai apa-apa.");
    }

    private void claimBed(ServerPlayer player) {
        ServerLevel level = (ServerLevel) player.level();
        BlockPos found = Resources.nearest(level, player.blockPosition(),
                s -> s.getBlock() instanceof BedBlock, Set.of());
        if (found == null || found.distSqr(player.blockPosition()) > 36) {
            say(player, "Deketin kasurnya dulu dong.");
            return;
        }
        BlockState state = level.getBlockState(found);
        bed = state.getValue(BedBlock.PART) == BedPart.HEAD ? found : found.relative(state.getValue(BedBlock.FACING));
        Homes.set(homeKey, bed);
        stayUp = false;
        say(player, "Ini kasurku? Asik, ntar malem aku tidur sini.");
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
        takeOffHat(); // topi dilepas saat tidur
        body.startSleeping(bed); // cara tidur yang sama dengan pemain dan villager
    }

    /** Nama diganti lewat menu = langsung berubah di atas kepala. */
    private void rename() {
        if (body != null && !Look.get().name.equals(body.getName().getString()))
            body.setCustomName(Component.literal(Look.get().name));
    }

    private void wake() {
        sleeping = false;
        body.stopSleeping(); // game otomatis berdiriin di samping kasur
        body.setPose(Pose.STANDING);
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
        say(player, "Ehehe... lagi dong~");
    }

    private void wearHat(ServerLevel level) {
        if (body.getItemBySlot(EquipmentSlot.HEAD).isEmpty()) body.setItemSlot(EquipmentSlot.HEAD, Gear.hat());
    }

    private void takeOffHat() {
        if (Gear.isHat(body.getItemBySlot(EquipmentSlot.HEAD))) body.setItemSlot(EquipmentSlot.HEAD, ItemStack.EMPTY);
    }

    private void animate() {
        if (body == null || body.isRemoved()) return;
        age++;
        // ekspresi: senyum setelah dielus, sesekali berkedip
        if (sleeping) {
            face("_blink");
            return;
        }
        face(age - petAge < 60 ? "_happy" : age % 70 < 3 ? "_blink" : "");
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
            "Sayang, udah makan belum?", "Lagi mikirin apa sih? Cerita dong.", "Seneng deh bisa nemenin kamu.",
            "Jangan lupa minum ya, sayang.", "Enaknya rumah kita ditambahin apa lagi, ya?",
            "Eh, di sini bagus banget tau.", "Kalau capek, rebahan dulu aja gapapa."};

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
            say(player, "Sayang, cari " + idea[0] + " bareng yuk? Jawab '" + Look.get().name + " ayo' ya.");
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
            say(player, "Yaudah, lain kali aja~");
            return true;
        }
        if (!t.matches(".*\\b(ayo|ayok|yuk|gas|oke|ok|boleh|iya)\\b.*")) return false;
        String what = invite;
        invite = null;
        say(player, "Asiik, gas bareng!");
        act(player, new Brain.Reply("", "craft", what + " 32"));
        return true;
    }

    /** Dipukul atau diejek: dia kesel lalu membalas pelan. */
    public void annoy(ServerPlayer player) {
        if (sleeping) { say(player, "Hmm... apa sih, ngantuk tau."); return; }
        if (angry > 0) return;
        angry = 120;
        say(player, "Ih, nyebelin banget! Sini kamu!");
    }

    private boolean sulk(ServerPlayer player) {
        if (angry <= 0 || body.level() != player.level()) return false;
        angry--;
        if (body.distanceTo(player) > 2.5) {
            walker.pace = 0.28;
            walker.go(body, player.blockPosition(), 2);
            return true;
        }
        Walker.look(body, player.getEyePosition());
        body.swing(InteractionHand.MAIN_HAND);
        if (player.getHealth() > 4) // cuma jitakan, tidak pernah mematikan
            player.hurtServer(level(), level().damageSources().mobAttack(body), 2.0f);
        say(player, "Rasain, wlee! Udah, nggak ngambek lagi.");
        angry = 0;
        return true;
    }

    private void updatePose(ServerPlayer player) {
        // jongkok kalau disuruh, atau ikut-ikutan saat pemain jongkok di dekatnya
        boolean wants = crouchOrder || (player.isShiftKeyDown() && body.distanceTo(player) < 5);
        if (wants == crouching) return;
        crouching = wants;
        body.setPose(wants ? Pose.CROUCHING : Pose.STANDING);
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
                say(player, "Nggak ada air di sini, sayang.");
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
            say(player, "Dapet " + Planner.label(catched.getItem()) + "!");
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
        walker.pace = crouching ? 0.08 : runOrder || far ? 0.28 : 0.21;
        if (sulk(player)) return;
        spoil(server, player);
        if (engage()) return;
        walker.canDig = true;

        // pemain melempar string di dekatnya = tolong jualin
        if (!paused && !trading && !delivering && wanted == null && !building && hunting == null
                && server.getTickCount() % 10 == 0 && thrown(player, item -> item.is(Items.STRING)) != null) {
            startTrade(player);
            say(player, "Siap, string-nya aku jualin ke villager ya~");
        }
        if (!paused && trading) {
            trade(player);
            return;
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
                say(player, "Satu " + mobLabel(hunting) + " tumbang.");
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
                    say(player, "Jadi deh! Gimana, bagus nggak?");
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
            // mulai jalan kalau agak jauh, berhenti santai kalau sudah dekat
            double distance = body.distanceTo(player);
            double height = Math.abs(player.getY() - body.getY()); // pemain naik tangga juga disusul
            if (distance > 4.5 || height > 2.5) following = true;
            if (distance < 2.5 && height < 1.5) following = false;
            if (following && walker.go(body, player.blockPosition(), 2) == Walker.Result.MOVING) return;
            following = false;
        }
        // kadang celingukan, tidak terus menatap
        if (glance == null && random.nextInt(140) == 0) {
            glance = body.getEyePosition().add(random.nextInt(9) - 4, random.nextInt(3) - 1, random.nextInt(9) - 4);
            glanceUntil = age + 30 + random.nextInt(40);
        }
        if (glance != null && age > glanceUntil) glance = null;
        Walker.look(body, glance != null ? glance : player.getEyePosition());
    }
}
