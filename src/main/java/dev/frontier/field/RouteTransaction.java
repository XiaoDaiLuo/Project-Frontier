package dev.frontier.field;

import dev.frontier.bridge.BuildSupply;
import dev.frontier.industry.BeltSlope;
import dev.frontier.industry.SlopeTransaction;
import java.util.LinkedHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;

/** All cells (including upper clips and matched links) are authorized together.
 * Only newly built logical segments consume material. */
final class RouteTransaction {
    private RouteTransaction() {}

    private static boolean exact(ServerLevel level,ServerPlayer actor,Routing.Plan plan) {
        if (!plan.material().equals(Routing.selected(actor))) return false;
        if (plan.material().flow() && (Routing.hostIssue(actor,plan.start(),plan.material(),true)!=null
                || Routing.hostIssue(actor,plan.end(),plan.material(),false)!=null)) return false;
        Routing.Cell previous=null;
        var context=CollisionContext.of(actor);
        for (var cell:plan.cells()) {
            var pos=cell.pos();
            var state=cell.state();
            if (Routing.permission(actor,pos)!=null || level.getBlockState(pos)!=state) return false;
            boolean placed=cell.flag()==Routing.Flag.READY;
            if (placed && !level.isUnobstructed(state,pos,context)) return false;
            if (BeltSlope.rise(state)!=0) {
                var high=pos.above();
                if (Routing.permission(actor,high)!=null || !BeltSlope.paired(state,level.getBlockState(high))
                        || placed && !level.isUnobstructed(BeltSlope.cap(state),high,context)) return false;
            }
            if (previous!=null && plan.material().flow()) {
                var out=BeltSlope.output(previous.pos(),previous.state());
                var in=BeltSlope.input(pos,state);
                if (!out.relative(previous.dir()).equals(in) || !Routing.linked(level,out,in)
                        || BeltSlope.rise(state)!=0 && previous.dir()!=cell.dir()) return false;
            }
            previous=cell;
        }
        return true;
    }

    static boolean build(ServerPlayer actor,Routing.Plan plan) {
        ServerLevel level=actor.serverLevel();
        if (!plan.canBuild() || !plan.material().equals(Routing.selected(actor)) || plan.path().length()>RoutePath.LIMIT
                || plan.cells().size()!=plan.path().length() || !level.getServer().isSameThread()
                || level.captureBlockSnapshots || level.restoringBlockSnapshots || !level.capturedBlockSnapshots.isEmpty()) return false;
        if (plan.needed()==0) return exact(level,actor,plan) && plan.current(actor);
        var item=plan.material().block().asItem();
        var writes=new LinkedHashMap<BlockPos,BlockState>();
        var footprint=new java.util.LinkedHashSet<BlockPos>();
        int count=0;
        for (var cell:plan.cells()) {
            if (!footprint.add(cell.pos())) return false;
            boolean slope=BeltSlope.rise(cell.state())!=0;
            if (slope && !footprint.add(cell.pos().above())) return false;
            if (cell.flag()!=Routing.Flag.READY) continue;
            count++;
            writes.put(cell.pos(),cell.state());
            if (slope) writes.put(cell.pos().above(),BeltSlope.cap(cell.state()));
        }
        if (count!=plan.needed() || !plan.current(actor)) return false;
        try (var hold=BuildSupply.reserve(actor,item,count,footprint)) {
            if (hold==null || !SlopeTransaction.place(actor,writes,Direction.UP,
                    pos->Routing.permission(actor,pos)==null && Routing.open(level.getBlockState(pos)),
                    ()->exact(level,actor,plan) && plan.current(actor) && hold.commit(),hold::freeze)) return false;
        }
        actor.getInventory().setChanged();
        actor.inventoryMenu.broadcastChanges();
        actor.awardStat(Stats.ITEM_USED.get(item),count);
        return true;
    }
}
