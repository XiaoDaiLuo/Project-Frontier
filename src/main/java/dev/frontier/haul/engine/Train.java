package dev.frontier.haul.engine;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

import static dev.frontier.haul.engine.Freight.Access;

/**
 * A single server-thread train, including the manifest and both ends of each
 * shipment. One call to tick per admitted team clock. The adapter owns proofs
 * of physical identity and permissions, never a second spendable inventory.
 */
public final class Train {
    public static final String FE = "frontier:fe";
    public static final int TANK_MB = 32_000, CELL_FE = 2_048_000, TRACTION_FE = 256_000;
    public static final int BLOCKED_ALERT = 200;
    private static final int DOORS = 20;
    private static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+");
    private static final Set<String> FLUIDS = Set.of("minecraft:water", "frontier:petroleum",
            "frontier:distillate", "frontier:brine");
    private static final Set<String> EXCLUDED = Set.of(FE, "minecraft:air", "frontier:accumulator",
            "frontier:matrix_bank", "frontier:fluid_canister", "frontier:flight_record",
            "frontier:ark", "frontier:dispatch_chip", "frontier:process_card", "frontier:tank",
            "minecraft:bundle", "minecraft:shulker_box");

    public enum Kind { DRY, TANK, POWER }
    public enum Phase { IDLE, OPENING, SERVICE, CLOSING, MOVING }
    public enum Port { CLOSED, INPUT, OUTPUT }

    /** Visit numbers run A, B, C, B on a three-stop route, then wrap to A. */
    public record Group(String key, int from, int to, int target, int reserve, int slots, int stackLimit) {
        public Group {
            require(key != null && key.length() <= 256 && ID.matcher(key).matches(), "invalid cargo id");
            require(from >= 0 && from < 6 && to >= 0 && to < 6 && from != to, "visit");
            require(target > 0 && target <= CELL_FE && reserve >= 0 && reserve < CELL_FE, "quantity");
            require(slots > 0 && slots <= 12 && stackLimit > 0 && stackLimit <= 64, "slot limits");
        }
    }

    public record Car(UUID id, Kind kind, List<Group> groups) {
        public Car {
            require(id != null && kind != null && groups != null && !groups.isEmpty()
                    && groups.size() <= (kind == Kind.DRY ? 4 : 1), "invalid car");
            var destinations = new HashSet<String>();
            int slots = 0;
            for (var g : groups) {
                require(g != null, "missing group");
                require(kind == Kind.DRY || (g.slots == 1 && g.stackLimit == 1), "single bulk compartment");
                switch (kind) {
                    case DRY -> {
                        require(!EXCLUDED.contains(g.key) && !FLUIDS.contains(g.key)
                                && !g.key.startsWith("frontier:seal_") && !g.key.endsWith("_shulker_box"),
                                "ineligible dry item");
                        slots += g.slots;
                        require(destinations.add(g.key + "@" + g.from + ">" + g.to), "duplicate shipment");
                    }
                    case TANK -> require(FLUIDS.contains(g.key), "unsupported fluid");
                    case POWER -> require(FE.equals(g.key), "invalid energy");
                }
            }
            require(slots <= 12, "more than twelve slots");
            groups = List.copyOf(groups);
        }
    }

    private Track track;
    private Freight freight;
    private int[] deadlines;
    private int ks;
    private boolean boost, emptyRuns;
    private final Freight.Gate homeGate = new Freight.Gate(256, 1);
    private int traction, home;
    private Phase phase = Phase.IDLE;
    private boolean running, paused, stopLoop, stopNext, terminal, sealed;
    private int visit, elapsed, service;
    private long loops, spent, departures;
    private long lastTick = -1, clock = -1;

    public Train(Track track, List<Car> cars) {
        require(track != null, "track");
        install(track, new Freight(track, cars));
    }

    private void install(Track route, Freight manifest) {
        track = route;
        freight = manifest;
        deadlines = new int[2 * (route.stations() - 1)];
        java.util.Arrays.fill(deadlines, 600);
    }

    /** Replace the physical formation only after the adapter has verified all station signatures. */
    public void reform(Track route, List<Car> cars) {
        check(parked() && freight.empty(), "park at home and empty all cargo before reforming");
        require(route != null && route.origin().equals(track.origin()) && route.heading(0) == track.heading(0),
                "home marker cannot move");
        var next = new Freight(route, cars);
        for (var w : next.wagons) {
            if (clock >= 0) {
                // A newly signed formation cannot reset a port's budget on
                // the tick of its final drain, even when car order changed.
                for (var port : w.ports) port.apply(clock, port.rate, Access.DRAIN);
            }
            for (var old : freight.wagons) {
                if (old.car.id.equals(w.car.id)) {
                    require(old.car.kind == w.car.kind, "car type cannot change");
                    for (var lane : w.lanes) {
                        for (var previous : old.lanes) {
                            if (lane.plan.equals(previous.plan)) lane.delivered = previous.delivered;
                        }
                    }
                }
            }
        }
        install(route, next);
    }

    public void configure(int deadline, int ks, boolean boost, boolean emptyRuns) {
        check(parked(), "park before changing plan");
        require(validDeadline(deadline) && ks >= 0 && ks <= 3, "train configuration");
        java.util.Arrays.fill(deadlines, deadline);
        this.ks = ks;
        this.boost = boost && ks != 0;
        this.emptyRuns = emptyRuns;
    }

    public void setDeadline(int atVisit, int ticks) {
        check(parked(), "park before changing deadlines");
        require(atVisit >= 0 && atVisit < deadlines.length && validDeadline(ticks), "deadline");
        deadlines[atVisit] = ticks;
    }

    private static boolean validDeadline(int ticks) {
        return ticks == 100 || ticks == 200 || ticks == 600 || ticks == 1200;
    }

    public void start(boolean singleLoop) {
        check(parked(), "already started");
        running = true;
        stopLoop = singleLoop;
    }

    public void stopAfterLoop() {
        check(running, "not running");
        if (phase == Phase.IDLE) park(true);
        else stopLoop = true;
    }

    public void stopAtNext() {
        check(running, "not running");
        if (phase == Phase.IDLE) park(true);
        else stopNext = true;
    }

    public void pause() {
        check(running && !paused, "not running or already paused");
        paused = true;
    }

    public void resume() {
        check(running && paused, "not paused");
        paused = false;
    }

    public void seal() {
        check(phase == Phase.SERVICE && running && !paused, "not loading");
        sealed = true;
    }

    public int input(long now, int station, int car, String key, int amount, boolean simulate) {
        return exchange(now, station, car, key, amount, simulate, Access.INPUT);
    }

    public int output(long now, int station, int car, String key, int amount, boolean simulate) {
        return exchange(now, station, car, key, amount, simulate, Access.OUTPUT);
    }

    public int drainHome(long now, int amount, boolean simulate) {
        return exchange(now, 0, 0, FE, amount, simulate, Access.DRAIN);
    }

    public int drainBuffer(long now, int station, int car, String key, int amount, boolean simulate) {
        if (car == 0) return 0;
        return exchange(now, station, car, key, amount, simulate, Access.DRAIN);
    }

    private int exchange(long now, int station, int car, String key, int amount, boolean simulate, Access access) {
        if (amount <= 0 || now < 0 || now < clock || car < 0 || car > track.cars()
                || station < 0 || station >= track.stations() || key == null) return 0;
        if (access == Access.DRAIN) {
            // Authorised maintenance uses exactly one endpoint, never the train inventory.
            if (!parked() && !(paused && phase == Phase.SERVICE && station == station()
                    && car > 0 && port(station, car) == Port.OUTPUT)) return 0;
        } else if (paused) return 0;

        int moved;
        if (car == 0) {
            if (station != 0 || !FE.equals(key) || access == Access.OUTPUT) return 0;
            moved = Math.min(amount, homeGate.allowance(now, access));
            if (access == Access.INPUT) {
                moved = Math.min(moved, TRACTION_FE - home);
                if (!simulate) home += moved;
            } else {
                moved = Math.min(moved, home + traction);
                if (!simulate) {
                    int fromHome = Math.min(moved, home);
                    home -= fromHome;
                    traction -= moved - fromHome;
                }
            }
            if (moved != 0 && !simulate) homeGate.apply(now, moved, access);
        } else {
            moved = freight.wagons[car - 1].exchange(now, station, key, amount, simulate, access);
        }
        if (moved != 0 && !simulate) clock = now;
        return moved;
    }

    /** Returns true if the operative state advanced. Clock jumps never confer extra work. */
    public boolean tick(long now) {
        if (now < 0 || now < clock || now <= lastTick) return false;
        clock = lastTick = now;
        if (!running || paused) return false;
        if (phase == Phase.IDLE) {
            if (!emptyRuns && !freight.hasTrip(now, false) && !freight.owes(0)) return false;
            beginStop(false);
        }
        switch (phase) {
            case OPENING -> {
                if (++elapsed == DOORS) {
                    elapsed = 0;
                    phase = Phase.SERVICE;
                    // A through stop spends exactly forty ticks behind the doors.
                    if (!freight.wants(visit)) sealed = true;
                    checkDeparture(now);
                }
            }
            case SERVICE -> serve(now);
            case CLOSING -> {
                if (++elapsed == DOORS) {
                    if (terminal) park(stopLoop);
                    else depart();
                }
            }
            case MOVING -> {
                if (++elapsed == journey().ticks()) arrive(now);
            }
            default -> throw new IllegalStateException("idle transition");
        }
        return true;
    }

    private void beginStop(boolean unloadOnly) {
        phase = Phase.OPENING;
        terminal = unloadOnly;
        sealed = unloadOnly;
        elapsed = service = 0;
    }

    private void serve(long now) {
        service = increment(service);
        if (visit == 0 && !terminal) {
            int amount = Math.min(256, Math.min(home, Math.max(0, roundTripCost() - traction)));
            home -= amount;
            traction += amount;
        }
        for (var w : freight.wagons) w.serve(visit, sealed, now);
        if (service >= deadlines[visit] || !freight.wants(visit)) sealed = true;
        checkDeparture(now);
    }

    private void checkDeparture(long now) {
        if (!sealed || freight.owes(visit)) return;
        // Do not charge an extra cycle merely to finish unloading at home.
        if (visit == 0 && !emptyRuns && !freight.hasTrip(now, true)) terminal = true;
        if (!terminal && visit == 0 && traction < roundTripCost()) return;
        phase = Phase.CLOSING;
        elapsed = 0;
    }

    private void depart() {
        int cost = track.segmentCost(interval(), ks);
        check(traction >= cost, "missing traction reserve");
        // The endpoint adapter must revalidate all physical and authority proofs before this tick.
        long next = Math.incrementExact(departures);
        spent = Math.addExact(spent, cost);
        departures = next;
        traction -= cost;
        phase = Phase.MOVING;
        elapsed = service = 0;
        sealed = false;
    }

    private void arrive(long now) {
        visit = (visit + 1) % deadlines.length;
        if (visit == 0) {
            loops = Math.incrementExact(loops);
            boolean canContinue = !stopLoop && (emptyRuns || freight.hasTrip(now, false));
            if (!canContinue && !freight.owes(0)) {
                park(stopLoop || stopNext);
                return;
            }
            beginStop(!canContinue);
        } else beginStop(false);
        if (stopNext) {
            paused = true;
            stopNext = false;
        }
    }

    private void park(boolean stop) {
        phase = Phase.IDLE;
        elapsed = service = 0;
        running = !stop;
        terminal = sealed = paused = stopLoop = stopNext = false;
    }

    public Track track() { return track; }
    public List<Car> cars() { return freight.cars; }
    public Phase phase() { return phase; }
    public boolean running() { return running; }
    public boolean paused() { return paused; }
    public boolean parked() { return phase == Phase.IDLE && !running; }
    public boolean readyToRetire() { return parked() && home == 0 && traction == 0 && freight.empty(); }
    public boolean singleLoop() { return stopLoop; }
    public boolean stoppingNext() { return stopNext; }
    public boolean reverse() { return visit >= track.stations() - 1; }
    public int visit() { return visit; }
    public int station() { return physical(visit, deadlines.length); }
    public int nextStation() { return station() + (reverse() ? -1 : 1); }
    public int elapsed() { return elapsed; }
    public int serviceTicks() { return service; }
    public int deadline() { return deadlines[visit]; }
    public int deadline(int v) { return deadlines[v]; }
    public int ks() { return ks; }
    public boolean boost() { return boost; }
    public boolean emptyRuns() { return emptyRuns; }
    public boolean sealed() { return sealed; }
    public long loops() { return loops; }
    public long departures() { return departures; }
    public long spentFE() { return spent; }
    /** Latest time with a successful transfer or tick. Never advance an adapter clock from a snapshot. */
    public long clock() { return clock; }
    public int traction() { return traction; }
    public int homeFE() { return home; }
    public int roundTripCost() { return track.roundTripCost(ks); }
    public int interval() { return Math.min(station(), nextStation()); }
    public Track.Journey journey() { return track.journey(interval(), boost ? ks : 0); }

    public double mile() {
        return phase == Phase.MOVING ? journey().mile(elapsed, reverse()) : track.stop(station());
    }

    public Track.Pose pose(int car) {
        require(car >= 0 && car <= track.cars(), "car index");
        return track.pose(mile() - car * Track.PITCH);
    }

    public Port port(int station, int car) {
        if (station < 0 || station >= track.stations() || car < 0 || car > track.cars()) return Port.CLOSED;
        if (car == 0) return station == 0 ? Port.INPUT : Port.CLOSED;
        for (var lane : freight.wagons[car - 1].lanes) {
            if (lane.source == station) return Port.INPUT;
            if (lane.destination == station) return Port.OUTPUT;
        }
        return Port.CLOSED;
    }

    public int buffer(int station, int car, int group) {
        if (car == 0) return station == 0 ? home : 0;
        var lane = freight.wagons[car - 1].lanes[group];
        return station == lane.source ? lane.available : station == lane.destination ? lane.received : 0;
    }

    public int cargo(int car, int group) {
        return car == 0 ? traction : freight.wagons[car - 1].lanes[group].aboard;
    }

    public long delivered(int car, int group) { return freight.wagons[car - 1].lanes[group].delivered; }

    public int blockedCar() {
        int best = 0, age = 0;
        for (int i = 0; i < freight.wagons.length; i++) {
            if (freight.wagons[i].blocked > age) {
                best = i + 1;
                age = freight.wagons[i].blocked;
            }
        }
        return best;
    }

    public int blockedTicks() {
        int car = blockedCar();
        return car == 0 ? 0 : freight.wagons[car - 1].blocked;
    }

    public byte[] save() { return TrainRecord.save(this); }
    public static Train load(byte[] bytes) { return TrainRecord.load(bytes); }

    void writeTo(DataOutput out) throws IOException {
        track.writeTo(out);
        for (var car : cars()) {
            out.writeLong(car.id.getMostSignificantBits());
            out.writeLong(car.id.getLeastSignificantBits());
            out.writeByte(car.kind.ordinal());
            out.writeByte(car.groups.size());
            for (var g : car.groups) {
                out.writeUTF(g.key);
                out.writeByte(g.from);
                out.writeByte(g.to);
                out.writeInt(g.target);
                out.writeInt(g.reserve);
                out.writeByte(g.slots);
                out.writeByte(g.stackLimit);
            }
        }
        for (int deadline : deadlines) out.writeShort(deadline);
        out.writeByte(ks);
        int flags = (boost ? 1 : 0) | (emptyRuns ? 2 : 0) | (running ? 4 : 0) | (paused ? 8 : 0)
                | (stopLoop ? 16 : 0) | (stopNext ? 32 : 0) | (terminal ? 64 : 0) | (sealed ? 128 : 0);
        out.writeByte(flags);
        out.writeInt(traction);
        out.writeInt(home);
        out.writeByte(phase.ordinal());
        out.writeByte(visit);
        out.writeInt(elapsed);
        out.writeInt(service);
        out.writeLong(loops);
        out.writeLong(spent);
        out.writeLong(departures);
        out.writeLong(lastTick);
        out.writeLong(clock);
        homeGate.save(out);
        for (var wagon : freight.wagons) wagon.save(out);
    }

    static Train readFrom(DataInput in) throws IOException {
        var track = Track.readFrom(in);
        var cars = new ArrayList<Car>();
        for (int c = 0; c < track.cars(); c++) {
            var id = new UUID(in.readLong(), in.readLong());
            Kind kind = Kind.values()[bounded(in.readUnsignedByte(), 0, Kind.values().length - 1)];
            int n = bounded(in.readUnsignedByte(), 1, 4);
            var groups = new ArrayList<Group>(n);
            for (int g = 0; g < n; g++) {
                groups.add(new Group(in.readUTF(), in.readUnsignedByte(), in.readUnsignedByte(), in.readInt(),
                        in.readInt(), in.readUnsignedByte(), in.readUnsignedByte()));
            }
            cars.add(new Car(id, kind, groups));
        }
        var t = new Train(track, cars);
        for (int v = 0; v < t.deadlines.length; v++) t.setDeadline(v, in.readUnsignedShort());
        t.ks = bounded(in.readUnsignedByte(), 0, 3);
        int flags = in.readUnsignedByte();
        t.boost = (flags & 1) != 0;
        t.emptyRuns = (flags & 2) != 0;
        t.running = (flags & 4) != 0;
        t.paused = (flags & 8) != 0;
        t.stopLoop = (flags & 16) != 0;
        t.stopNext = (flags & 32) != 0;
        t.terminal = (flags & 64) != 0;
        t.sealed = (flags & 128) != 0;
        t.traction = bounded(in.readInt(), 0, TRACTION_FE);
        t.home = bounded(in.readInt(), 0, TRACTION_FE);
        t.phase = Phase.values()[bounded(in.readUnsignedByte(), 0, Phase.values().length - 1)];
        t.visit = bounded(in.readUnsignedByte(), 0, t.deadlines.length - 1);
        t.elapsed = bounded(in.readInt(), 0, t.phase == Phase.MOVING ? t.journey().ticks() - 1 : DOORS - 1);
        t.service = bounded(in.readInt(), 0, Integer.MAX_VALUE);
        t.loops = in.readLong();
        t.spent = in.readLong();
        t.departures = in.readLong();
        t.lastTick = in.readLong();
        t.clock = in.readLong();
        require(t.clock >= -1 && t.clock < Long.MAX_VALUE, "clock");
        timestamp(t.lastTick, t.clock);
        t.homeGate.restore(in, 1, t.clock);
        for (var w : t.freight.wagons) w.restore(in, t.clock);
        t.validate();
        return t;
    }

    private void validate() {
        require(!boost || ks > 0, "missing speed tier");
        require(loops >= 0 && departures >= 0 && loops <= departures / 2
                && spent >= departures && spent <= Long.MAX_VALUE - TRACTION_FE, "accounting");
        require(running || (phase == Phase.IDLE && !paused && !stopLoop && !stopNext), "stopped state");
        require(phase != Phase.IDLE || (visit == 0 && elapsed == 0 && !sealed && !terminal), "idle state");
        require(!terminal || (visit == 0 && phase != Phase.MOVING && sealed), "terminal service");
        require(phase != Phase.SERVICE || (elapsed == 0 && (service < deadline() || sealed)), "service state");
        require(phase != Phase.CLOSING || (sealed && !freight.owes(visit)), "unpaid delivery");
        require(phase != Phase.MOVING || (!sealed && departures > 0 && !freight.owes(visit)), "moving state");
        require(phase == Phase.SERVICE || phase == Phase.CLOSING || service == 0, "stale service clock");
        for (var w : freight.wagons) {
            require(w.blocked == 0 || (phase == Phase.SERVICE && w.owes(visit) && w.blocked <= service),
                    "stale blockage");
        }
        if (visit > 0 || phase == Phase.MOVING || (phase == Phase.CLOSING && !terminal)) {
            int unpaid = 0;
            for (int v = visit + (phase == Phase.MOVING ? 1 : 0); v < deadlines.length; v++) {
                int s = physical(v, deadlines.length);
                int next = physical(v + 1, deadlines.length);
                unpaid += track.segmentCost(Math.min(s, next), ks);
            }
            require(traction >= unpaid, "insufficient reserve for committed trip");
        }
    }

    static int increment(int n) { return n == Integer.MAX_VALUE ? n : n + 1; }
    static int physical(int visit, int visits) { return Math.min(visit, visits - visit); }
    static int bounded(int value, int low, int high) {
        require(value >= low && value <= high, "out of range");
        return value;
    }

    static long timestamp(long value, long ceiling) {
        require(value >= -1 && value <= ceiling, "time out of range");
        return value;
    }

    static void require(boolean ok, String message) {
        if (!ok) throw new IllegalArgumentException(message);
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }
}
