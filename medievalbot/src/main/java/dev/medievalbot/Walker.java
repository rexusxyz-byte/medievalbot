package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/** Pencari jalan sendiri: jalan, naik, turun, dan menggali blok alami. Tidak pernah teleport. */
public class Walker {
    public enum Result { ARRIVED, MOVING, STUCK }

    private record Node(BlockPos pos, double cost, double total) {}

    private List<BlockPos> path = new ArrayList<>();
    private BlockPos goal;
    private int index;
    private int digTicks;
    private int age;

    public double pace = 0.2;      // blok per tick: jalan 0.2, lari 0.32
    public boolean canDig = true; // dimatikan saat jaga base supaya base tidak rusak

    private double vx, vz, vy;     // momentum, supaya tidak gerak seperti bidak
    public long movedTick = -1;

    public void reset() {
        vx = 0;
        vz = 0;
        vy = 0;
        path = new ArrayList<>();
        goal = null;
    }

    static boolean natural(BlockState s) {
        return s.is(BlockTags.DIRT) || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.LEAVES)
                || s.is(BlockTags.COAL_ORES) || s.is(BlockTags.IRON_ORES) || s.is(BlockTags.COPPER_ORES)
                || s.is(Blocks.SAND) || s.is(Blocks.GRAVEL) || s.is(Blocks.SANDSTONE) || s.is(Blocks.SNOW);
    }

    private BlockPos openedDoor;

    private static boolean door(BlockState s) {
        return s.is(BlockTags.WOODEN_DOORS) || s.getBlock() instanceof FenceGateBlock; // pintu kayu & pintu pagar
    }

    private static void swingDoor(ServerLevel level, BlockPos pos, boolean open) {
        BlockState s = level.getBlockState(pos);
        if (s.getBlock() instanceof DoorBlock doorBlock && s.is(BlockTags.WOODEN_DOORS)) {
            if (s.getValue(DoorBlock.OPEN) != open) doorBlock.setOpen(null, level, s, pos, open);
        } else if (s.getBlock() instanceof FenceGateBlock && s.getValue(FenceGateBlock.OPEN) != open) {
            level.setBlock(pos, s.setValue(FenceGateBlock.OPEN, open), 10);
            level.playSound(null, pos, open ? SoundEvents.FENCE_GATE_OPEN : SoundEvents.FENCE_GATE_CLOSE,
                    SoundSource.BLOCKS, 1.0f, 1.0f);
        }
    }

    private static boolean open(ServerLevel level, BlockPos pos) {
        if (door(level.getBlockState(pos))) return true; // pintu kayu bisa dibuka
        return level.getBlockState(pos).getCollisionShape(level, pos).isEmpty()
                && !level.getFluidState(pos).is(FluidTags.LAVA);
    }

    /** Berapa blok harus digali supaya posisi ini bisa dilewati; -1 = tidak bisa. */
    private static int digCost(ServerLevel level, BlockPos pos) {
        if (open(level, pos)) return 0;
        if (!natural(level.getBlockState(pos))) return -1;
        for (Direction d : Direction.values())
            if (!level.getFluidState(pos.relative(d)).isEmpty()) return -1;
        return 1;
    }

    private static boolean floor(ServerLevel level, BlockPos feet) {
        BlockState below = level.getBlockState(feet.below());
        // jangan memanjat pagar atau tembok
        if (below.is(BlockTags.FENCES) || below.is(BlockTags.WALLS) || below.getBlock() instanceof FenceGateBlock)
            return false;
        return !open(level, feet.below()) || level.getFluidState(feet).is(FluidTags.WATER);
    }

    private List<BlockPos> search(ServerLevel level, BlockPos start, BlockPos target, double reach) {
        PriorityQueue<Node> open = new PriorityQueue<>((a, b) -> Double.compare(a.total(), b.total()));
        Map<BlockPos, BlockPos> from = new HashMap<>();
        Map<BlockPos, Double> best = new HashMap<>();
        open.add(new Node(start, 0, 0));
        best.put(start, 0.0);
        BlockPos closest = start;
        for (int visited = 0; !open.isEmpty() && visited < 5000; visited++) {
            Node node = open.poll();
            BlockPos p = node.pos();
            if (p.distSqr(target) < closest.distSqr(target)) closest = p;
            if (p.distSqr(target) <= reach * reach) { closest = p; break; }
            for (Direction d : Direction.Plane.HORIZONTAL) { // serong, tanpa memotong sudut
                BlockPos side = p.relative(d), other = p.relative(d.getClockWise());
                BlockPos corner = side.relative(d.getClockWise());
                if (!level.isLoaded(corner) || !walkable(level, side) || !walkable(level, other)
                        || !walkable(level, corner)) continue;
                double cost = node.cost() + 1.41;
                if (cost < best.getOrDefault(corner, Double.MAX_VALUE)) {
                    best.put(corner, cost);
                    from.put(corner, p);
                    open.add(new Node(corner, cost, cost + Math.sqrt(corner.distSqr(target))));
                }
            }
            for (Direction d : Direction.Plane.HORIZONTAL) {
                for (int dy = 1; dy >= -3; dy--) {
                    BlockPos next = p.relative(d).above(dy);
                    if (!level.isLoaded(next) || !floor(level, next)) continue;
                    int feet = digCost(level, next), head = digCost(level, next.above());
                    if (feet < 0 || head < 0 || (!canDig && feet + head > 0)) continue;
                    int extra = 0;
                    if (dy == 1) extra = digCost(level, p.above(2));
                    boolean clear = true; // saat turun, ruang di atas tujuan harus kosong
                    if (dy == -1) extra = digCost(level, next.above(2)); // gali tangga turun
                    else for (int y = 2; y <= 1 - dy; y++) clear &= open(level, next.above(y));
                    if (extra < 0 || !clear || (!canDig && extra > 0)) continue;
                    double cost = node.cost() + 1 + Math.abs(dy) * 0.5 + (feet + head + extra) * 4;
                    if (cost < best.getOrDefault(next, Double.MAX_VALUE)) {
                        best.put(next, cost);
                        from.put(next, p);
                        open.add(new Node(next, cost, cost + Math.sqrt(next.distSqr(target))));
                    }
                }
            }
        }
        List<BlockPos> result = new ArrayList<>();
        for (BlockPos p = closest; p != null && !p.equals(start); p = from.get(p)) result.add(p);
        Collections.reverse(result);
        return result;
    }

    public Result go(LivingEntity body, BlockPos target, double reach) {
        ServerLevel level = (ServerLevel) body.level();
        if (body.blockPosition().distSqr(target) <= reach * reach) {
            reset();
            return Result.ARRIVED;
        }
        boolean stale = goal == null || goal.distSqr(target) > 4 || index >= path.size() || ++age > 60;
        if (stale) {
            path = search(level, body.blockPosition(), target, reach);
            goal = target;
            index = 0;
            age = 0;
            if (path.isEmpty()) return Result.STUCK;
        }
        BlockPos next = path.get(index);

        // buka pintu di depan, tutup lagi setelah lewat
        if (openedDoor != null && openedDoor.distSqr(body.blockPosition()) > 3) {
            swingDoor(level, openedDoor, false);
            openedDoor = null;
        }
        if (door(level.getBlockState(next))) {
            swingDoor(level, next, true);
            openedDoor = next;
        }

        // gali dulu kalau ada yang menghalangi
        for (BlockPos p : new BlockPos[]{
                next.getY() < body.blockPosition().getY() ? next.above(2) : next, next.above(), next,
                next.getY() > body.blockPosition().getY() ? body.blockPosition().above(2) : next}) {
            if (open(level, p)) continue;
            if (!canDig || !natural(level.getBlockState(p))) { reset(); return Result.MOVING; }
            look(body, Vec3.atCenterOf(p));
            if (++digTicks % 6 == 0) body.swing(InteractionHand.MAIN_HAND);
            if (digTicks >= 25) {
                level.destroyBlock(p, false);
                digTicks = 0;
            }
            return Result.MOVING;
        }

        // potong belokan: tuju titik terjauh yang jalurnya lurus dan rata
        for (int j = Math.min(path.size() - 1, index + 5); j > index; j--) {
            if (straight(level, body.position(), path.get(j))) {
                index = j;
                next = path.get(j);
                break;
            }
        }
        step(level, body, next);
        return Result.MOVING;
    }

    private static boolean walkable(ServerLevel level, BlockPos pos) {
        return !door(level.getBlockState(pos)) && open(level, pos) && open(level, pos.above()) && floor(level, pos);
    }

    private static boolean straight(ServerLevel level, Vec3 from, BlockPos to) {
        if (Math.abs(from.y - to.getY()) > 0.2) return false;
        double dx = to.getX() + 0.5 - from.x, dz = to.getZ() + 0.5 - from.z;
        double length = Math.sqrt(dx * dx + dz * dz);
        if (length < 0.1) return true;
        double sideX = -dz / length * 0.3, sideZ = dx / length * 0.3; // selebar badan
        for (double t = 0.25; t <= length; t += 0.25)
            for (int side = -1; side <= 1; side++)
                if (!walkable(level, BlockPos.containing(from.x + dx * t / length + sideX * side, to.getY(),
                        from.z + dz * t / length + sideZ * side))) return false;
        return true;
    }

    /** Tinggi pijakan di suatu titik (slab, farmland, dan tangga ikut dihitung). */
    private static double ground(ServerLevel level, double x, double y, double z) {
        BlockPos pos = BlockPos.containing(x, y + 1.2, z);
        for (int i = 0; i < 6; i++, pos = pos.below()) {
            BlockState s = level.getBlockState(pos);
            if (door(s)) continue;
            var shape = s.getCollisionShape(level, pos);
            if (shape.isEmpty()) continue;
            double top = pos.getY() + shape.max(Direction.Axis.Y);
            if (top <= y + 1.3) return top;
        }
        return y - 1;
    }

    /** Satu tick gerakan ala pemain: akselerasi, lompat, jatuh, dan belok pelan. */
    private void step(ServerLevel level, LivingEntity body, BlockPos next) {
        movedTick = level.getGameTime();
        double dx = next.getX() + 0.5 - body.getX();
        double dz = next.getZ() + 0.5 - body.getZ();
        double flat = Math.sqrt(dx * dx + dz * dz);
        boolean last = index >= path.size() - 1;
        double speed = last ? Math.min(pace, 0.06 + flat * 0.25) : pace; // melambat saat mau sampai
        double wantX = flat > 0.01 ? dx / flat * Math.min(speed, flat) : 0;
        double wantZ = flat > 0.01 ? dz / flat * Math.min(speed, flat) : 0;
        vx += (wantX - vx) * 0.4;
        vz += (wantZ - vz) * 0.4;
        double x = body.getX() + vx, z = body.getZ() + vz, y = body.getY();
        // momentum tidak boleh membawa masuk ke tembok
        if (!open(level, BlockPos.containing(x, next.getY() + 0.1, z))) {
            vx = wantX;
            vz = wantZ;
            x = body.getX() + vx;
            z = body.getZ() + vz;
        }
        if (level.getFluidState(body.blockPosition()).is(FluidTags.WATER)) {
            y += Math.max(-0.1, Math.min(0.1, next.getY() + 0.1 - y));
            vy = 0;
        } else {
            double floor = ground(level, x, y, z);
            boolean standing = y <= ground(level, body.getX(), y, body.getZ()) + 0.05;
            if (floor > y + 0.6) { // naik satu blok: lompat dulu, baru maju
                if (standing) vy = 0.42;
                x = body.getX();
                z = body.getZ();
                floor = ground(level, x, y, z);
            }
            if (vy > 0 || y > floor + 0.001) {
                y += vy;
                vy = (vy - 0.08) * 0.98;
                if (y <= floor && vy <= 0) {
                    y = floor;
                    vy = 0;
                }
            } else {
                y = floor;
                vy = 0;
            }
        }
        if (flat > 0.15) turn(body, (float) Math.toDegrees(Math.atan2(-dx, dz)), 4, 22);
        body.snapTo(x, y, z, body.getYRot(), body.getXRot()); // langkah kecil tiap tick
        double left = Math.hypot(next.getX() + 0.5 - x, next.getZ() + 0.5 - z);
        if (left < (last ? 0.2 : 0.45) && Math.abs(next.getY() - y) < 0.6) index++;
    }

    private static float approach(float from, float to, float max) {
        float diff = ((to - from) % 360 + 540) % 360 - 180;
        return from + Math.max(-max, Math.min(max, diff));
    }

    /** Putar pelan-pelan: kepala lebih dulu, badan menyusul. */
    private static void turn(LivingEntity body, float yaw, float pitch, float max) {
        float head = approach(body.getYHeadRot(), yaw, max + 10);
        float chest = approach(body.getYRot(), yaw, max);
        body.setYRot(chest);
        body.setYBodyRot(chest);
        body.setYHeadRot(head);
        body.setXRot(approach(body.getXRot(), pitch, max));
    }

    static void look(LivingEntity body, Vec3 target) {
        double dx = target.x - body.getX(), dz = target.z - body.getZ();
        double dy = target.y - body.getEyeY();
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        turn(body, yaw, pitch, 20);
    }
}
