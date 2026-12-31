package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.Map;
import java.util.List;

/** Menyusun bangunan medieval, lalu memasangnya sedikit demi sedikit. */
public class Builder {
    public static final List<String> TYPES = List.of("rumah", "menara", "sumur", "tembok", "pasar");

    private record Step(BlockPos pos, BlockState state) {}

    private final Deque<Step> queue = new ArrayDeque<>();
    private final List<Step> undo = new ArrayList<>();
    private ServerLevel level;
    private BlockPos origin;
    private Direction forward;

    public boolean busy() { return !queue.isEmpty(); }

    /** Bahan untuk bangunan di antrean, dalam unit. Disederhanakan dari resep asli. */
    public Map<Resource, Integer> cost() {
        Map<Resource, Integer> cost = new EnumMap<>(Resource.class);
        for (Step step : queue) {
            BlockState s = step.state();
            if (s.is(Blocks.WATER)) continue;
            Resource r = s.is(Blocks.GLASS_PANE) ? Resource.PASIR
                    : s.is(Blocks.COBBLESTONE) || s.is(Blocks.STONE_BRICKS) || s.is(Blocks.COBBLESTONE_WALL)
                    || s.is(Blocks.LANTERN) || s.is(Blocks.BRICKS) || s.is(Blocks.WHITE_TERRACOTTA)
                    || s.is(Blocks.STONE_BRICK_STAIRS) ? Resource.BATU
                    : Resource.KAYU;
            cost.merge(r, 1, Integer::sum);
        }
        return cost;
    }

    public void stop() { queue.clear(); }

    /** x = ke kanan, y = ke atas, z = menjauh dari pemain. */
    private BlockPos at(int x, int y, int z) {
        return origin.relative(forward.getClockWise(), x).above(y).relative(forward, z);
    }

    private void put(int x, int y, int z, BlockState state) {
        queue.add(new Step(at(x, y, z), state));
    }

    private void put(int x, int y, int z, Block block) { put(x, y, z, block.defaultBlockState()); }

    private void fill(int x1, int y1, int z1, int x2, int y2, int z2, Block block) {
        for (int y = y1; y <= y2; y++)
            for (int x = x1; x <= x2; x++)
                for (int z = z1; z <= z2; z++) put(x, y, z, block);
    }

    public boolean start(String type, ServerLevel level, BlockPos origin, Direction forward) {
        if (!TYPES.contains(type)) return false;
        this.level = level;
        this.origin = origin;
        this.forward = forward;
        queue.clear();
        undo.clear();
        switch (type) {
            case "rumah" -> house();
            case "menara" -> tower();
            case "sumur" -> well();
            case "tembok" -> wall();
            case "pasar" -> stall();
        }
        return true;
    }

    private BlockState stairs(Block block, Direction facing) {
        return block.defaultBlockState().setValue(StairBlock.FACING, facing);
    }

    private BlockState log(Block block, Direction.Axis axis) {
        return block.defaultBlockState().setValue(BlockStateProperties.AXIS, axis);
    }

    /** Rumah rangka kayu: pondasi batu, dinding putih, balok gelap, atap curam, cerobong. */
    private void house() {
        Direction right = forward.getClockWise();
        fill(-4, -1, 0, 4, -1, 8, Blocks.COBBLESTONE);
        for (int y = 0; y <= 4; y++)
            for (int x = -4; x <= 4; x++)
                for (int z = 0; z <= 8; z++) {
                    boolean sideX = Math.abs(x) == 4, sideZ = z == 0 || z == 8;
                    if (!sideX && !sideZ) continue;
                    if (x == 0 && z == 0 && (y == 1 || y == 2)) continue; // pintu
                    boolean post = (sideX && (sideZ || z == 4)) || (sideZ && Math.abs(x) == 1);
                    boolean window = y == 2 && ((sideZ && Math.abs(x) == 2) || (sideX && (z == 2 || z == 6)));
                    if (y == 0) put(x, y, z, Blocks.STONE_BRICKS);
                    else if (post) put(x, y, z, log(Blocks.DARK_OAK_LOG, Direction.Axis.Y));
                    else if (y == 4) put(x, y, z, log(Blocks.STRIPPED_SPRUCE_LOG,
                            sideZ ? right.getAxis() : forward.getAxis()));
                    else put(x, y, z, window ? Blocks.GLASS_PANE : Blocks.WHITE_TERRACOTTA);
                }
        fill(-3, 0, 1, 3, 0, 7, Blocks.SPRUCE_PLANKS);
        BlockState door = Blocks.SPRUCE_DOOR.defaultBlockState().setValue(DoorBlock.FACING, forward);
        put(0, 1, 0, door);
        put(0, 2, 0, door.setValue(BlockStateProperties.DOUBLE_BLOCK_HALF, DoubleBlockHalf.UPPER));
        put(0, 0, -1, stairs(Blocks.STONE_BRICK_STAIRS, forward));
        // cerobong dipasang dulu supaya tidak tertutup atap
        for (int y = 1; y <= 10; y++) put(3, y, 6, Blocks.BRICKS);
        // atap pelana, menjorok satu blok
        for (int i = 0; i <= 4; i++) {
            for (int z = -1; z <= 9; z++) {
                Block roof = z == -1 || z == 9 ? Blocks.SPRUCE_STAIRS : Blocks.DARK_OAK_STAIRS;
                put(-5 + i, 4 + i, z, stairs(roof, right));
                put(5 - i, 4 + i, z, stairs(roof, right.getOpposite()));
            }
            for (int x = -4 + i; x <= 4 - i && i > 0; x++)
                for (int z : new int[]{0, 8}) {
                    if (x == 0) put(x, 4 + i, z, i == 2 ? Blocks.GLASS_PANE.defaultBlockState()
                            : log(Blocks.DARK_OAK_LOG, Direction.Axis.Y));
                    else put(x, 4 + i, z, Blocks.WHITE_TERRACOTTA);
                }
        }
        for (int z = -1; z <= 9; z++) put(0, 9, z, Blocks.DARK_OAK_SLAB);
        for (int x : new int[]{-1, 1}) put(x, 2, -1, Blocks.LANTERN.defaultBlockState());
        for (int x : new int[]{-1, 1}) put(x, 1, -1, Blocks.SPRUCE_FENCE);
        for (int x : new int[]{-1, 1}) put(x, 0, -1, Blocks.STONE_BRICKS);
        put(-3, 1, 7, Blocks.BARREL);
        put(-3, 1, 6, Blocks.CRAFTING_TABLE);
        put(3, 1, 1, Blocks.LANTERN);
    }

    private void tower() {
        fill(-2, -1, 0, 2, -1, 4, Blocks.STONE_BRICKS);
        for (int y = 0; y <= 9; y++)
            for (int x = -2; x <= 2; x++)
                for (int z = 0; z <= 4; z++) {
                    boolean sideX = Math.abs(x) == 2, sideZ = z == 0 || z == 4;
                    if ((!sideX && !sideZ) || (sideX && sideZ)) continue;
                    if (x == 0 && z == 0 && y < 2) continue;
                    boolean slit = (y == 4 || y == 7) && (x == 0 || z == 2);
                    if (slit) continue;
                    put(x, y, z, y < 3 ? Blocks.COBBLESTONE : Blocks.STONE_BRICKS);
                }
        fill(-2, 10, 0, 2, 10, 4, Blocks.SPRUCE_PLANKS);
        for (int x = -2; x <= 2; x++)
            for (int z = 0; z <= 4; z++)
                if (Math.abs(x) == 2 || z == 0 || z == 4)
                    put(x, 11, z, (x + z) % 2 == 0 ? Blocks.STONE_BRICKS : Blocks.COBBLESTONE_WALL);
        put(0, 11, 2, Blocks.LANTERN);
        put(0, 0, 2, Blocks.LANTERN);
    }

    private void well() {
        fill(-1, -1, 0, 1, -1, 2, Blocks.STONE_BRICKS);
        for (int x = -1; x <= 1; x++)
            for (int z = 0; z <= 2; z++)
                put(x, 0, z, x == 0 && z == 1 ? Blocks.WATER : Blocks.COBBLESTONE);
        for (int x : new int[]{-1, 1})
            for (int z : new int[]{0, 2}) {
                put(x, 1, z, Blocks.OAK_FENCE);
                put(x, 2, z, Blocks.OAK_FENCE);
            }
        fill(-1, 3, 0, 1, 3, 2, Blocks.DARK_OAK_SLAB);
    }

    private void wall() {
        for (int x = -7; x <= 7; x++) {
            boolean post = Math.abs(x) == 2 || Math.abs(x) == 7;
            for (int y = 0; y <= (post ? 5 : 3); y++) {
                if (Math.abs(x) <= 1 && y < 3) continue; // gerbang
                put(x, y, 0, y == 0 ? Blocks.COBBLESTONE : Blocks.STONE_BRICKS);
            }
            if (post) put(x, 6, 0, Blocks.LANTERN);
            else if (x % 2 == 0) put(x, 4, 0, Blocks.COBBLESTONE_WALL);
        }
    }

    private void stall() {
        for (int x : new int[]{-2, 2})
            for (int z : new int[]{0, 3})
                for (int y = 0; y <= 2; y++) put(x, y, z, Blocks.OAK_FENCE);
        fill(-1, 0, 0, 1, 0, 0, Blocks.SPRUCE_PLANKS);
        put(-1, 0, 2, Blocks.HAY_BLOCK);
        put(1, 0, 2, Blocks.BARREL);
        for (int x = -2; x <= 2; x++)
            for (int z = 0; z <= 3; z++)
                put(x, 3, z, x % 2 == 0 ? Blocks.RED_WOOL : Blocks.WHITE_WOOL);
    }

    /** Pasang beberapa blok. Blok yang sudah ada (selain rumput dsb.) tidak ditimpa. */
    public BlockPos tick(int amount) {
        BlockPos last = null;
        int placed = 0;
        while (placed < amount && !queue.isEmpty()) {
            Step step = queue.poll();
            BlockState old = level.getBlockState(step.pos());
            boolean ground = step.pos().getY() < origin.getY() && (old.is(Blocks.GRASS_BLOCK)
                    || old.is(Blocks.DIRT) || old.is(Blocks.SAND) || old.is(Blocks.STONE));
            if (!old.canBeReplaced() && !ground) continue; // lantai boleh mengganti tanah
            undo.add(new Step(step.pos(), old));
            level.setBlock(step.pos(), step.state(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
            last = step.pos();
            placed++;
        }
        if (queue.isEmpty()) connect();
        return last;
    }

    /** Sambungkan pagar, kaca, dan sudut atap. */
    private void connect() {
        for (Step step : undo) {
            BlockState now = level.getBlockState(step.pos());
            BlockState shaped = Block.updateFromNeighbourShapes(now, level, step.pos());
            if (!shaped.isAir() && shaped != now)
                level.setBlock(step.pos(), shaped, Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    public boolean undo() {
        queue.clear();
        if (undo.isEmpty()) return false;
        for (int i = undo.size() - 1; i >= 0; i--)
            level.setBlock(undo.get(i).pos(), undo.get(i).state(), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        undo.clear();
        return true;
    }
}
