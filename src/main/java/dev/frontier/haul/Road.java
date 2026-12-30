package dev.frontier.haul;

import dev.frontier.core.IndustryLedger;
import dev.frontier.haul.engine.*;
import dev.frontier.remote.RemoteWorks;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

import static dev.frontier.haul.Beam.*;
import static dev.frontier.haul.Yard.require;

/** Persistent line identity plus a derived, per-chunk spatial index.
 * The Train is the sole live owner of cargo and energy. */
final class Road {
    final Yard yard;
    final UUID id;
    final Site home;
    final Train train;
    final Track track;
    final int sideMask;
    final Map<Long,Long> claims = new LinkedHashMap<>();
    final Map<Long,List<BlockPos>> footprint = new LinkedHashMap<>();
    final Set<Long> damaged = new HashSet<>();
    final Map<BlockPos,Track.Rail> rails = new HashMap<>();
    final Map<BlockPos,Site> stations = new LinkedHashMap<>();
    final Set<BlockPos> supports = new HashSet<>();
    final List<FreightPort> gates = new ArrayList<>();
    final CompoundTag tag;
    long clock, revision;
    boolean drain, allowed;
    int lastAdmission;
    String fault = "";
    BlockPos overhead;

    static Road plan(Yard yard, Site home) {
        return plan(yard,home,home);
    }

    /** Trace the actual station; a saved manifest is never a replacement site. */
    static Road plan(Yard yard, Site home, Site manifest) {
        Consist.check(yard.server,home.team,manifest.cars,manifest.ks);
        Alignment a = Alignment.trace(yard,home);
        var train = Preset.train(a.track(),home,manifest);
        int mask = 0;
        for (int s=0; s<a.sides().size(); s++) if (a.sides().get(s)) mask |= 1<<s;
        Road road = new Road(yard,UUID.randomUUID(),home,train,mask,new CompoundTag(),false);
        road.claims.putAll(road.scanClaims());
        yard.checkLimits(road);
        road.inspectLoaded();
        return road;
    }

    private Road(Yard yard, UUID id, Site home, Train train, int sides, CompoundTag tag, boolean restoring) {
        this.yard = yard;
        this.id = id;
        this.home = home;
        this.train = train;
        this.track = train.track();
        this.sideMask = sides;
        this.tag = tag;
        require(home.motor!=null && home.head && (sides>>track.stations())==0,"stale");
        for (var rail : track.layout()) {
            var p = block(rail.pos());
            var m = yard.marks.get(p);
            require(m!=null && m.team().equals(home.team) && m.matches(rail),"broken",p.toShortString());
            rails.put(p,rail);
            index(p);
        }
        for (var support : track.supports()) { supports.add(block(support)); index(block(support)); }
        for (var clear : track.clearance()) index(block(clear));
        var stamps = tag.getList("Stamps",Tag.TAG_INT_ARRAY);
        for (int s=0; s<track.stations(); s++) {
            boolean right = (sides & 1<<s)!=0;
            Direction forward = face(track.heading(s));
            Direction side = right ? forward.getClockWise() : forward.getCounterClockWise();
            for (int c=0; c<=track.cars(); c++) {
                var p = block(track.station(s,c,right));
                var site = yard.sites.get(p);
                require(site!=null && site.team.equals(home.team) && site.head==(c==0)
                        && site.face==(c==0?forward:side.getOpposite()) && site.generation==home.generation
                        && site.road==null && site.bound==restoring && (s!=0 || c!=0 || site==home),"site",p.toShortString(),c);
                if (restoring) require(stations.size()<stamps.size()
                        && site.stamp.equals(NbtUtils.loadUUID(stamps.get(stations.size()))),"stale");
                if (c>0) Preset.checkPort(train,s,c,site);
                require(!stations.containsKey(p) && !track.clearance().contains(cell(p))
                        && !rails.containsKey(p) && !supports.contains(p) && (site==home || site.motor==null),"ambiguous");
                stations.put(p,site);
                index(p);
                if (s==0 || c!=0) gates.add(new FreightPort(this,p,s,c,side));
            }
        }
    }

    private void index(BlockPos p) {
        require(!yard.occupied.containsKey(p) && !yard.quarantine.contains(p),"occupied",p.toShortString());
        footprint.computeIfAbsent(new ChunkPos(p).toLong(),k->new ArrayList<>()).add(p);
    }

    private Map<Long,Long> scanClaims() {
        var result = new LinkedHashMap<Long,Long>();
        for (var e : footprint.entrySet()) {
            BlockPos p = e.getValue().getFirst();
            require(home.team.equals(IndustryLedger.claim(yard.level,p)),"area",p.toShortString());
            long epoch = IndustryLedger.claimEpoch(yard.level,p);
            require(epoch>0,"area",p.toShortString());
            result.put(e.getKey(),epoch);
            for (var cell : e.getValue()) {
                var m = yard.marks.get(cell);
                var site = stations.get(cell);
                require((m==null || m.epoch()==epoch) && (site==null || site.claim==epoch),"area",cell.toShortString());
                require(yard.level.getWorldBorder().isWithinBounds(cell) && !yard.level.isOutsideBuildHeight(cell),"area",cell.toShortString());
                if (supports.contains(cell))
                    require(!RemoteWorks.protectDrops(yard.level,cell),"occupied",cell.toShortString());
            }
        }
        for (var gate : gates) {
            var external = gate.pos.relative(gate.side);
            require(yard.level.getWorldBorder().isWithinBounds(external),"area",external.toShortString());
            var key = new ChunkPos(external).toLong();
            if (result.containsKey(key)) continue;
            long epoch = IndustryLedger.claimEpoch(yard.level,external);
            require(epoch>0 && home.team.equals(IndustryLedger.claim(yard.level,external)),"area",external.toShortString());
            result.put(key,epoch);
        }
        return result;
    }

    void credentials() {
        require(home.generation==IndustryLedger.epoch(yard.server,home.team) && yard.inspected(this),"stale");
        Consist.check(yard.server,home.team,train.cars(),home.ks);
        for (long key : claims.keySet()) {
            var p = new ChunkPos(key).getWorldPosition();
            if (!claimValid(p)) require(false,"area",p.toShortString());
        }
    }
    boolean claimValid(BlockPos pos) {
        long epoch = claims.getOrDefault(ChunkPos.asLong(pos),0L);
        return epoch>0 && home.team.equals(IndustryLedger.claim(yard.level,pos))
                && epoch==IndustryLedger.claimEpoch(yard.level,pos);
    }

    void inspectLoaded() {
        for (long key : footprint.keySet()) {
            var chunk = yard.proofs.resident(key);
            if (chunk!=null) inspect(chunk);
            else if (!home.bound) yard.proofs.check(this,key);
        }
    }
    void inspect(LevelChunk chunk) {
        var cells = footprint.get(chunk.getPos().toLong());
        if (cells==null) return;
        for (var p : cells) {
            var state = chunk.getBlockState(p);
            var r = rails.get(p);
            var site = stations.get(p);
            boolean ok;
            if (r!=null) {
                var expected = Beam.state(r);
                ok = state==expected || r.end() && state.is(Haul.BEAM.get())
                        && state.getValue(SHAPE)==Shape.STRAIGHT && state.getValue(PART)==0
                        && state.getValue(FACE).getAxis()==expected.getValue(FACE).getAxis();
            } else if (site!=null) {
                ok = site.matches(state) && chunk.getBlockEntity(p) instanceof Station.Shell shell
                        && site.stamp.equals(shell.stamp);
            } else if (supports.contains(p)) ok = state.isFaceSturdy(chunk,p,Direction.UP);
            else ok = state.isAir();
            if (!ok) {
                damaged.add(chunk.getPos().toLong());
                if (home.bound) {
                    allowed = false;
                    if (fault.isEmpty()) freeze(Component.translatable("haul.broken",p.toShortString()).getString());
                    else save();
                }
                require(false,"broken",p.toShortString());
            }
        }
    }

    void bind(boolean initial) {
        // A preview can differ from the draft. A live or restored line cannot.
        require(home.cars.equals(train.cars()) && train.ks()==home.ks && train.boost()==home.boost
                && train.emptyRuns()==home.emptyRuns,"stale");
        for (int i=0;i<2*track.stations()-2;i++) require(train.deadline(i)==home.deadline,"stale");
        for (var e : footprint.entrySet()) {
            yard.byChunk.computeIfAbsent(e.getKey(),k->new LinkedHashSet<>()).add(this);
            for (BlockPos p : e.getValue()) yard.occupied.put(p,this);
        }
        for (var site : stations.values()) {
            site.road = this;
            site.bound = true;
            if (initial) yard.store(site);
        }
        for (var port : gates) yard.ports.put(port.pos,port);
        yard.roads.put(id,this);
        if (initial) {
            tag.putUUID("World",IndustryLedger.world(yard.server));
            tag.putUUID("Motor",home.motor);
            tag.putLong("Home",home.pos.asLong());
            tag.putInt("Sides",sideMask);
            var stamps = new ListTag();
            stations.values().forEach(site->stamps.add(NbtUtils.createUUID(site.stamp)));
            tag.put("Stamps",stamps);
            tag.putLongArray("Places",stations.keySet().stream().mapToLong(BlockPos::asLong).toArray());
            tag.putLongArray("Path",rails.keySet().stream().mapToLong(BlockPos::asLong).toArray());
            yard.section(home.team,"Roads").put(id.toString(),tag);
            saveClaims();
            save();
        }
    }

    void saveClaims() {
        var n = new CompoundTag();
        claims.forEach((pos,epoch)->n.putLong(pos.toString(),epoch));
        tag.put("Claims",n);
    }

    static Road restore(Yard yard, UUID team, UUID id, CompoundTag tag) {
        var home = yard.sites.get(BlockPos.of(tag.getLong("Home")));
        require(home!=null && home.team.equals(team) && tag.getUUID("World").equals(IndustryLedger.world(yard.server))
                && tag.getUUID("Motor").equals(home.motor),"stale");
        Train train = Train.load(tag.getByteArray("Engine"));
        Road road = new Road(yard,id,home,train,tag.getInt("Sides"),tag,true);
        var claims = tag.getCompound("Claims");
        for (String key : claims.getAllKeys()) road.claims.put(Long.parseLong(key),claims.getLong(key));
        require(road.claims.keySet().containsAll(road.footprint.keySet()),"stale");
        for (var g : road.gates) require(road.claims.containsKey(new ChunkPos(g.pos.relative(g.side)).toLong()),"stale");
        road.clock = tag.getLong("Tick");
        road.revision = tag.getLong("Revision");
        road.drain = tag.getBoolean("Drain");
        road.fault = tag.getString("Fault");
        for (long key : tag.getLongArray("Damaged")) road.damaged.add(key);
        require(road.footprint.keySet().containsAll(road.damaged),"stale");
        if (tag.contains("Overhead")) {
            road.overhead = BlockPos.of(tag.getLong("Overhead"));
            require(train.paused() && train.phase()==Train.Phase.SERVICE && road.gates.stream().anyMatch(
                    g->g.pos.equals(road.overhead) && g.car>0 && g.station==train.station()
                            && train.cars().get(g.car-1).kind()==Train.Kind.TANK
                            && train.port(g.station,g.car)==Train.Port.OUTPUT),"stale");
        }
        require(road.clock>=train.clock() && road.clock>=0 && road.revision>=0
                && (!road.drain || train.parked()),"stale");
        return road;
    }
    void save() {
        tag.putByteArray("Engine",train.save());
        tag.putLong("Tick",clock);
        tag.putLong("Revision",revision);
        tag.putBoolean("Drain",drain);
        tag.putString("Fault",fault);
        if (damaged.isEmpty()) tag.remove("Damaged");
        else tag.putLongArray("Damaged",damaged.stream().mapToLong(Long::longValue).toArray());
        if (overhead==null) tag.remove("Overhead"); else tag.putLong("Overhead",overhead.asLong());
        IndustryLedger.dirty(yard.server);
    }

    void freeze(String reason) {
        allowed = false;
        if (fault.isEmpty()) {
            fault = reason;
            revision++;
            save();
            yard.resync = true;
        }
    }
    void release() {
        require(Consist.empty(train) && overhead==null,"nonempty");
        credentials();
        inspectLoaded();
        allowed = false;
        for (var e : footprint.entrySet()) {
            var set = yard.byChunk.get(e.getKey());
            set.remove(this);
            if (set.isEmpty()) yard.byChunk.remove(e.getKey());
            for (var p : e.getValue()) yard.occupied.remove(p,this);
        }
        for (var site : stations.values()) {
            site.road = null;
            site.bound = false;
            yard.store(site);
        }
        for (var gate : gates) yard.ports.remove(gate.pos,gate);
        yard.roads.remove(id);
        yard.section(home.team,"Roads").remove(id.toString());
        yard.refreshStops(this,null);
        yard.resync = true;
        IndustryLedger.dirty(yard.server);
    }

    void advance() {
        if (train.paused() || overhead!=null) return;
        var old = train.phase();
        if (old==Train.Phase.IDLE && !train.running()) return;
        train.tick(clock);
        if (train.phase()!=old) yard.resync = true;
        save();
    }
    List<HaulView.Body> picture() {
        List<HaulView.Body> bodies = new ArrayList<>();
        float door = switch (train.phase()) {
            case OPENING -> train.elapsed()/20f;
            case SERVICE -> 1f;
            case CLOSING -> 1f-train.elapsed()/20f;
            default -> 0f;
        };
        for (int c=0; c<=track.cars(); c++) {
            Track.Pose p = train.pose(c);
            int n = train.traction(), cap = 256000;
            String kind = "motor";
            if (c!=0) {
                var car = train.cars().get(c-1);
                kind = car.kind().name().toLowerCase(Locale.ROOT);
                n = cap = 0;
                for (int g=0; g<car.groups().size(); g++) {
                    n += train.cargo(c,g);
                    cap += Consist.capacity(car.kind(),car.groups().get(g));
                }
            }
            bodies.add(new HaulView.Body(id,c,track.cars(),kind,p.x(),p.y(),p.z(),(float)p.yaw(),(float)p.pitch(),
                    n==0?0:n*4<=cap?1:n*4<cap*3?2:3,train.reverse(),!allowed || train.paused() || train.blockedTicks()>=200,door));
        }
        return bodies;
    }
}
