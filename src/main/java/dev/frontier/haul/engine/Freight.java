package dev.frontier.haul.engine;

import java.io.DataInput;
import java.io.DataOutput;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static dev.frontier.haul.engine.Train.*;

/** One manifest owns both endpoints and the in-transit balance of every group. */
final class Freight {
    enum Access { INPUT, OUTPUT, DRAIN }

    static final class Lane {
        final Group plan;
        final int source, destination, capacity;
        int available, aboard, received;
        long delivered;
        // One source and one sink per group. The two ends can change independently
        // on one tick, so do not use a shared "last change" for both balances.
        long sourceTick = -1, sinkTick = -1;
        int sourceNew, sinkNew;

        Lane(Group plan, Kind kind, int visits) {
            this.plan = plan;
            require(plan.from() < visits && plan.to() < visits, "visit outside route");
            source = physical(plan.from(), visits);
            destination = physical(plan.to(), visits);
            require(source != destination, "same physical station");
            capacity = switch (kind) {
                case DRY -> plan.slots() * plan.stackLimit();
                case TANK -> TANK_MB;
                case POWER -> CELL_FE;
            };
            require(plan.reserve() < capacity && plan.target() <= capacity - plan.reserve(), "quota + reserve");
        }

        int offer(long now, boolean electric) {
            int old = available - (sourceTick == now && !electric ? sourceNew : 0);
            return Math.min(plan.target() - aboard, Math.max(0, old - plan.reserve()));
        }

        int move(int visit, int budget, boolean sealed, long now, boolean electric) {
            if (plan.from() == visit && !sealed) {
                int moved = Math.min(budget, offer(now, electric));
                available -= moved;
                aboard += moved;
                if (electric && sourceTick == now) sourceNew = Math.min(sourceNew, available);
                return moved;
            }
            if (plan.to() != visit) return 0;
            int moved = Math.min(budget, Math.min(aboard, capacity - received));
            if (moved > 0) {
                delivered = Math.addExact(delivered, moved);
                aboard -= moved;
                received += moved;
                sinkNew = sinkTick == now ? sinkNew + moved : moved;
                sinkTick = now;
            }
            return moved;
        }

        /** The adapter has already checked the registered key and components. */
        int exchange(int station, Access access, int count, long now, boolean simulate) {
            if (access == Access.INPUT && station == source) {
                int accepted = Math.min(count, capacity - available);
                if (!simulate && accepted > 0) {
                    available += accepted;
                    sourceNew = sourceTick == now ? sourceNew + accepted : accepted;
                    sourceTick = now;
                }
                return accepted;
            }
            if (access == Access.DRAIN && station == source) {
                int drained = Math.min(count, available - (sourceTick == now ? sourceNew : 0));
                if (!simulate) available -= drained;
                return drained;
            }
            if (access != Access.INPUT && station == destination) {
                int sent = Math.min(count, received - (sinkTick == now ? sinkNew : 0));
                if (!simulate) received -= sent;
                return sent;
            }
            return 0;
        }

        void save(DataOutput out) throws IOException {
            out.writeInt(available);
            out.writeInt(aboard);
            out.writeInt(received);
            out.writeLong(delivered);
            out.writeLong(sourceTick);
            out.writeLong(sinkTick);
            out.writeInt(sourceNew);
            out.writeInt(sinkNew);
        }

        void restore(DataInput in, long clock) throws IOException {
            available = bounded(in.readInt(), 0, capacity);
            aboard = bounded(in.readInt(), 0, plan.target());
            received = bounded(in.readInt(), 0, capacity);
            delivered = in.readLong();
            require(delivered >= received && delivered <= Long.MAX_VALUE - capacity, "delivery counter");
            sourceTick = timestamp(in.readLong(), clock);
            sinkTick = timestamp(in.readLong(), clock);
            sourceNew = bounded(in.readInt(), 0, sourceTick == clock ? available : capacity);
            sinkNew = bounded(in.readInt(), 0, sinkTick == clock ? received : capacity);
        }
    }

    /** A physical port may be probed repeatedly; partial writes share a single budget. */
    static final class Gate {
        final int rate, period;
        long at = -1;
        int used, cursor;
        Access last = Access.INPUT;

        Gate(int rate, int period) {
            this.rate = rate;
            this.period = period;
        }

        int allowance(long now, Access access) {
            if (now == at) return access == last ? rate - used : 0;
            return at < 0 || now - at >= period ? rate : 0;
        }

        void apply(long now, int amount, Access access) {
            used = at == now ? used + amount : amount;
            at = now;
            last = access;
        }

        void save(DataOutput out) throws IOException {
            out.writeLong(at);
            out.writeInt(used);
            out.writeByte(cursor);
            out.writeByte(last.ordinal());
        }

        void restore(DataInput in, int groups, long clock) throws IOException {
            at = timestamp(in.readLong(), clock);
            used = bounded(in.readInt(), 0, rate);
            cursor = bounded(in.readUnsignedByte(), 0, groups - 1);
            last = Access.values()[bounded(in.readUnsignedByte(), 0, Access.values().length - 1)];
            require((at == -1) == (used == 0), "port timestamp");
        }
    }

    static final class Wagon {
        final Car car;
        final Lane[] lanes;
        final Gate[] ports;
        int cursor, blocked;

        Wagon(Car car, int stations) {
            this.car = car;
            int visits = 2 * (stations - 1);
            lanes = new Lane[car.groups().size()];
            ports = new Gate[stations];
            var states = new int[stations];
            for (int g = 0; g < lanes.length; g++) {
                var lane = new Lane(car.groups().get(g), car.kind(), visits);
                lanes[g] = lane;
                require(states[lane.source] != -1 && states[lane.destination] != 1, "port cannot reverse");
                states[lane.source] = 1;
                states[lane.destination] = -1;
            }
            for (int s = 0; s < stations; s++) {
                ports[s] = switch (car.kind()) {
                    case DRY -> new Gate(16, 3);
                    case TANK -> new Gate(1000, 4);
                    case POWER -> new Gate(4096, 1);
                };
            }
        }

        int exchange(long now, int station, String key, int amount, boolean simulate, Access access) {
            var gate = ports[station];
            int budget = Math.min(amount, gate.allowance(now, access));
            if (budget == 0) return 0;
            int moved = 0, next = gate.cursor;
            for (int i = 0; i < lanes.length && moved < budget; i++) {
                int g = (gate.cursor + i) % lanes.length;
                var lane = lanes[g];
                if (!lane.plan.key().equals(key)) continue;
                int n = lane.exchange(station, access, budget - moved, now, simulate);
                if (n > 0) {
                    moved += n;
                    next = (g + 1) % lanes.length;
                }
            }
            if (moved != 0 && !simulate) {
                gate.apply(now, moved, access);
                gate.cursor = next;
            }
            return moved;
        }

        boolean owes(int visit) {
            for (var lane : lanes) if (lane.plan.to() == visit && lane.aboard > 0) return true;
            return false;
        }

        boolean wants(int visit) {
            for (var lane : lanes) if (lane.plan.from() == visit && lane.aboard < lane.plan.target()) return true;
            return false;
        }

        void serve(int visit, boolean sealed, long now) {
            int n = 0;
            if (car.kind() == Kind.DRY) {
                // Advance one actual item at a time; unavailable groups never eat a stroke.
                int skipped = 0;
                while (n < 4 && skipped < lanes.length) {
                    int moved = lanes[cursor].move(visit, 1, sealed, now, false);
                    cursor = (cursor + 1) % lanes.length;
                    skipped = moved == 0 ? skipped + 1 : 0;
                    n += moved;
                }
            } else {
                boolean electric = car.kind() == Kind.POWER;
                n = lanes[0].move(visit, electric ? 4096 : 250, sealed, now, electric);
            }
            blocked = n == 0 && owes(visit) ? increment(blocked) : 0;
        }

        void save(DataOutput out) throws IOException {
            out.writeByte(cursor);
            out.writeInt(blocked);
            for (Lane lane : lanes) lane.save(out);
            for (Gate gate : ports) gate.save(out);
        }

        void restore(DataInput in, long clock) throws IOException {
            cursor = bounded(in.readUnsignedByte(), 0, lanes.length - 1);
            blocked = bounded(in.readInt(), 0, Integer.MAX_VALUE);
            for (Lane lane : lanes) lane.restore(in, clock);
            for (Gate gate : ports) gate.restore(in, lanes.length, clock);
        }
    }

    final Wagon[] wagons;
    final List<Car> cars;

    Freight(Track track, List<Car> cars) {
        require(cars != null && cars.size() == track.cars(), "formation length");
        var ids = new HashSet<UUID>();
        wagons = new Wagon[cars.size()];
        for (int i = 0; i < cars.size(); i++) {
            var car = cars.get(i);
            require(car != null && ids.add(car.id()), "duplicate or missing car");
            wagons[i] = new Wagon(car, track.stations());
        }
        this.cars = List.copyOf(cars);
    }

    boolean empty() {
        for (var wagon : wagons) {
            for (var lane : wagon.lanes) {
                if (lane.available != 0 || lane.aboard != 0 || lane.received != 0) return false;
            }
        }
        return true;
    }

    boolean owes(int visit) {
        for (var w : wagons) if (w.owes(visit)) return true;
        return false;
    }

    boolean wants(int visit) {
        for (var w : wagons) if (w.wants(visit)) return true;
        return false;
    }

    boolean hasTrip(long now, boolean closed) {
        for (var w : wagons) {
            for (var lane : w.lanes) {
                if (lane.aboard > 0 && lane.plan.to() != 0) return true;
                if ((!closed || lane.plan.from() != 0) && lane.offer(now, w.car.kind() == Kind.POWER) > 0) return true;
            }
        }
        return false;
    }
}
