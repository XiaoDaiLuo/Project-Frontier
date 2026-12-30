package dev.frontier.haul.visual;

import dev.frontier.haul.engine.Track;
import dev.frontier.haul.engine.Track.Heading;
import dev.frontier.haul.engine.Track.Pose;
import dev.frontier.haul.engine.Track.Shape;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** Client display geometry, independent of the simulation clock and of world access.
 * Local +Z is always the motor end. Dimensions here are in blocks. */
final class RunningGear {
    static final double AXLE = 22.0 / 16;
    static final double HUB = 7.0 / 16;
    static final double RADIUS = 6;
    private static final double ARC = RADIUS * Math.PI / 2;
    private static final Map<Shape,List<Track.Pos>> CELLS = new EnumMap<>(Shape.class);

    static {
        var origin = new Track.Pos(0,0,0);
        for (var part : List.of(Track.Part.left(), Track.Part.right(), Track.Part.up(), Track.Part.down()))
            CELLS.put(part.shape(), Track.lay(origin, Heading.NORTH, part));
    }

    record Chassis(Pose center, Pose front, Pose back) {}
    record Pin(double x, double y, double z) {
        double distance(Pin other) {
            return Math.hypot(Math.hypot(x-other.x, z-other.z), y-other.y);
        }
    }

    /** The state identifies one cell, whose offset is given by the same track builder as placement. */
    static Span span(int x, int y, int z, Heading forward, Shape kind, int part) {
        var cells = CELLS.get(kind);
        if (cells == null || part < 0 || part >= cells.size()) return null;
        var off = cells.get(part);
        var right = forward.right();
        return new Span(x+.5+off.z()*forward.dx-off.x()*right.dx, y-off.y(),
                z+.5+off.z()*forward.dz-off.x()*right.dz, forward, kind);
    }

    record Span(double x, double y, double z, Heading heading, Shape shape) {
        boolean curve() { return shape == Shape.LEFT || shape == Shape.RIGHT; }

        double project(Pose p) {
            double f = (p.x()-x)*heading.dx + (p.z()-z)*heading.dz;
            if (!curve()) return f;
            Heading turn = shape == Shape.LEFT ? heading.left() : heading.right();
            double side = (p.x()-x)*turn.dx + (p.z()-z)*turn.dz;
            if (f < 0) return f;
            if (side > RADIUS) return ARC + side - RADIUS;
            // Project the chord between network frames back onto the beam.
            return RADIUS * Math.atan2(f,RADIUS-side);
        }

        Pose point(double d) {
            double f = d, h = 0, side = 0;
            double fx = heading.dx, fz = heading.dz, dx = fx, dz = fz, grade = 0;
            Heading turn = shape == Shape.LEFT ? heading.left() : heading.right();
            if (curve()) {
                double angle = Math.clamp(d,0,ARC)/RADIUS;
                double sin = Math.sin(angle), cos = Math.cos(angle);
                f = RADIUS*sin + Math.min(0,d);
                side = RADIUS*(1-cos) + Math.max(0,d-ARC);
                dx = fx*cos+turn.dx*sin;
                dz = fz*cos+turn.dz*sin;
            } else {
                // Same clearance over the upper support as tools/rolling12/track.py.
                boolean up = shape == Shape.UP;
                double t = Math.clamp((up ? d : 8-d)/8,0,1);
                double v = t*t*(3-2*t);
                double left = 1-v;
                h = 1-left*left*left*left - (up ? 0 : 1);
                grade = (up ? 1 : -1)*6*t*(1-t)/8 * 4*left*left*left;
            }
            return new Pose(x+fx*f+turn.dx*side, y+h, z+fz*f+turn.dz*side,
                    Math.toDegrees(Math.atan2(-dx,dz)), -Math.toDegrees(Math.atan(grade)));
        }

        Chassis fit(Pose p) {
            double d = project(p);
            if (d < -AXLE-.5 || d > (curve() ? ARC : 8)+AXLE+.5) return null;
            var center = point(d);
            if (Math.hypot(center.x()-p.x(),center.z()-p.z())>.42 || Math.abs(center.y()-p.y())>.66)
                return null;
            var rear = point(d-AXLE);
            var lead = point(d+AXLE);
            double dx = lead.x()-rear.x(), dz = lead.z()-rear.z();
            Pose deck = new Pose((rear.x()+lead.x())*.5,(rear.y()+lead.y())*.5,(rear.z()+lead.z())*.5,
                    Math.toDegrees(Math.atan2(-dx,dz)),
                    -Math.toDegrees(Math.atan2(lead.y()-rear.y(),Math.hypot(dx,dz))));
            if (!curve()) {
                // The overhang can cross an easing point before its nearest truck.
                // Let the bolster rise just enough to clear both drawbar ends.
                double lift = Math.max(clearanceLift(deck,-1),clearanceLift(deck,1));
                if (lift>0) deck = new Pose(deck.x(),deck.y()+lift,deck.z(),deck.yaw(),deck.pitch());
            }
            return new Chassis(deck,lead,rear);
        }

        private double clearanceLift(Pose deck,int sign) {
            Pin p = offset(deck,sign*38.0/16,9.5/16);
            double d = (p.x()-x)*heading.dx+(p.z()-z)*heading.dz;
            return point(d).y()+.375+.045-p.y();
        }
    }

    static Pin offset(Pose p, double along, double up) {
        double yaw = Math.toRadians(p.yaw()), pitch = Math.toRadians(p.pitch());
        double d = along*Math.cos(pitch)+up*Math.sin(pitch);
        return new Pin(p.x()-Math.sin(yaw)*d, p.y()-Math.sin(pitch)*along+Math.cos(pitch)*up,
                p.z()+Math.cos(yaw)*d);
    }

    static Pose axle(Pose p, double along) {
        Pin pin = offset(p,along,0);
        return new Pose(pin.x,pin.y,pin.z,p.yaw(),p.pitch());
    }

    static Chassis straight(Pose p) {
        return new Chassis(p, axle(p, AXLE), axle(p, -AXLE));
    }

    static Pin socket(Pose p, int sign) {
        return offset(p,sign*37.5/16,11.5/16);
    }

    private RunningGear() {}
}
