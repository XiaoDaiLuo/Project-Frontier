package dev.frontier.industry;

import com.mojang.logging.LogUtils;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;

/** Shared snapshot boundary for a hand-placed slope and the two-point router.
 * The payment callback runs only after the entire footprint has passed one combined place event. */
public final class SlopeTransaction {
    private SlopeTransaction() {}
    private record Pending(ServerLevel level,Map<BlockPos,BlockState> writes) {}
    private static final ThreadLocal<Pending> ACTIVE=new ThreadLocal<>();
    static boolean pending(Level world,BlockPos p) {
        var pending=ACTIVE.get();
        return pending!=null && pending.level==world && pending.writes.containsKey(p);
    }

    private static boolean rollback(ServerLevel level,List<BlockSnapshot> snapshots) {
        level.restoringBlockSnapshots=true;
        boolean restored=true;
        try {
            int flags=Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE|Block.UPDATE_SUPPRESS_DROPS;
            for (int i=snapshots.size()-1;i>=0;i--) {
                var snap=snapshots.get(i);
                try {
                    if (!BeltSlope.loaded(level,snap.getPos()) || level.getBlockState(snap.getPos())!=snap.getState() && !snap.restore(flags)) {
                        restored=false;
                        LogUtils.getLogger().error("Could not roll back a line segment at {}",snap.getPos());
                    }
                } catch (RuntimeException failure) {
                    restored=false;
                    LogUtils.getLogger().error("Rollback failed at {}",snap.getPos(),failure);
                }
            }
        } finally {
            level.restoringBlockSnapshots=false;
        }
        return restored;
    }

    public static boolean place(ServerPlayer player,Map<BlockPos,BlockState> writes,Direction face,
            Predicate<BlockPos> available,BooleanSupplier settle,Runnable freeze) {
        ServerLevel level=player.serverLevel();
        if (writes.isEmpty() || !level.getServer().isSameThread() || ACTIVE.get()!=null || level.captureBlockSnapshots
                || level.restoringBlockSnapshots || !level.capturedBlockSnapshots.isEmpty()) return false;
        List<BlockSnapshot> snapshots=new ArrayList<>(writes.size());
        boolean paid=false;
        ACTIVE.set(new Pending(level,writes));
        try {
            try {
                level.captureBlockSnapshots=true;
                for (var entry:writes.entrySet()) {
                    if (!available.test(entry.getKey()) || !level.setBlock(entry.getKey(),entry.getValue(),Block.UPDATE_ALL)) return false;
                }
            } finally {
                level.captureBlockSnapshots=false;
                snapshots.addAll(level.capturedBlockSnapshots);
                level.capturedBlockSnapshots.clear();
            }
            if (snapshots.size()!=writes.size()) return false;
            boolean veto=snapshots.size()==1 ? EventHooks.onBlockPlace(player,snapshots.getFirst(),face)
                : EventHooks.onMultiBlockPlace(player,List.copyOf(snapshots),face);
            if (veto || player.level()!=level || player.isRemoved()) return false;
            for (var entry:writes.entrySet()) {
                if (!BeltSlope.loaded(level,entry.getKey()) || level.getBlockState(entry.getKey())!=entry.getValue()) return false;
            }
            if (!settle.getAsBoolean()) return false;
            paid=true;
        } catch (RuntimeException failure) {
            LogUtils.getLogger().warn("A placement event interrupted routing. Reverting captured blocks.",failure);
            return false;
        } finally {
            try {
                if (!paid && !rollback(level,snapshots)) freeze.run();
            } finally {
                ACTIVE.remove();
            }
        }
        for (var snap:snapshots) {
            var pos=snap.getPos();
            var current=level.getBlockState(pos);
            current.onPlace(level,pos,snap.getState(),false);
            level.markAndNotifyBlock(pos,level.getChunkAt(pos),snap.getState(),current,snap.getFlags(),512);
        }
        return true;
    }
}
