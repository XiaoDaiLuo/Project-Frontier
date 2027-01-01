package dev.frontier.remote;

import dev.frontier.haul.Haul;
import dev.frontier.research.Research;
import dev.frontier.vault.Vault;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;

/** Directed graph in physical coordinates. The only non-local calls below
 * target addresses in other sections of the same industry ledger. */
final class Flow {
    private final ServerLevel level;
    private final Map<BlockPos, Unit> cells = new HashMap<>();
    private final List<Unit> order = new ArrayList<>();

    Flow(ServerLevel level, Collection<Unit> units) {
        this.level = level;
        for (Unit u : units) for (BlockPos cell : u.cells.keySet())
            Unit.check(cells.putIfAbsent(cell,u) == null,"位置重复占用 " + cell.toShortString());

        // Topological order over transport cells. A tank or a box cuts a cycle.
        Map<Unit, Integer> degree = new LinkedHashMap<>();
        Map<Unit, List<Unit>> parents = new HashMap<>();
        for (Unit u : units) if (u.transport() || u.wet()) {
            int count = 0;
            if (u.transport()) for (int i=0; i<arms(u); i++) {
                Direction side = arm(u,i,false);
                BlockPos next = u.outlet.relative(side);
                Unit v = cells.get(next);
                if (v == null || !v.transport() || v.wet() != u.wet() ||
                        !receives(v,next,side.getOpposite())) continue;
                parents.computeIfAbsent(v,k -> new ArrayList<>()).add(u);
                count++;
            }
            degree.put(u,count);
        }
        degree.forEach((u,n) -> { if (n == 0) order.add(u); });
        for (int i=0; i<order.size(); i++) {
            for (Unit parent : parents.getOrDefault(order.get(i),List.of()))
                if (degree.merge(parent,-1,Integer::sum) == 0) order.add(parent);
        }
        Unit.check(order.size() == degree.size(),"传送带或管道围成了一圈，中间要加一个箱子或储液罐");
    }

    private static Direction right(Unit u) {
        return u.face.getAxis().isHorizontal() ? u.face.getClockWise() : Direction.EAST;
    }
    private static int arms(Unit u) {
        return switch (u.name) { case "splitter","manifold" -> 3; case "sorter" -> 2; default -> 1; };
    }
    private static Direction arm(Unit u, int i, boolean input) {
        return switch (i) {
            case 1 -> right(u);
            case 2 -> right(u).getOpposite();
            default -> input ? u.face.getOpposite() : u.face;
        };
    }
    private static boolean receives(Unit u, BlockPos cell, Direction side) {
        if (!cell.equals(u.inlet) || side == u.face || u.kind == Unit.Kind.PUMP) return false;
        if (u.slope != 0 || u.name.equals("meter") || u.name.equals("manifold")) return side == u.face.getOpposite();
        if (u.name.equals("sorter")) return side != right(u);
        if (u.name.equals("splitter")) return side.getAxis() != right(u).getAxis();
        return !u.name.equals("merger") || side == u.face.getOpposite() || side.getAxis() == right(u).getAxis();
    }

    /** Use exactly the faces used for transfers. A neighbouring parallel belt,
     * a common floor or two touching power sources do not form a branch. */
    static boolean connects(Unit a, Unit b) {
        return sends(a,b) || sends(b,a);
    }

    private static boolean sends(Unit u, Unit dst) {
        if (u.work.output > 0 && dst.work.input > 0 && !(u.work.storage() && dst.work.storage())) {
            for (var port : u.sockets)
                if (dst.matches(port.pos().relative(port.face()),port.face().getOpposite(),"power")) return true;
        }
        if (!u.transport() && !u.wet()) return false;
        for (int i=0; i<arms(u); i++) {
            Direction side = arm(u,i,false);
            var p = u.outlet.relative(side);
            var from = side.getOpposite();
            if (u.wet()) {
                if (dst.wet() && receives(dst,p,from)) return true;
                if (dst.kind == Unit.Kind.MILL && dst.matches(p,from,"fluid_in")) return true;
            } else {
                if (dst.kind == Unit.Kind.BELT && receives(dst,p,from)) return true;
                if ((dst.kind == Unit.Kind.BOX || dst.kind == Unit.Kind.MILL || dst.kind == Unit.Kind.SOURCE)
                        && dst.matches(p,from,"item_in")) return true;
            }
        }
        // A belt/pipe pulls from a passive output. Side feeds only work
        // when another transport cell pushes, or on an actual merger.
        if (u.kind == Unit.Kind.PUMP) return false;
        int inputs = u.name.equals("merger") ? 3 : 1;
        for (int i=0; i<inputs; i++) {
            Direction side = arm(u,i,true);
            var p = u.inlet.relative(side);
            var from = side.getOpposite();
            if (u.wet()) {
                if (dst.kind == Unit.Kind.MILL && dst.matches(p,from,"fluid_out")) return true;
            } else if ((dst.kind == Unit.Kind.BOX || dst.kind == Unit.Kind.MILL || dst.kind == Unit.Kind.DRILL)
                    && dst.matches(p,from,"item_out")) return true;
        }
        return false;
    }

    void advance() {
        // Countdown first. A newly received packet is never advanced here.
        for (Unit u : order) if (u.ready && u.page.getInt("Wait") > 0)
            u.page.putInt("Wait",u.page.getInt("Wait")-1);
        for (Unit u : order) if (u.ready) {
            if (u.wet()) wet(u);
            else dry(u);
        }
    }

    private static int space(Unit u, String key) {
        if (u.name.equals("meter")) {
            if (u.work.data.getBoolean("dispense") || !key.equals(u.work.data.getString("filter"))) return 0;
            return u.work.stock.room(0,key,Math.min(u.batch,Goods.max(key)));
        }
        return u.work.stock.count(0) == 0 ? Math.min(u.batch,Goods.max(key)) : 0;
    }
    private static void receive(Unit u, String key, int n, Direction side) {
        u.work.stock.add(0,key,n,Goods.max(key));
        u.page.putInt("Wait",u.speed);
        u.work.data.putInt("from",side.ordinal());
        if (u.name.equals("meter")) u.work.data.putBoolean("dispense",
                u.work.stock.count(0) >= Math.min(u.batch,Goods.max(key)));
        if (u.name.equals("merger")) {
            int branch = side == u.face.getOpposite() ? 0 : side == right(u) ? 1 : 2;
            u.work.data.putInt("cursor",(branch+1)%3);
        }
    }

    private static boolean canSend(Unit u, Direction side) {
        if (!u.ready || u.kind != Unit.Kind.BELT || u.work.stock.count(0) == 0 || u.page.getInt("Wait") > 0)
            return false;
        return switch (u.name) {
            case "splitter" -> side == u.face || side.getAxis() == right(u).getAxis()
                    && side.ordinal() != u.work.data.getInt("from");
            case "meter" -> u.work.data.getBoolean("dispense") && u.face == side;
            case "sorter" -> side == (u.work.stock.key(0).equals(u.work.data.getString("filter")) ? right(u) : u.face);
            default -> u.face == side;
        };
    }
    private boolean turn(Unit u, Direction incoming) {
        if (!u.name.equals("merger")) return true;
        for (int i=0; i<3; i++) {
            Direction side = arm(u,(u.work.data.getInt("cursor")+i)%3,true);
            if (side == incoming) return true;
            BlockPos p = u.inlet.relative(side);
            Unit source = cells.get(p);
            if (source != null && p.equals(source.outlet) && canSend(source,side.getOpposite())) return false;
        }
        return false;
    }

    private int push(Unit u, Direction side) {
        var target = u.outlet.relative(side);
        Direction from = side.getOpposite();
        Unit dst = cells.get(target);
        int n = u.work.stock.count(0);
        String key = u.work.stock.key(0);
        if (dst == null) return Haul.transfer(level,u.team,target,from,key,n,true,false);
        if (!dst.ready) return 0;
        if (dst.kind == Unit.Kind.BELT) {
            if (!receives(dst,target,from) || !turn(dst,from)) return 0;
            int m = Math.min(n,space(dst,key));
            if (m > 0) receive(dst,key,m,from);
            return m;
        }
        if (dst.kind == Unit.Kind.BENCH) return Research.transfer(level,u.team,target,from,key,n,true,false);
        if (dst.kind == Unit.Kind.UPLOAD) return Vault.transfer(level,u.team,target,from,key,n,true,false);
        if (!dst.matches(target,from,"item_in")) return 0;
        int limit = dst.inputLimit(key);
        return limit <= 0 ? 0 : dst.work.stock.insert(key,n,limit,dst.kind == Unit.Kind.MILL,false);
    }

    private boolean pull(Unit u, Direction side) {
        var source = u.inlet.relative(side);
        Direction toward = side.getOpposite();
        var src = cells.get(source);
        if (src == null) {
            for (String key : Haul.offers(level,u.team,source,toward)) {
                if (!Goods.allowed(key)) continue;
                int want = space(u,key);
                if (want <= 0) continue;
                int n = Haul.transfer(level,u.team,source,toward,key,want,false,false);
                if (n > 0) { receive(u,key,n,side); return true; }
            }
            return false;
        }
        if (!src.ready || src.work.stock.empty() || !src.matches(source,toward,"item_out")) return false;
        int first = 0, end;
        switch (src.kind) {
            case BOX -> {
                first = src.work.stock.first();
                end = src.work.stock.size;
            }
            case DRILL -> end = 1;
            case MILL -> {
                first = 6 + (src.formed ? src.hatches.get(source).lane() : 0);
                end = src.formed ? first+1 : 8;
            }
            default -> { return false; }
        }
        for (int i=first; i<end; i++) {
            if (src.work.stock.count(i) == 0) continue;
            String key = src.work.stock.key(i);
            int n = Math.min(space(u,key),src.work.stock.count(i));
            if (n <= 0) continue;
            receive(u,key,n,side);
            src.work.stock.take(i,n);
            return true;
        }
        return false;
    }

    private void dry(Unit u) {
        var w = u.work;
        if (w.stock.count(0) > 0 && u.page.getInt("Wait") == 0) {
            int size = arms(u);
            int cursor = u.name.equals("splitter") ? w.data.getInt("cursor") : 0;
            for (int k=0; k<size; k++) {
                int i = (cursor+k)%size;
                Direction side = arm(u,i,false);
                if (!canSend(u,side)) continue;
                int moved = push(u,side);
                if (moved <= 0) continue;
                w.stock.take(0,moved);
                if (u.name.equals("splitter")) w.data.putInt("cursor",(i+1)%3);
                if (w.stock.count(0) > 0) u.page.putInt("Wait",u.speed);
                else if (u.name.equals("meter")) w.data.putBoolean("dispense",false);
                break;
            }
        }
        if (w.stock.count(0) > 0 && (!u.name.equals("meter") || w.data.getBoolean("dispense"))) return;
        int size = u.name.equals("merger") ? 3 : 1;
        for (int k = 0; k < size; k++) {
            Direction side = arm(u,(w.data.getInt("cursor")+k)%size,true);
            if (size == 3) {
                BlockPos p = u.inlet.relative(side);
                Unit src = cells.get(p);
                if (src != null && src.outlet.equals(p) && canSend(src,side.getOpposite())) return;
            }
            if (pull(u,side)) return;
        }
    }

    private int pipe(Unit u, int i, String key, int amount, boolean simulate) {
        Direction side = arm(u,i,false);
        var p = u.outlet.relative(side);
        Unit dst = cells.get(p);
        if (dst == null) return Haul.transfer(level,u.team,p,side.getOpposite(),key,amount,true,simulate);
        if (!dst.ready) return 0;
        if (dst.wet() && receives(dst,p,side.getOpposite())) {
            int old = dst.work.volume("Tank");
            int n = dst.work.fill("Tank",key,amount,dst.kind == Unit.Kind.PIPE ? 1000 : 64000,simulate);
            if (!simulate && old == 0 && n > 0) dst.page.putInt("Wait",dst.speed);
            return n;
        }
        if (dst.matches(p,side.getOpposite(),"fluid_in") && dst.acceptsFluid(key))
            return dst.work.fill("In",key,amount,16000,simulate);
        return 0;
    }

    private void wet(Unit u) {
        Work w = u.work;
        int cap = u.kind == Unit.Kind.PIPE ? 1000 : 64000;
        boolean due = u.page.getInt("Wait") == 0;
        if (w.volume("Tank") > 0 && due) {
            int remaining = Math.min(w.volume("Tank"),1000);
            String key = w.liquid("Tank");
            int size = arms(u), mask = 0;
            for (int i=0; i<size; i++) if (pipe(u,i,key,remaining,true)>0) mask |= 1 << i;
            int cursor = w.data.getInt("cursor");
            for (int k=0; k<size && remaining>0; k++) {
                int i = (cursor+k)%size;
                if ((mask & 1 << i) == 0) continue;
                int share = Math.ceilDiv(remaining,Integer.bitCount(mask));
                mask &= ~(1<<i);
                int n = pipe(u,i,key,share,false);
                if (n <= 0) continue;
                w.drain("Tank",n);
                remaining -= n;
                u.page.putInt("Wait",u.speed);
                if (size > 1) w.data.putInt("cursor",(cursor+1)%size);
            }
        }
        if (u.kind == Unit.Kind.PUMP || !due || w.volume("Tank") >= cap) return;
        var p = u.inlet.relative(u.face.getOpposite());
        Unit src = cells.get(p);
        if (src != null) {
            if (!src.ready || !src.matches(p,u.face,"fluid_out") || src.work.volume("Out") <= 0) return;
            int n = w.fill("Tank",src.work.liquid("Out"),Math.min(1000,src.work.volume("Out")),cap,false);
            if (n > 0) { src.work.drain("Out",n); u.page.putInt("Wait",u.speed); }
        } else {
            for (String key : Haul.offers(level,u.team,p,u.face)) {
                if (!Goods.liquid(key)) continue;
                int n = w.fill("Tank",key,1000,cap,true);
                if (n <= 0) continue;
                n = Haul.transfer(level,u.team,p,u.face,key,n,false,false);
                if (n > 0) { w.fill("Tank",key,n,cap,false); u.page.putInt("Wait",u.speed); return; }
            }
        }
    }
}
