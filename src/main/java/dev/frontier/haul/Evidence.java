package dev.frontier.haul;

import dev.frontier.core.IndustryLedger;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

import static dev.frontier.haul.Yard.require;

/** Unregistered alignments are editable. Before they leave memory take a positive
 * clearance proof for just the swept cells. A missing proof requires a new visit.
 * Registered routes instead keep their exclusive, write-protected corridor. */
final class Evidence {
    private final Yard yard;
    private final CompoundTag book;
    private final Map<Long,Set<BlockPos>> nearby = new HashMap<>();

    Evidence(Yard yard) {
        this.yard = yard;
        book = IndustryLedger.global(yard.server,"haulSurvey");
    }

    void index(BlockPos p, boolean add) {
        for (int x=(p.getX()-2)>>4; x<=(p.getX()+2)>>4; x++)
            for (int z=(p.getZ()-2)>>4; z<=(p.getZ()+2)>>4; z++) {
                long key = ChunkPos.asLong(x,z);
                if (add) nearby.computeIfAbsent(key,k->new HashSet<>()).add(p);
                else {
                    var set = nearby.get(key);
                    if (set!=null && set.remove(p) && set.isEmpty()) nearby.remove(key);
                }
            }
    }

    void discard(long chunk) {
        String id = Long.toString(chunk);
        if (book.contains(id)) {
            book.remove(id);
            IndustryLedger.dirty(yard.server);
        }
    }

    boolean tracked(long key) { return nearby.containsKey(key); }

    /** Read-only. On the view-distance fringe the ticket may no longer
     * permit FULL, while the completed LevelChunk is still held and has
     * not fired Unload. Read only that already-completed FULL result on
     * the current holder. No waiting, scheduling or retained chunk reference. */
    LevelChunk resident(long key) {
        var holder = yard.level.getChunkSource().chunkMap.getVisibleChunkIfPresent(key);
        if (holder==null) return null;
        var actual = holder.getChunkIfPresentUnchecked(ChunkStatus.FULL);
        return actual instanceof LevelChunk chunk && chunk.getLevel()==yard.level
                && chunk.getPos().toLong()==key ? chunk : null;
    }

    boolean writable(LevelChunk chunk) {
        var pos = chunk.getPos();
        return yard.level.getChunkSource().getChunkNow(pos.x,pos.z)==chunk
                && yard.level.getChunkSource().hasChunk(pos.x,pos.z);
    }
    List<BlockPos> local(long key) {
        return nearby.getOrDefault(key,Set.of()).stream().filter(p->ChunkPos.asLong(p)==key).toList();
    }

    /** A retired line may have ended in an unloaded chunk. Derive its normal
     * end from the paid rail when the chunk next returns, even after a restart. */
    void resetEnds(LevelChunk chunk) {
        long key = chunk.getPos().toLong();
        for (var p : nearby.getOrDefault(key,Set.of())) {
            if (ChunkPos.asLong(p)!=key || yard.locked(p)) continue;
            var m = yard.marks.get(p);
            if (m==null || m.shape()!=Beam.Shape.STRAIGHT) continue;
            var state = chunk.getBlockState(p);
            if (state.is(Haul.BEAM.get()) && state.getValue(Beam.END) && state.getValue(Beam.SHAPE)==m.shape()
                    && state.getValue(Beam.PART)==m.part() && state.getValue(Beam.FACE).getAxis()==m.facing().getAxis()
                    && m.team().equals(IndustryLedger.claim(yard.level,p))
                    && m.epoch()==IndustryLedger.claimEpoch(yard.level,p))
                yard.level.setBlock(p,state.setValue(Beam.END,false).setValue(Beam.FACE,m.facing()),
                        net.minecraft.world.level.block.Block.UPDATE_CLIENTS);
        }
    }

    void captureLoaded() {
        for (long key : nearby.keySet()) {
            var chunk = resident(key);
            if (chunk!=null) capture(chunk);
        }
    }

    void capture(LevelChunk chunk) {
        long key = chunk.getPos().toLong();
        var cells = nearby.get(key);
        if (cells==null) return;
        discard(key);
        var clear = new HashSet<BlockPos>();
        var verified = new HashSet<BlockPos>();
        CompoundTag stops = new CompoundTag();
        for (BlockPos p : cells) {
            var m = yard.marks.get(p);
            if (m==null) {
                var site = yard.sites.get(p);
                if (site!=null && ChunkPos.asLong(p)==key && site.matches(chunk.getBlockState(p))
                        && chunk.getBlockEntity(p,LevelChunk.EntityCreationType.CHECK) instanceof Station.Shell shell
                        && site.stamp.equals(shell.stamp)) stops.putUUID(Long.toString(p.asLong()),site.stamp);
                continue;
            }
            if (ChunkPos.asLong(p)==key) {
                var s = chunk.getBlockState(p);
                if (s.is(Haul.BEAM.get()) && s.getValue(Beam.SHAPE)==m.shape() && s.getValue(Beam.PART)==m.part()
                        && (s.getValue(Beam.FACE)==m.facing() || s.getValue(Beam.END)
                        && s.getValue(Beam.FACE).getAxis()==m.facing().getAxis())
                        && chunk.getBlockState(p.below()).isFaceSturdy(chunk,p.below(),Direction.UP)) verified.add(p);
            }
            boolean curved = m.shape()==Beam.Shape.LEFT || m.shape()==Beam.Shape.RIGHT;
            int dy = switch (m.shape()) {
                case UP -> m.part()<3?1:-1;
                case DOWN -> m.part()<4?-1:1;
                default -> 0;
            };
            int a = curved?2:0, b = curved?2:1;
            for (int dx=-a;dx<=a;dx++) for (int dz=-b;dz<=b;dz++) {
                var q = p.relative(m.facing(),dx).relative(m.facing().getClockWise(),dz);
                if (ChunkPos.asLong(q)!=key) continue;
                for (int y=Math.min(0,dy);y<=3+Math.max(0,dy);y++) {
                    var at = q.above(y);
                    if (chunk.getBlockState(at).isAir()) clear.add(at);
                }
            }
        }
        if (verified.isEmpty() && clear.isEmpty() && stops.isEmpty()) return;
        var pos = chunk.getPos().getWorldPosition();
        long epoch = IndustryLedger.claimEpoch(yard.level,pos);
        if (epoch<=0) return;
        CompoundTag evidence = new CompoundTag();
        evidence.putLong("Claim",epoch);
        evidence.putLongArray("Beams",verified.stream().mapToLong(BlockPos::asLong).sorted().toArray());
        evidence.putLongArray("Clear",clear.stream().mapToLong(BlockPos::asLong).sorted().toArray());
        evidence.put("Stops",stops);
        book.put(Long.toString(key),evidence);
        IndustryLedger.dirty(yard.server);
    }

    void check(Road road, long key) {
        var entry = book.getCompound(Long.toString(key));
        var expected = road.footprint.get(key);
        require(entry.getLong("Claim")==road.claims.get(key),"area",expected.getFirst().toShortString());
        long[] beams = entry.getLongArray("Beams"), clear = entry.getLongArray("Clear");
        var stops = entry.getCompound("Stops");
        for (BlockPos p : expected) {
            boolean ok;
            if (road.supports.contains(p)) continue; // checked with its beam
            if (road.rails.containsKey(p)) ok = Arrays.binarySearch(beams,p.asLong())>=0;
            else if (road.stations.containsKey(p)) {
                String id = Long.toString(p.asLong());
                ok = stops.hasUUID(id) && road.stations.get(p).stamp.equals(stops.getUUID(id));
            } else ok = Arrays.binarySearch(clear,p.asLong())>=0;
            require(ok,"area",p.toShortString());
        }
    }
}
