package dev.frontier.field;

import java.util.ArrayList;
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
    record Step(BlockPos pos, Direction output) {}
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
