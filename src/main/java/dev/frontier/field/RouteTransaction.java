package dev.frontier.field;

import com.mojang.logging.LogUtils;
import dev.frontier.grid.ClaimAccess;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;

/**
 * Only invoked on the server's main thread from onItemUseFirst, outside any other
 * item placement. Capture every change before notifying neighbours or charging stock.
 * Reuse NeoForge's combined place event, including its list of replaced snapshots.
 */
final class RouteTransaction {
    private RouteTransaction() {}
    private record Charge(ItemStack stack, int units) {}

    private static List<Charge> payment(ServerPlayer player, Item item, int count) {
        List<Charge> result=new ArrayList<>();
        if (player.hasInfiniteMaterials()) return result;
        for (ItemStack candidate : player.getInventory().items) {
            if (!candidate.is(item) || !Construction.plain(candidate)) continue;
            int amount=Math.min(count,candidate.getCount());
            result.add(new Charge(candidate,amount));
            if ((count-=amount)==0) return result;
        }
        ItemStack hand=player.getOffhandItem();
        if (!hand.is(item) || !Construction.plain(hand) || hand.getCount()<count) return null;
        result.add(new Charge(hand,count));
        return result;
    }

    private static boolean exact(ServerLevel level, ServerPlayer actor, Routing.Plan plan) {
        if (!connected(level,actor,plan)) return false;
        for (var cell : plan.cells()) {
            if (!ClaimAccess.canEdit(actor,cell.pos()) || level.getBlockState(cell.pos())!=cell.state()) return false;
        }
        return true;
    }

    /** Being able to edit two adjacent chunks is weaker than being able to
     * move goods between them. Recheck endpoints and ownership after events. */
    private static boolean connected(ServerLevel level,ServerPlayer actor,Routing.Plan plan) {
        if(!plan.material().flow()) return true;
        if(Routing.hostIssue(actor,plan.start(),plan.material(),true)!=null ||
            Routing.hostIssue(actor,plan.end(),plan.material(),false)!=null) return false;
        for(int i=1;i<plan.cells().size();i++) {
            if(!Routing.linked(level,plan.cells().get(i-1).pos(),plan.cells().get(i).pos())) return false;
        }
        return true;
    }

    private static void rollback(ServerLevel level, List<BlockSnapshot> snapshots) {
        level.restoringBlockSnapshots=true;
        try {
            int flags=Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SUPPRESS_DROPS;
            for (int i=snapshots.size()-1; i>=0; --i) {
                var snap=snapshots.get(i);
                if (level.getBlockState(snap.getPos())!=snap.getState() && !snap.restore(flags)) {
                    LogUtils.getLogger().error("Could not roll back a line segment at {}",snap.getPos());
                }
            }
        } finally {
            level.restoringBlockSnapshots=false;
        }
    }

    static boolean build(ServerPlayer actor, Routing.Plan plan) {
        ServerLevel level=actor.serverLevel();
        if (!plan.canBuild() || !plan.material().equals(Routing.selected(actor))
                || plan.path().length()>RoutePath.LIMIT || !level.getServer().isSameThread()
                || level.captureBlockSnapshots || level.restoringBlockSnapshots || !level.capturedBlockSnapshots.isEmpty()) return false;
        if (plan.needed()==0) return exact(level,actor,plan);
        Item item=plan.material().block().asItem();
        if (Routing.available(actor,plan.material())<plan.needed() || !connected(level,actor,plan)) return false;
        List<BlockSnapshot> snapshots=new ArrayList<>(plan.needed());
        boolean paid=false;
        try {
            try {
                level.captureBlockSnapshots=true;
                for (var cell : plan.cells()) {
                    if (cell.flag()!=Routing.Flag.READY) continue;
                    if (Routing.permission(actor,cell.pos())!=null || !Routing.open(level.getBlockState(cell.pos()))
                        || !level.setBlock(cell.pos(),cell.state(),Block.UPDATE_ALL)) return false;
                }
            } finally {
                level.captureBlockSnapshots=false;
                snapshots.addAll(level.capturedBlockSnapshots);
                level.capturedBlockSnapshots.clear();
            }
            if (snapshots.size()!=plan.needed()) return false;
            boolean cancelled=snapshots.size()==1 ? EventHooks.onBlockPlace(actor,snapshots.getFirst(),Direction.UP)
                : EventHooks.onMultiBlockPlace(actor,List.copyOf(snapshots),Direction.UP);
            if (cancelled || actor.level()!=level || !exact(level,actor,plan)
                || !plan.material().equals(Routing.selected(actor))) return false;
            // No world calls between preparing these debits and their application.
            var charges=payment(actor,item,plan.needed());
            if (charges==null) return false;
            for (var part : charges) part.stack().shrink(part.units());
            paid=true;
        } catch (RuntimeException failure) {
            LogUtils.getLogger().warn("A placement event interrupted routing. Reverting captured blocks.", failure);
            return false;
        } finally {
            if (!paid) rollback(level,snapshots);
        }
        for (var snap : snapshots) {
            var pos=snap.getPos();
            var current=level.getBlockState(pos);
            current.onPlace(level,pos,snap.getState(),false);
            level.markAndNotifyBlock(pos,level.getChunkAt(pos),snap.getState(),current,snap.getFlags(),512);
        }
        actor.getInventory().setChanged();
        actor.inventoryMenu.broadcastChanges();
        actor.awardStat(Stats.ITEM_USED.get(item),plan.needed());
        return true;
    }
}
