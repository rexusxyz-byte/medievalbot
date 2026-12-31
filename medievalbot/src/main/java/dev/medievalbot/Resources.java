package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Set;
import java.util.function.Predicate;

/** Mencari blok terdekat. Kayu harus bagian dari pohon supaya rumah pemain aman. */
public final class Resources {
    private Resources() {}

    public static BlockPos nearest(ServerLevel level, BlockPos center, Predicate<BlockState> wanted,
                                   Set<BlockPos> skip) {
        BlockPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-32, -32, -32), center.offset(32, 16, 32))) {
            double distance = pos.distSqr(center);
            if (distance >= bestDistance || !level.isLoaded(pos)) continue;
            BlockState state = level.getBlockState(pos);
            if (!wanted.test(state) || skip.contains(pos)) continue;
            if (state.is(BlockTags.LOGS) && !hasLeaves(level, pos)) continue;
            best = pos.immutable();
            bestDistance = distance;
        }
        return best;
    }

    private static boolean hasLeaves(ServerLevel level, BlockPos pos) {
        for (int y = 1; y <= 8; y++)
            for (int x = -1; x <= 1; x++)
                for (int z = -1; z <= 1; z++)
                    if (level.getBlockState(pos.offset(x, y, z)).is(BlockTags.LEAVES)) return true;
        return false;
    }
}
