package dev.frontier.haul;

import dev.frontier.core.IndustryLedger;
import dev.frontier.haul.engine.Track;
import java.util.*;
import net.minecraft.core.*;

import static dev.frontier.haul.Beam.*;
import static dev.frontier.haul.Yard.require;

/** Trace paid, directed segments from one physical head. No lookups in unloaded chunks. */
record Alignment(Track track, List<Boolean> sides) {
    static Alignment trace(Yard yard, Site home) {
        require(home.head && home.motor!=null && !home.cars.isEmpty(),"motor");
        var face = home.face;
        BlockPos origin = null;
        for (Direction side : List.of(face.getClockWise(),face.getCounterClockWise())) {
            var candidate = home.pos.relative(side,2);
            Mark mark = yard.marks.get(candidate);
            if (mark!=null && IndustryLedger.same(mark.team(),home.team) && mark.facing()==face && mark.shape()==Shape.STRAIGHT) {
                require(origin==null,"ambiguous");
                origin = candidate;
            }
        }
        require(origin!=null,"origin");
        return trace(yard,home,origin);
    }

    static Alignment trace(Yard yard, Site home, BlockPos origin) {
        List<Track.Part> parts = new ArrayList<>();
        List<Integer> stops = new ArrayList<>();
        List<Boolean> sides = new ArrayList<>();
        int miles = 0, lastPart = 0;
        Track.Pos current = cell(origin);
        Track.Heading direction = heading(home.face);
        Set<Track.Pos> visited = new HashSet<>();
        while (miles<=Track.MAX_LENGTH) {
            require(visited.add(current),"ambiguous");
            int found = 0;
            for (boolean right : new boolean[]{false,true}) {
                var site = yard.sites.get(block(current.along(direction.right(),right?2:-2)));
                if (site==null || !site.head || !IndustryLedger.same(site.team,home.team)) continue;
                require(++found==1 && direction==heading(site.face) && (miles!=0 || site==home),"ambiguous");
                require(site==home || site.motor==null,"occupied",site.pos.toShortString());
                require(stops.size()<4 && (stops.isEmpty() || miles-stops.getLast()>=48),"spacing");
                sides.add(right);
                stops.add(miles);
                lastPart = parts.size();
            }
            if (stops.size()==4) break;
            var next = block(current.along(direction,1));
            Mark start = yard.marks.get(next);
            if (start==null || !IndustryLedger.same(home.team,start.team()) || start.facing()!=face(direction) || start.part()!=0) break;
            var part = start.shape().segment(1);
            int idx = 0;
            for (var pos : part.cells(current,direction)) {
                Mark paid = yard.marks.get(block(pos));
                require(paid!=null && IndustryLedger.same(home.team,paid.team()) && paid.shape()==start.shape()
                        && paid.facing()==start.facing() && paid.part()==idx++,"broken",block(pos).toShortString());
            }
            parts.add(part);
            current = part.end(current,direction);
            direction = part.exit(direction);
            miles += part.length();
        }
        require(stops.size()>=2 && stops.getFirst()==0,"terminus",block(current).toShortString());
        Track track = Track.build(cell(origin),heading(home.face),home.cars.size(),
                parts.subList(0,lastPart),stops.stream().mapToInt(Integer::intValue).toArray());
        return new Alignment(track,List.copyOf(sides));
    }
}
