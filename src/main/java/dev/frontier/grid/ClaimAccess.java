package dev.frontier.grid;

import dev.frontier.sky.ClientChunks;
import com.mojang.logging.LogUtils;
import dev.ftb.mods.ftbchunks.api.FTBChunksAPI;
import dev.ftb.mods.ftbchunks.api.Protection;
import dev.ftb.mods.ftblibrary.math.ChunkDimPos;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import org.jetbrains.annotations.Nullable;
import net.minecraft.world.entity.player.Player;
import net.neoforged.fml.ModList;

/**
 * Also check secondary positions affected by a click, including remote wire ends,
 * building tools and the footprint of a multi-block. Never trigger a chunk load.
 * A successful client check only allows a preview. The server makes the decision.
 */
public final class ClaimAccess {
    private static final boolean HAS_CHUNKS = ModList.get().isLoaded("ftbchunks");
    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private ClaimAccess() {}

    public static boolean canEdit(Player player, BlockPos pos) {
        if (player == null || player.isSpectator() || !player.mayBuild()) return false;
        var level = player.level();
        if (level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)
            || !ClientChunks.loaded(level,pos) || !level.mayInteract(player, pos)) return false;
        if (level.isClientSide || !HAS_CHUNKS) return true;
        try {
            return player instanceof ServerPlayer sp && Chunks.canEdit(sp, pos);
        } catch (LinkageError | RuntimeException error) {
            return denied(error);
        }
    }

    static boolean sameChunk(BlockPos a, BlockPos b) {
        return (((a.getX() ^ b.getX()) | (a.getZ() ^ b.getZ())) >> 4) == 0;
    }

    /** Compute the position without looking up (or loading) the other half. */
    @Nullable public static BlockPos chestHalf(BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof ChestBlock)
                || state.getValue(ChestBlock.TYPE) == ChestType.SINGLE) return null;
        return pos.relative(ChestBlock.getConnectedDirection(state));
    }

    @Nullable public static BlockPos remoteChestHalf(BlockPos pos, BlockState state) {
        BlockPos other = chestHalf(pos, state);
        return other == null || sameChunk(pos, other) ? null : other;
    }

    /** Automatic cross-boundary transfers require a single owning team,
     * or wilderness at both ends. No chunk access or stale ownership cache. */
    public static boolean sameClaim(ServerLevel level, BlockPos a, BlockPos b) {
        if (!HAS_CHUNKS || sameChunk(a, b)) return true;
        try {
            return Chunks.sameOwner(level, a, b);
        } catch (LinkageError | RuntimeException error) {
            return denied(error);
        }
    }

    private static boolean denied(Throwable error) {
        if (WARNED.compareAndSet(false, true)) {
            LogUtils.getLogger().error("Cannot verify FTB Chunks permission. Refusing Frontier changes to protect claims.", error);
        }
        return false;
    }

    /** Link FTB classes only if present. The manager is world-specific and
     * may change every time a single-player save is opened. */
    private static final class Chunks {
        static boolean canEdit(ServerPlayer player, BlockPos pos) {
            var api = FTBChunksAPI.api();
            return api.isManagerLoaded() && !api.getManager().shouldPreventInteraction(
                player, InteractionHand.MAIN_HAND, pos, Protection.EDIT_BLOCK, null);
        }

        static boolean sameOwner(ServerLevel level, BlockPos a, BlockPos b) {
            var api = FTBChunksAPI.api();
            if (!api.isManagerLoaded()) return false;
            var manager = api.getManager();
            var first = manager.getChunk(new ChunkDimPos(level, a));
            var second = manager.getChunk(new ChunkDimPos(level, b));
            if (first == null || second == null) return first == second;
            return Objects.equals(first.getTeamData().getTeam().getId(), second.getTeamData().getTeam().getId());
        }
    }
}
