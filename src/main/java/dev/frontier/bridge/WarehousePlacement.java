package dev.frontier.bridge;

import com.mojang.logging.LogUtils;
import dev.frontier.sky.ClientChunks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.entity.player.UseItemOnBlockEvent;

/** Like CommonHooks.onPlaceItemIntoWorld, but allow the warehouse to veto a
 * placement after the event and before any neighbours are notified. The
 * single-use placement stack never enters the player's inventory. */
public final class WarehousePlacement {
    private static final ThreadLocal<Boolean> PLACING = new ThreadLocal<>();
    private WarehousePlacement() {}

    public static boolean place(ServerPlayer player, int source, UseOnContext ctx,
                                Set<BlockPos> footprint, BooleanSupplier matches) {
        ServerLevel level = player.serverLevel();
        if (source == 0 || PLACING.get() != null || level.captureBlockSnapshots || level.restoringBlockSnapshots
                || !level.capturedBlockSnapshots.isEmpty() || ctx.getLevel() != level || ctx.getPlayer() != player
                || ctx.getItemInHand().getCount()!=1 || !footprint.contains(ctx.getClickedPos())) return false;
        PLACING.set(true);
        try {
            return placeOne(player,source,ctx,footprint,matches,level);
        } finally {
            PLACING.remove();
        }
    }

    private static boolean placeOne(ServerPlayer player, int source, UseOnContext ctx,
                                Set<BlockPos> footprint, BooleanSupplier matches, ServerLevel level) {
        ItemStack stack = ctx.getItemInHand();
        var item = stack.getItem();
        var before = stack.copy();
        var changes = new ArrayList<BlockSnapshot>();
        try (var hold = BuildSupply.reserve(player, item, 1, footprint, source)) {
            if (hold == null) return false;
            var original = new HashMap<BlockPos,BlockState>();
            for (BlockPos pos : footprint) original.put(pos,level.getBlockState(pos));
            if (NeoForge.EVENT_BUS.post(new UseItemOnBlockEvent(ctx,
                    UseItemOnBlockEvent.UsePhase.ITEM_AFTER_BLOCK)).isCanceled()) return false;
            for (var cell : original.entrySet())
                if (!ClientChunks.loaded(level,cell.getKey()) || level.getBlockState(cell.getKey())!=cell.getValue()) return false;
            if (player.level() != level || !ItemStack.matches(stack, before)
                    || !new BlockPlaceContext(ctx).getClickedPos().equals(ctx.getClickedPos())) return false;
            boolean paid = false;
            try {
                try {
                    level.captureBlockSnapshots = true;
                    if (!item.useOn(ctx).consumesAction() || !stack.isEmpty()) return false;
                    EventHooks.onPlayerDestroyItem(player, before, ctx.getHand());
                } finally {
                    level.captureBlockSnapshots = false;
                    changes.addAll(level.capturedBlockSnapshots);
                    level.capturedBlockSnapshots.clear();
                }
                // Applying a saved facing can write the same block twice.
                var expected = new HashMap<BlockPos, BlockState>();
                for (var snap : changes) {
                    if (!footprint.contains(snap.getPos())) return false;
                    expected.put(snap.getPos(), level.getBlockState(snap.getPos()));
                }
                if (!expected.keySet().equals(footprint) || !matches.getAsBoolean()) return false;
                boolean cancelled = changes.size() == 1
                        ? EventHooks.onBlockPlace(player, changes.getFirst(), Direction.UP)
                        : EventHooks.onMultiBlockPlace(player, List.copyOf(changes), Direction.UP);
                if (cancelled || player.level() != level) return false;
                for (var cell : expected.entrySet()) {
                    if (!ClientChunks.loaded(level,cell.getKey()) || level.getBlockState(cell.getKey()) != cell.getValue()
                            || !cell.getValue().canSurvive(level,cell.getKey())
                            || !level.isUnobstructed(cell.getValue(),cell.getKey(),CollisionContext.of(player))
                            || !player.mayUseItemAt(cell.getKey(), Direction.UP, before)) return false;
                }
                if (!matches.getAsBoolean() || !hold.commit()) return false;
                paid = true;
            } catch (RuntimeException failure) {
                LogUtils.getLogger().warn("Warehouse placement interrupted at {}",ctx.getClickedPos(),failure);
                return false;
            } finally {
                if (!paid && !restore(level, changes)) {
                    hold.freeze();
                    LogUtils.getLogger().error("Warehouse placement rollback failed at {} for {}. Check the held stock.",
                            ctx.getClickedPos(), player.getUUID());
                }
            }
        }
        for (var snap : changes) {
            var pos = snap.getPos();
            var current = level.getBlockState(pos);
            current.onPlace(level, pos, snap.getState(), false);
            level.markAndNotifyBlock(pos, level.getChunkAt(pos), snap.getState(), current, snap.getFlags(), 512);
        }
        player.awardStat(Stats.ITEM_USED.get(item));
        return true;
    }

    private static boolean restore(ServerLevel level, List<BlockSnapshot> changes) {
        boolean restored = true;
        level.restoringBlockSnapshots = true;
        try {
            int flags = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
            for (var snap : changes.reversed()) {
                try {
                    if (!ClientChunks.loaded(level,snap.getPos()) || (level.getBlockState(snap.getPos()) != snap.getState()
                            && !snap.restore(flags))) restored = false;
                } catch (RuntimeException failure) {
                    LogUtils.getLogger().error("Could not restore warehouse placement at {}",snap.getPos(),failure);
                    restored = false;
                }
            }
            return restored;
        } finally {
            level.restoringBlockSnapshots = false;
        }
    }
}
