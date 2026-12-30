package dev.frontier.sky;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;

/** Presence in the actual client chunk cache, without tickets or synchronous loads.
 * In 1.21.1 ClientLevel.hasChunk always returns true, even outside the sent area. */
public final class ClientChunks {
    private ClientChunks() {}

    public static boolean loaded(Level world, BlockPos pos) {
        return world.isClientSide
            ? world.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null
            : world.hasChunkAt(pos);
    }
}
