package dev.frontier.field;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/** Geometry only. Never reads the world. A feed from a machine requires one straight
 * segment before its first turn because a conveyor extracts from its back only. */
final class RoutePath {
    private RoutePath() {}
    static final int LIMIT = 96;
    private static final String[] UP = {"YXZ","YZX","XYZ","ZYX","XZY","ZXY"};
    private static final String[] DOWN = {"XZY","ZXY","XYZ","ZYX","YXZ","YZX"};
    record Pin(BlockPos pos, Direction port) {
        BlockPos host() { return port == null ? null : pos.relative(port.getOpposite()); }
    }
    record Step(BlockPos pos, Direction output,int rise) {
        Step(BlockPos pos,Direction output){this(pos,output,0);}
        BlockPos inlet(){return rise<0?pos.above():pos;}
        BlockPos outlet(){return rise>0?pos.above():pos;}
    }
    record Path(List<Step> steps, int length, int choices, String axis, String error) {}

    private static int delta(BlockPos from, BlockPos to, char axis) {
        return switch (axis) {
            case 'X' -> to.getX() - from.getX();
            case 'Y' -> to.getY() - from.getY();
            default -> to.getZ() - from.getZ();
        };
    }
    private static Direction direction(BlockPos from, BlockPos to, char axis) {
        boolean positive = delta(from,to,axis) > 0;
        return switch (axis) {
            case 'X' -> positive ? Direction.EAST : Direction.WEST;
            case 'Y' -> positive ? Direction.UP : Direction.DOWN;
            default -> positive ? Direction.SOUTH : Direction.NORTH;
        };
    }

    /** Use each distinct axis permutation once. Avoid starting a return into the feed
     * or entering the destination from inside its host block. */
    static Path between(Pin source, Pin sink, int index, Direction fallback) {
        return between(source,sink,index,fallback,null,null);
    }

    /** Project to XZ only for the slope candidates. Port pins refer to the physical
     * connection cells, so a selected downhill belt can begin one cell below a pin. */
    static Path belts(Pin source,Pin sink,int index,Direction fallback,Step start,Step end) {
        var a=start==null ? source : new Pin(start.outlet(),null);
        var b=end==null ? sink : new Pin(end.inlet(),null);
        Direction first=start==null?source.port():start.output();
        Direction last=end==null?sink.port()==null?null:sink.port().getOpposite():end.output();
        int dy=b.pos().getY()-a.pos().getY();
        int horizontal=Math.abs(b.pos().getX()-a.pos().getX())+Math.abs(b.pos().getZ()-a.pos().getZ());
        var choices=new ArrayList<Path>();
        Path old=between(a,b,0,fallback,first,last);
        // Two opposed horizontal ports one level apart can share one inclined segment.
        if (horizontal==0 && Math.abs(sink.pos().getY()-source.pos().getY())==1
                && source.port()!=null && source.port().getAxis().isHorizontal() && sink.port()==source.port().getOpposite()) {
            int slope=Integer.signum(sink.pos().getY()-source.pos().getY());
            Step bridge=new Step(slope>0?source.pos():sink.pos(),source.port(),slope);
            add(choices,new ArrayList<>(List.of(bridge)),source,sink,start,end,slope>0?"↗":"↘");
        }
        if (dy!=0 && horizontal>0 && horizontal<LIMIT && Math.abs(dy)<=LIMIT
                && (first==null || first.getAxis().isHorizontal()) && (last==null || last.getAxis().isHorizontal())) {
            var origin=new Pin(a.pos(),null);
            var target=new Pin(b.pos().atY(a.pos().getY()),null);
            for (int n=0;n<2;n++) {
                Path flat=between(origin,target,n,fallback,first,last);
                if (flat.error()!=null || n>=flat.choices()) break;
                int size=flat.length();
                var allowed=new ArrayList<Integer>();
                // Prefer a flat landing at both ends. Never tilt a corner or change an existing endpoint.
                for(int i=1;i<size-1;i++)
                    if(flat.steps().get(i-1).output()==flat.steps().get(i).output())allowed.add(i);
                int interior=allowed.size();
                if (start==null && dy>0) allowed.add(0);
                if (end==null && flat.steps().get(size-2).output()==flat.steps().getLast().output()) allowed.add(size-1);
                if (start==null && dy<0) allowed.add(0);
                int count=Math.abs(dy);
                if (count>allowed.size()) continue;
                for (int variant=0;variant<2;variant++) {
                    boolean[] incline=new boolean[size];
                    for(int i=0;i<count;i++){
                        int slot=i;
                        if (variant==1) slot=i<interior ? interior-1-i : allowed.size()-1-(i-interior);
                        incline[allowed.get(slot)]=true;
                    }
                    var steps=new ArrayList<Step>();
                    int height=0;
                    for(int i=0;i<size;i++){
                        var step=flat.steps().get(i);
                        int rise=incline[i]?Integer.signum(dy):0;
                        steps.add(new Step(step.pos().above(height+Math.min(0,rise)),step.output(),rise));
                        height+=rise;
                    }
                    add(choices,steps,source,sink,start,end,flat.axis()+(dy>0?" ↗":" ↘"));
                }
            }
        }
        // Keep every original shaft order in the cycle, even when slopes fit.
        for (int i=0;i<old.choices();i++) {
            Path candidate=i==0?old:between(a,b,i,fallback,first,last);
            if(candidate.error()==null)add(choices,new ArrayList<>(candidate.steps()),source,sink,start,end,candidate.axis());
        }
        if(choices.isEmpty())return old.error()!=null?old:new Path(List.of(),old.length(),0,"","turn");
        var result=choices.get(Math.floorMod(index,choices.size()));
        return new Path(result.steps(),result.length(),choices.size(),result.axis(),null);
    }

    private static void add(List<Path> choices,List<Step> steps,Pin source,Pin sink,Step start,Step end,String axis) {
        if (start!=null) steps.set(0,start);
        if (end!=null) steps.set(steps.size()-1,end);
        if (start!=null && !start.equals(steps.getFirst())) return;
        if (source.port()!=null && (!steps.getFirst().inlet().equals(source.pos()) || steps.getFirst().output()!=source.port())) return;
        if (sink.port()!=null && (!steps.getLast().outlet().equals(sink.pos()) || steps.getLast().output()!=sink.port().getOpposite())) return;
        var occupied=new HashSet<BlockPos>();
        if(source.host()!=null)occupied.add(source.host());
        if(sink.host()!=null&&!occupied.add(sink.host()))return;
        Step previous=null;
        for (var step:steps) {
            if (!occupied.add(step.pos()) || step.rise()!=0 && !occupied.add(step.pos().above())) return;
            if (previous!=null && (!previous.outlet().relative(previous.output()).equals(step.inlet())
                || step.rise()!=0 && previous.output()!=step.output() || previous.output()==step.output().getOpposite())) return;
            previous=step;
        }
        for(var prior:choices)if(prior.steps().equals(steps))return;
        choices.add(new Path(List.copyOf(steps),steps.size(),0,axis,null));
    }

    /** A selected link already has a fixed output. Honour it at either end
     * without inventing a machine behind an existing bend. */
    static Path between(Pin source,Pin sink,int index,Direction fallback,Direction fromLink,Direction toLink) {
        BlockPos a = source.pos(), b = sink.pos();
        Direction first = source.port()==null ? fromLink : source.port();
        Direction last = sink.port()==null ? toLink : sink.port().getOpposite();
        boolean lead = first != null && !a.equals(b);
        BlockPos via = lead ? a.relative(first) : a;
        int length = via.distManhattan(b) + (lead ? 2 : 1);
        if (length > LIMIT) return new Path(List.of(), length, 0, "", "far");
        if (a.equals(b) && first != null && last != null && first != last)
            return new Path(List.of(), length, 0, "", "turn");
        BlockPos origin=source.host(), destination=sink.host();
        if (origin != null && origin.equals(destination))
            return new Path(List.of(), length, 0, "", "turn");
        List<String> choices = new ArrayList<>(6);
        for (String pattern : b.getY() > via.getY() ? UP : DOWN) {
            StringBuilder buf = new StringBuilder(3);
            for (int i=0; i<3; i++) {
                char axis = pattern.charAt(i);
                if (delta(via,b,axis)!=0) buf.append(axis);
            }
            String order = buf.toString();
            if (choices.contains(order)) continue;
            if (!order.isEmpty()) {
                if (lead && direction(via,b,order.charAt(0)) == first.getOpposite()) continue;
                if (last != null && direction(via,b,order.charAt(order.length()-1)) == last.getOpposite()) continue;
            } else if (lead && last == first.getOpposite()) continue;
            choices.add(order);
        }
        if (choices.isEmpty()) return new Path(List.of(), length, 0, "", "turn");
        String order = choices.get(Math.floorMod(index,choices.size()));
        List<Step> steps = new ArrayList<>(length);
        if (lead) steps.add(new Step(a,first));
        Direction incoming = first == null ? fallback : first;
        BlockPos pos = via;
        for (int i=0; i<order.length(); i++) {
            char axis = order.charAt(i);
            Direction move = direction(via,b,axis);
            int n = Math.abs(delta(via,b,axis));
            for (int j=0; j<n; j++) {
                steps.add(new Step(pos,move));
                pos = pos.relative(move);
            }
            incoming = move;
        }
        steps.add(new Step(pos,last == null ? incoming : last));
        StringBuilder axes = new StringBuilder();
        Direction previous = null;
        for (Step step : steps) {
            if (step.pos().equals(origin) || step.pos().equals(destination))
                return new Path(List.of(),length,0,"","turn");
            if (step.output()!=previous) {
                if (!axes.isEmpty()) axes.append("→");
                axes.append(step.output().getAxis().name());
                previous=step.output();
            }
        }
        return new Path(steps,length,choices.size(),axes.toString(),null);
    }
}
