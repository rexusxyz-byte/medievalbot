package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.pathfinder.Path;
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

    private Mob walking;
    private boolean manual;        // true = jalur sendiri (perlu menggali atau buka pintu pagar)

    public void reset() {
        if (walking != null) walking.getNavigation().stop();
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

    private static boolean climbable(ServerLevel level, BlockPos pos) {
        return level.getBlockState(pos).is(BlockTags.CLIMBABLE); // tangga, sulur, scaffolding
    }

    private static boolean open(ServerLevel level, BlockPos pos) {
        if (climbable(level, pos)) return true;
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
        return !open(level, feet.below()) || level.getFluidState(feet).is(FluidTags.WATER)
                || climbable(level, feet) || climbable(level, feet.below());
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
            for (int dy = -1; dy <= 1; dy += 2) { // naik turun tangga
                BlockPos next = p.above(dy);
                boolean ladder = climbable(level, next) || dy == 1 && climbable(level, p);
                if (!ladder || !level.isLoaded(next) || !open(level, next) || !open(level, next.above())) continue;
                double cost = node.cost() + 1.2;
                if (cost < best.getOrDefault(next, Double.MAX_VALUE)) {
                    best.put(next, cost);
                    from.put(next, p);
                    open.add(new Node(next, cost, cost + Math.sqrt(next.distSqr(target))));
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

    private static boolean walkable(ServerLevel level, BlockPos pos) {
        return !door(level.getBlockState(pos)) && open(level, pos) && open(level, pos.above()) && floor(level, pos);
    }

    public Result go(LivingEntity entity, BlockPos target, double reach) {
        Mob body = (Mob) entity;
        ServerLevel level = (ServerLevel) body.level();
        walking = body;
        if (body.blockPosition().distSqr(target) <= reach * reach) {
            reset();
            return Result.ARRIVED;
        }
        double speed = Math.sqrt(pace / 0.21); // 1.0 = jalan, sekitar 1.15 = lari
        if (goal == null || goal.distSqr(target) > 2 || ++age > 20
                || !manual && body.getNavigation().isDone() || manual && index >= path.size()) {
            goal = target;
            age = 0;
            index = 0;
            Path route = body.getNavigation().createPath(target, 1);
            manual = route == null || !route.canReach();
            if (!manual) {
                body.getNavigation().moveTo(route, speed);
            } else {
                body.getNavigation().stop();
                path = search(level, body.blockPosition(), target, reach);
                if (path.isEmpty()) return Result.STUCK;
            }
        }
        if (!manual) {
            body.getNavigation().setSpeedModifier(speed);
            return Result.MOVING;
        }
        BlockPos next = path.get(index);
        BlockPos at = body.blockPosition();
        if (next.getX() == at.getX() && next.getZ() == at.getZ()
                && (climbable(level, at) || climbable(level, at.below()) || climbable(level, next))) {
            double rise = next.getY() - body.getY();
            if (rise < 0.05 && rise > -0.2) {
                index++;
            } else { // panjat, sambil tetap di tengah kotak
                body.setDeltaMovement((next.getX() + 0.5 - body.getX()) * 0.2,
                        Math.max(-0.15, Math.min(0.2, rise + 0.08)), (next.getZ() + 0.5 - body.getZ()) * 0.2);
                look(body, new Vec3(next.getX() + 0.5, body.getEyeY() + rise, next.getZ() + 0.5));
            }
            return Result.MOVING;
        }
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
        body.getMoveControl().setWantedPosition(next.getX() + 0.5, next.getY(), next.getZ() + 0.5, speed);
        if (Math.hypot(next.getX() + 0.5 - body.getX(), next.getZ() + 0.5 - body.getZ()) < 0.45
                && Math.abs(next.getY() - body.getY()) < 1) index++;
        return Result.MOVING;
    }

    static void look(LivingEntity body, Vec3 target) {
        if (body instanceof Mob mob) mob.getLookControl().setLookAt(target.x, target.y, target.z, 30, 40);
    }
}
