package dev.frontier.haul.engine;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Immutable alignment of one dedicated out-and-back line. Coordinates identify
 * blocks, not block centres. Mileage zero is the locomotive at the home stop.
 * The caller checks the actual blocks, ownership, insertion rights and quota.
 * No world lookup occurs here, including when restoring an unloaded line.
 */
public final class Track {
    public static final int MAX_LENGTH = 2048;
    public static final int MIN_SPACING = 48;
    public static final int MAX_CARS = 6;
    public static final int PITCH = 6;

    public enum Heading {
        NORTH(0, -1), EAST(1, 0), SOUTH(0, 1), WEST(-1, 0);
        public final int dx, dz;

        Heading(int dx, int dz) { this.dx = dx; this.dz = dz; }
        public Heading right() { return values()[(ordinal() + 1) & 3]; }
        public Heading left() { return values()[(ordinal() + 3) & 3]; }
        public Heading opposite() { return values()[(ordinal() + 2) & 3]; }
    }

    public record Pos(int x, int y, int z) {
        public Pos {
            // Prevent coordinate aliasing when the adapter packs a BlockPos.
            require(x >= -30_000_000 && x < 30_000_000
                    && z >= -30_000_000 && z < 30_000_000 && y >= -2048 && y < 2048, "coordinate");
        }

        public Pos along(Heading heading, int distance) {
            return new Pos(Math.addExact(x, Math.multiplyExact(heading.dx, distance)), y,
                    Math.addExact(z, Math.multiplyExact(heading.dz, distance)));
        }

        public Pos above(int height) { return new Pos(x, Math.addExact(y, height), z); }
    }

    public record Pose(double x, double y, double z, double yaw, double pitch) {}

    public enum Shape { STRAIGHT, LEFT, RIGHT, UP, DOWN }
    public record Rail(Pos pos, Heading facing, Shape shape, int part, boolean end) {}

    public static List<Pos> lay(Pos start, Heading heading, Part part) {
        return part.cells(start, heading);
    }

    /** The length is dispatch mileage, independent of the number of beam blocks. */
    public record Part(Shape shape, int length) {
        public Part {
            require(shape != null && switch (shape) {
                case STRAIGHT -> length >= 1 && length <= MAX_LENGTH;
                case LEFT, RIGHT -> length == 10;
                case UP, DOWN -> length == 9;
            }, "segment length");
        }

        public static Part straight(int distance) { return new Part(Shape.STRAIGHT, distance); }
        public static Part left()  { return new Part(Shape.LEFT, 10); }
        public static Part right() { return new Part(Shape.RIGHT, 10); }
        public static Part up()    { return new Part(Shape.UP, 9); }
        public static Part down()  { return new Part(Shape.DOWN, 9); }
        public boolean curve() { return shape == Shape.LEFT || shape == Shape.RIGHT; }
        public boolean grade() { return shape == Shape.UP || shape == Shape.DOWN; }
        public int blocks() { return curve() ? 12 : grade() ? 8 : length; }
        public Heading exit(Heading entry) {
            return switch (shape) {
                case LEFT -> entry.left();
                case RIGHT -> entry.right();
                default -> entry;
            };
        }

        public Pos end(Pos start, Heading entry) {
            if (curve()) return start.along(entry, 6).along(exit(entry), 6);
            if (grade()) return start.along(entry, 8).above(shape == Shape.UP ? 1 : -1);
            return start.along(entry, length);
        }

        /** Placement order excludes the already laid start cell. */
        public List<Pos> cells(Pos start, Heading entry) {
            var result = new ArrayList<Pos>(blocks());
            if (curve()) {
                // R=6 circle, traversed across half-integer cell edges. At each
                // step compare the squared radius at the next corner, exactly.
                int forward = 0, side = 0;
                for (int i = 0; i < 12; i++) {
                    int x = 2 * forward + 1, z = 11 - 2 * side;
                    if (forward < 6 && (side == 6 || x * x + z * z < 144)) forward++;
                    else side++;
                    result.add(start.along(entry, forward).along(exit(entry), side));
                }
            } else {
                for (int i = 1; i <= blocks(); i++) {
                    // Round the half-height tie upwards in world coordinates,
                    // so the same ramp laid from either end uses the same cells.
                    int dy = shape == Shape.UP && i >= 4 ? 1 : shape == Shape.DOWN && i >= 5 ? -1 : 0;
                    result.add(start.along(entry, i).above(dy));
                }
            }
            return List.copyOf(result);
        }
    }

    private record Segment(Pos origin, Heading heading, Part part, int start) {
        int end() { return start + part.length; }

        Pose pose(double mile) {
            double m = mile - start;
            double x = origin.x + .5, y = origin.y, z = origin.z + .5;
            double dx = heading.dx, dz = heading.dz, pitch = 0;
            if (part.curve()) {
                double theta = m * (Math.PI / 2 / 10);
                double sin = Math.sin(theta), cos = Math.cos(theta);
                Heading exit = part.exit(heading);
                x += 6 * (dx * sin + exit.dx * (1 - cos));
                z += 6 * (dz * sin + exit.dz * (1 - cos));
                dx = dx * cos + exit.dx * sin;
                dz = dz * cos + exit.dz * sin;
            } else if (part.grade()) {
                double t = m / 9.0, sign = part.shape == Shape.UP ? 1 : -1;
                x += dx * 8 * t;
                z += dz * 8 * t;
                y += sign * t * t * (3 - 2 * t);
                pitch = -Math.toDegrees(Math.atan(sign * 6 * t * (1 - t) / 8));
            } else {
                x += dx * m;
                z += dz * m;
            }
            double yaw = Math.toDegrees(Math.atan2(-dx, dz));
            return new Pose(x, y, z, yaw == -180 ? 180 : yaw, pitch);
        }
    }

    private final Pos origin;
    private final Heading heading;
    private final int cars;
    private final int[] stops;
    private final List<Part> parts;
    private final List<Segment> segments;
    private final List<Pos> rails;
    private final List<Rail> layout;
    private final List<Pos> markers;
    private final List<Heading> headings;
    private final Set<Pos> supports;
    private final Set<Pos> clearance;
    private final Journey[][] journeys;

    public static Track straight(Pos origin, Heading heading, int cars, int... distances) {
        require(distances != null && distances.length >= 1 && distances.length <= 3, "station count");
        int[] stops = new int[distances.length + 1];
        for (int i = 0; i < distances.length; i++) {
            require(distances[i] >= MIN_SPACING && distances[i] <= MAX_LENGTH, "station spacing");
            stops[i + 1] = stops[i] + distances[i];
        }
        return build(origin, heading, cars, List.of(Part.straight(stops[distances.length])), stops);
    }

    public static Track build(Pos origin, Heading heading, int cars, List<Part> parts, int... stops) {
        require(origin != null && heading != null, "track origin");
        require(cars >= 1 && cars <= MAX_CARS, "car count");
        require(stops != null && stops.length >= 2 && stops.length <= 4 && stops[0] == 0, "stops");
        for (int i = 1; i < stops.length; i++) {
            require(stops[i] <= MAX_LENGTH && stops[i] >= stops[i - 1] + MIN_SPACING, "station spacing");
        }
        require(parts != null && !parts.isEmpty() && parts.size() <= MAX_LENGTH, "track parts");
        // Segment boundaries are construction details; they must not inhibit boost.
        var merged = new ArrayList<Part>();
        int distance = 0;
        for (Part p : parts) {
            require(p != null && (distance + p.length) <= MAX_LENGTH, "track too long");
            distance += p.length;
            if (p.shape == Shape.STRAIGHT && !merged.isEmpty() && merged.getLast().shape == Shape.STRAIGHT) {
                merged.set(merged.size() - 1, Part.straight(merged.getLast().length + p.length));
            } else merged.add(p);
        }
        require(distance == stops[stops.length - 1], "last stop mileage");
        return new Track(origin, heading, cars, List.copyOf(merged), stops.clone());
    }

    private Track(Pos origin, Heading heading, int cars, List<Part> parts, int[] stops) {
        this.origin = origin;
        this.heading = heading;
        this.cars = cars;
        this.stops = stops;
        this.parts = parts;
        var spans = new ArrayList<Segment>();
        var bed = new Corridor();
        int tail = PITCH * cars + 3;
        Pos start = origin.along(heading, -tail);
        spans.add(new Segment(start, heading, Part.straight(tail), -tail));
        for (int i = -tail; i <= 0; i++) bed.add(origin.along(heading, i), heading, false, 0);
        int mile = 0, previousSpecialEnd = -6;
        Pos pos = origin;
        Heading face = heading;
        for (Part p : parts) {
            if (p.shape != Shape.STRAIGHT) {
                require(mile - previousSpecialEnd >= 6, "six straight cells between curves/grades");
                for (int stop : stops) {
                    // A special segment contributes (start, end] new cells.
                    // Reserve three ordinary cells on each side, outside the station.
                    require(mile >= stop + 2 + 3 || mile + p.length <= stop - tail - 4,
                            "station or transition on curve/grade");
                }
                previousSpecialEnd = mile + p.length;
            }
            spans.add(new Segment(pos, face, p, mile));
            for (Pos cell : p.cells(pos, face)) {
                int otherY = p.grade() ? (cell.y == pos.y ? (p.shape == Shape.UP ? 1 : -1) : pos.y - cell.y) : 0;
                bed.add(cell, face, p.curve(), otherY);
            }
            pos = p.end(pos, face);
            face = p.exit(face);
            mile += p.length;
        }
        spans.add(new Segment(pos, face, Part.straight(2), mile));
        for (int i = 1; i <= 2; i++) bed.add(pos.along(face, i), face, false, 0);
        segments = List.copyOf(spans);
        rails = List.copyOf(bed.rails);
        var placed = new ArrayList<Rail>(rails.size());
        placed.add(new Rail(start, heading.opposite(), Shape.STRAIGHT, 0, true));
        for (Segment span : spans) {
            for (int j = 0; j < span.part.blocks(); j++) {
                int i = placed.size();
                placed.add(new Rail(rails.get(i), span.heading, span.part.shape,
                        span.part.shape == Shape.STRAIGHT ? 0 : j, i == rails.size() - 1));
            }
        }
        layout = List.copyOf(placed);
        supports = Collections.unmodifiableSet(bed.supports);
        bed.air.removeAll(bed.rails);
        bed.air.removeAll(bed.supports);
        clearance = Collections.unmodifiableSet(bed.air);
        var sites = new ArrayList<Pos>();
        var facings = new ArrayList<Heading>();
        for (int stop : stops) {
            var s = segment(stop);
            sites.add(s.origin.along(s.heading, stop - s.start));
            facings.add(s.heading);
        }
        markers = List.copyOf(sites);
        headings = List.copyOf(facings);
        journeys = new Journey[stops.length - 1][4];
        for (int i = 0; i < stops.length - 1; i++) {
            for (int level = 0; level < 4; level++) {
                journeys[i][level] = new Journey(stops[i], stops[i + 1], spans, level);
            }
        }
    }

    /** Built once. Neighbouring samples of one turn overlap by design. */
    private static final class Corridor {
        final LinkedHashSet<Pos> rails = new LinkedHashSet<>();
        final LinkedHashSet<Pos> supports = new LinkedHashSet<>();
        final LinkedHashSet<Pos> air = new LinkedHashSet<>();
        final HashMap<Pos, Integer> first = new HashMap<>();

        void add(Pos p, Heading face, boolean curve, int otherY) {
            if (!rails.add(p)) throw new IllegalArgumentException("duplicate beam at " + p);
            if (supports.contains(p)) throw new IllegalArgumentException("beam in support at " + p);
            Pos under = p.above(-1);
            if (rails.contains(under)) throw new IllegalArgumentException("support on beam at " + under);
            supports.add(under);
            mark(under, false);
            // A curve uses both axes. A ramp reserves the full swept height of
            // both levels, including the step which is a support at high end.
            int spread = curve ? 2 : 1;
            int minY = Math.min(0, otherY), maxY = 3 + Math.max(0, otherY);
            for (int along = curve ? -2 : 0; along <= (curve ? 2 : 0); along++) {
                for (int side = -spread; side <= spread; side++) {
                    Pos column = p.along(face, along).along(face.right(), side);
                    for (int y = minY; y <= maxY; y++) mark(column.above(y), true);
                }
            }
        }

        private void mark(Pos cell, boolean clear) {
            Integer firstIndex = first.putIfAbsent(cell, rails.size());
            // The width-five envelope can cover at most eight steps of one
            // monotone Manhattan arc. A later visit is a different piece of track.
            if (firstIndex != null && rails.size() - firstIndex > 8) {
                throw new IllegalArgumentException("overlapping corridor at " + cell);
            }
            if (clear) air.add(cell);
        }
    }

    public Pos origin() { return origin; }
    public Heading heading(int station) { return headings.get(station); }
    public int stations() { return stops.length; }
    public int stop(int station) { return stops[station]; }
    public int length() { return stops[stops.length - 1]; }
    public int cars() { return cars; }
    public List<Part> parts() { return parts; }
    public List<Pos> rails() { return rails; }
    public List<Rail> layout() { return layout; }
    public Set<Pos> supports() { return supports; }
    public Set<Pos> clearance() { return clearance; }

    public Pos marker(int station, int car) {
        require(car >= 0 && car <= cars, "car index");
        return markers.get(station).along(heading(station), -PITCH * car);
    }

    public Pos station(int station, int car, boolean right) {
        return marker(station, car).along(heading(station).right(), right ? 2 : -2);
    }

    public Pose pose(double mile) {
        require(Double.isFinite(mile) && mile >= -PITCH * cars - 3 && mile <= length() + 2, "mile");
        return segment(mile).pose(mile);
    }

    private Segment segment(double mile) {
        int lo = 0, hi = segments.size();
        while (lo + 1 < hi) {
            int mid = (lo + hi) >>> 1;
            if (segments.get(mid).start <= mile) lo = mid;
            else hi = mid;
        }
        return segments.get(lo);
    }

    /** Each interval is indexed by the station with the lower mileage. */
    public Journey journey(int interval, int speedTier) {
        require(interval >= 0 && interval < journeys.length && speedTier >= 0 && speedTier <= 3,
                "interval or speed tier");
        return journeys[interval][speedTier];
    }

    public int segmentCost(int interval, int ks) {
        require(interval >= 0 && interval < stations() - 1 && ks >= 0 && ks <= 3, "interval or fee tier");
        int price = (16 + 4 * cars) * (stops[interval + 1] - stops[interval]) + 512;
        return (price * (10 - ks) + 9) / 10;
    }

    public int roundTripCost(int ks) {
        int sum = 0;
        for (int i = 0; i < stops.length - 1; i++) sum += 2 * segmentCost(i, ks);
        return sum;
    }

    /** Mileage and elapsed ticks are measured from the lower station of a segment. */
    public record Boost(int start, int length, int startTick, int n) {
        public double peak() { return (length - 10.0) / n; }
        public int ticks() { return n + 20; }
        public int saved() { return length * 2 - ticks(); }

        private double position(double t) {
            if (t > n) {
                double remaining = ticks() - t;
                return length - (.5 * remaining + (peak() - .5) * remaining * remaining / 40);
            }
            if (t < 20) return .5 * t + (peak() - .5) * t * t / 40;
            return 5 + peak() * (t - 10);
        }
    }

    /** Immutable time law, shared by both directions and reconstructed on reload. */
    public static final class Journey {
        private final int start, end, ticks;
        private final List<Boost> boosts;

        private Journey(int start, int end, List<Segment> spans, int tier) {
            this.start = start;
            this.end = end;
            int saved = 0;
            var list = new ArrayList<Boost>();
            if (tier > 0) {
                int cursor = start + 48;
                for (Segment s : spans) {
                    if (s.part.shape == Shape.STRAIGHT || s.end() < start || s.start > end) continue;
                    int limit = Math.min(end - 48, s.start - 48);
                    saved += addWindow(list, cursor, limit, start, saved, tier);
                    cursor = Math.max(cursor, s.end() + 48);
                }
                saved += addWindow(list, cursor, end - 48, start, saved, tier);
            }
            boosts = List.copyOf(list);
            ticks = 2 * (end - start) + 20 - saved;
        }

        private static int addWindow(ArrayList<Boost> list, int a, int b, int origin, int saved, int tier) {
            int length = b - a;
            if (length < 64) return 0;
            int numerator = tier == 1 ? 11 : tier == 2 ? 5 : 3;
            int denominator = tier == 1 ? 20 : tier == 2 ? 8 : 4;
            int n = ((length - 10) * denominator + numerator - 1) / numerator;
            var window = new Boost(a, length, 2 * (a - origin) + 10 - saved, n);
            list.add(window);
            return window.saved();
        }

        public int start() { return start; }
        public int end() { return end; }
        public int ticks() { return ticks; }
        public List<Boost> boosts() { return boosts; }

        /** Absolute mileage. Evaluate one closed form per sample, without accumulating float drift. */
        public double mile(double elapsed, boolean reverse) {
            require(Double.isFinite(elapsed) && elapsed >= 0 && elapsed <= ticks, "elapsed ticks");
            double t = reverse ? ticks - elapsed : elapsed;
            if (t <= 20) return start + t * t / 80;
            if (ticks - t <= 20) return end - (ticks - t) * (ticks - t) / 80;
            int saved = 0;
            for (int i = 0; i < boosts.size(); i++) {
                Boost window = boosts.get(i);
                if (t < window.startTick) break;
                if (t <= window.startTick + window.ticks()) {
                    return window.start + window.position(t - window.startTick);
                }
                saved += window.saved();
            }
            return start + (t + saved) * .5 - 5;
        }
    }

    void writeTo(DataOutput out) throws IOException {
        out.writeInt(origin.x);
        out.writeInt(origin.y);
        out.writeInt(origin.z);
        out.writeByte(heading.ordinal());
        out.writeByte(cars);
        out.writeByte(stops.length);
        for (int stop : stops) out.writeShort(stop);
        out.writeShort(parts.size());
        for (Part part : parts) {
            out.writeByte(part.shape.ordinal());
            out.writeShort(part.length);
        }
    }

    static Track readFrom(DataInput in) throws IOException {
        Pos origin = new Pos(in.readInt(), in.readInt(), in.readInt());
        int heading = in.readUnsignedByte();
        require(heading < Heading.values().length, "heading");
        int cars = in.readUnsignedByte(), count = in.readUnsignedByte();
        require(count >= 2 && count <= 4, "station count");
        int[] stops = new int[count];
        for (int i = 0; i < count; i++) stops[i] = in.readUnsignedShort();
        int n = in.readUnsignedShort();
        require(n > 0 && n <= MAX_LENGTH, "part count");
        var parts = new ArrayList<Part>(n);
        for (int i = 0; i < n; i++) {
            int ordinal = in.readUnsignedByte();
            require(ordinal < Shape.values().length, "shape");
            parts.add(new Part(Shape.values()[ordinal], in.readUnsignedShort()));
        }
        return build(origin, Heading.values()[heading], cars, parts, stops);
    }

    private static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }
}
