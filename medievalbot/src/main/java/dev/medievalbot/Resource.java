package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/** Tiga bahan mentah yang harus dicari bot. */
public enum Resource {
    KAYU(4, Items.OAK_LOG), BATU(1, Items.COBBLESTONE), PASIR(1, Items.SAND);

    public final int unitsPerBlock; // 1 batang kayu = 4 unit
    public final Item item;

    Resource(int unitsPerBlock, Item item) {
        this.unitsPerBlock = unitsPerBlock;
        this.item = item;
    }

    public static Resource byName(String name) {
        for (Resource r : values()) if (r.name().equalsIgnoreCase(name)) return r;
        return null;
    }

    /** Hanya bahan alami. Kayu harus bagian dari pohon (ada daun di atasnya). */
    private boolean matches(ServerLevel level, BlockPos pos, BlockState state) {
        return switch (this) {
            case KAYU -> state.is(BlockTags.LOGS) && hasLeaves(level, pos);
            case BATU -> state.is(Blocks.STONE) || state.is(Blocks.ANDESITE)
                    || state.is(Blocks.DIORITE) || state.is(Blocks.GRANITE);
            case PASIR -> state.is(Blocks.SAND);
        };
    }

    private static boolean hasLeaves(ServerLevel level, BlockPos pos) {
        for (int y = 1; y <= 8; y++)
            for (int x = -1; x <= 1; x++)
                for (int z = -1; z <= 1; z++)
                    if (level.getBlockState(pos.offset(x, y, z)).is(BlockTags.LEAVES)) return true;
        return false;
    }

    public BlockPos findNear(ServerLevel level, BlockPos center) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-24, -8, -24), center.offset(24, 10, 24))) {
            double distance = pos.distSqr(center);
            if (distance < bestDistance && level.isLoaded(pos) && matches(level, pos, level.getBlockState(pos))) {
                best = pos.immutable();
                bestDistance = distance;
            }
        }
        return best;
    }
}
