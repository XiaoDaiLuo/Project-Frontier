package dev.frontier.industry;

import java.util.List;
import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Package-private production details shared with the M4 admission check. */
public final class RemoteIndustry {
    private RemoteIndustry() {}

    public static List<BlockPos> freight(BlockPos base, BlockState state) {
        return IntStream.range(0, 12).mapToObj(i -> FreightContainer.at(base, state, i)).toList();
    }

    public static boolean storage(BlockEntity be) {
        return be instanceof IndustrialCrate.Storage || be instanceof FreightInventory;
    }

    public static int travel(BlockEntity be, long tick) {
        if (!(be instanceof LineEntity line)) throw new IllegalArgumentException("输送格缺失");
        return line.remaining(tick);
    }
}
