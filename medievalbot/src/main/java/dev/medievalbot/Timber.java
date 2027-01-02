package dev.medievalbot;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Satu pohon utuh: batang yang nyambung ke atas dan samping. */
final class Timber {
    private Timber() {}

    /** Kosong kalau tidak ada daun asli, supaya bangunan dari kayu tidak ikut dirobohkan. */
    static List<BlockPos> tree(ServerLevel level, BlockPos base) {
        var log = level.getBlockState(base).getBlock();
        List<BlockPos> logs = new ArrayList<>();
        Set<BlockPos> seen = new HashSet<>(Set.of(base));
        Deque<BlockPos> queue = new ArrayDeque<>(List.of(base));
        boolean leaves = false;
        while (!queue.isEmpty() && logs.size() < 160) {
            BlockPos pos = queue.poll();
            logs.add(pos);
            for (BlockPos near : BlockPos.betweenClosed(pos.offset(-1, 0, -1), pos.offset(1, 1, 1))) {
                BlockState state = level.getBlockState(near);
                if (state.is(BlockTags.LEAVES) && state.hasProperty(LeavesBlock.PERSISTENT)
                        && !state.getValue(LeavesBlock.PERSISTENT)) leaves = true;
                if (state.is(log) && Math.abs(near.getX() - base.getX()) <= 5
                        && Math.abs(near.getZ() - base.getZ()) <= 5 && !seen.contains(near)) {
                    BlockPos found = near.immutable();
                    seen.add(found);
                    queue.add(found);
                }
            }
        }
        return leaves ? logs : List.of();
    }
}
