package dev.frontier.grid;

import dev.frontier.sky.ClientChunks;
import dev.frontier.core.IndustryLedger;
import com.mojang.logging.LogUtils;
import dev.ftb.mods.ftbchunks.api.FTBChunksAPI;
import dev.ftb.mods.ftbchunks.api.Protection;
import java.util.UUID;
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
            if (!(player instanceof ServerPlayer sp)) return false;
            var state = level.getBlockState(pos);
            // Checking FTB's edit policy for a foreign machine sends a denial and records a failed
            // interaction. Reject it here first, especially when validating an operator-only panel.
            if (net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("frontier")) {
                UUID owner = IndustryLedger.deviceOwner(sp.serverLevel(), pos);
                if (owner != null && !IndustryLedger.member(sp, owner)) return false;
            }
            return Chunks.canEdit(sp, pos);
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

    /** Planning a new line may involve empty cells. Only the builder's own land or wilderness is valid. */
    public static boolean canLink(Player player, BlockPos a, BlockPos b) {
        if (player == null || player.isSpectator()) return false;
        if (!HAS_CHUNKS || player.level().isClientSide) return true;
        if (!(player instanceof ServerPlayer sp)) return false;
        UUID who = IndustryLedger.team(sp);
        if (who == null) return false;
        UUID first = IndustryLedger.deviceOwner(sp.serverLevel(), a);
        UUID second = IndustryLedger.deviceOwner(sp.serverLevel(), b);
        return (first == null || IndustryLedger.same(first, who)) && (second == null || IndustryLedger.same(second, who));
    }

    /** A known device follows its builder across the edge of team land. An anonymous vanilla
     * neighbour can still work in open wilderness but cannot be used to bridge a claim boundary. */
    public static boolean sameClaim(ServerLevel level, BlockPos a, BlockPos b) {
        if (!HAS_CHUNKS) return true;
        try {
            UUID first = IndustryLedger.deviceOwner(level, a);
            UUID second = IndustryLedger.deviceOwner(level, b);
            if (IndustryLedger.UNKNOWN_CLAIM.equals(first) || IndustryLedger.UNKNOWN_CLAIM.equals(second)) return false;
            if (first == null || second == null) return first == second || sameChunk(a,b)
                    || IndustryLedger.claim(level,a) == null && IndustryLedger.claim(level,b) == null;
            return IndustryLedger.same(first, second);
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

    }
}
