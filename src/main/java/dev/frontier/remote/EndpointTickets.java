package dev.frontier.remote;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.Wiring;
import dev.frontier.haul.Haul;
import dev.frontier.industry.Catalog;
import dev.frontier.industry.Mill;
import dev.frontier.sky.SkyDock;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.level.ChunkPos;

/** Power endpoints are ordinary native machines. Never replace one with a second
 * inventory, tick an unloaded block by hand, or give a ticket to a wire relay. */
final class EndpointTickets {
    private static final int TOTAL = Math.clamp(Integer.getInteger("frontier.remote.totalChunks",192),0,384);
    private static final int BASE = Math.clamp(Integer.getInteger("frontier.remote.baseChunks",16),0,TOTAL);
    private static final int UPGRADED = Math.clamp(Integer.getInteger("frontier.remote.upgradedChunks",96),BASE,TOTAL);
    // Region radius 1 gives BLOCK_TICKING at the center, not ENTITY_TICKING.
    private static final TicketType<ChunkPos> LOAD =
            TicketType.create("frontier:power",Comparator.comparingLong(ChunkPos::toLong),120);
    private final Book book;
    private final ServerLevel level;
    private final ExistingChunks terrain;
    private final TicketPool pool;
    private Map<Wiring.Terminal,List<Long>> shapes = new HashMap<>();
    private Set<Long> waiting = Set.of();
    private Set<UUID> players = Set.of();
    private boolean stopped;

    EndpointTickets(Book book) {
        this.book = book;
        level = book.world;
        var source = level.getChunkSource();
        terrain = new ExistingChunks(source.chunkScanner(),c -> source.getChunkNow(c.x,c.z) != null);
        pool = new TicketPool(id -> add(new ChunkPos(id)),id -> remove(new ChunkPos(id)));
    }

    boolean waiting(BlockPos machine) { return waiting.contains(machine.asLong()); }

    void update(Set<UUID> online, int tick) {
        if (stopped) return;
        if (!online.equals(players) || tick % 10 == 0 && !online.isEmpty()) {
            players = Set.copyOf(online);
            plan(tick);
        }
        terrain.begin();
        pool.pump(id -> terrain.ready(new ChunkPos(id)));
        // The team may be online in a different dimension. Vanilla otherwise
        // stops all block entities in the empty overworld after 300 ticks.
        if (pool.active() && level.players().isEmpty()) level.resetEmptyTime();
    }

    private void plan(int tick) {
        var limits = new HashMap<UUID,Integer>();
        for (UUID team : players)
            limits.put(team,IndustryLedger.unlocked(book.server,team,"M2") ? UPGRADED : BASE);
        var next = new HashMap<Wiring.Terminal,List<Long>>();
        var requests = new ArrayList<TicketPlan.Demand>();
        var nearby = new HashMap<Long,Boolean>();
        var candidates = new HashSet<Long>();
        if (!players.isEmpty()) for (var terminal : Wiring.terminals(level)) {
            UUID team = IndustryLedger.holder(terminal.team());
            BlockPos pos = terminal.machine();
            if (!players.contains(team) || !terminal.tap().equals(pos.relative(terminal.side()))
                    || level.isOutsideBuildHeight(pos) || !level.getWorldBorder().isWithinBounds(pos)
                    || book.locked(pos) || Haul.protectedAt(level,pos)) continue;
            var shape = footprint(terminal,team);
            next.put(terminal,shape);
            if (shape.isEmpty()) continue;
            var remote = new ArrayList<Long>();
            boolean allowed = true;
            for (long key : shape) {
                UUID land = IndustryLedger.claim(level,new ChunkPos(key).getWorldPosition());
                if (land != null && !IndustryLedger.same(land,team)) { allowed = false; break; }
                if (!nearby.computeIfAbsent(key,this::playerTicked)) remote.add(key);
            }
            if (!allowed) continue;
            candidates.addAll(shape);
            boolean generated = true;
            for (long key : shape) if (!terrain.eligible(key)) generated = false;
            if (generated && !remote.isEmpty())
                requests.add(new TicketPlan.Demand(team,pos.asLong(),remote));
        }
        shapes = next;
        var allocation = TicketPlan.allocate(requests,limits,TOTAL);
        waiting = allocation.waiting();
        var wanted = allocation.chunks();
        pool.reconcile(wanted,tick);
        terrain.restrict(wanted,candidates);
    }

    /** Require a real player in simulation AND view range. Checking isLoaded
     * alone would release our own ticket as soon as it started working. */
    private boolean playerTicked(long key) {
        var c = new ChunkPos(key);
        var list = book.server.getPlayerList();
        int range = Math.min(list.getSimulationDistance(),list.getViewDistance());
        for (var p : level.players()) {
            if (p.isSpectator() || p.isRemoved()) continue;
            int r = Math.min(range,Math.max(2,p.requestedViewDistance())) - 1;
            if (Math.abs(c.x - p.chunkPosition().x) <= r && Math.abs(c.z - p.chunkPosition().z) <= r)
                return level.shouldTickBlocksAt(c.getWorldPosition()) && level.areEntitiesLoaded(key);
        }
        return false;
    }

    /** Retain known shapes while sleeping. A denied 2x2 hull cannot collapse
     * into a one-chunk request each time its port unloads. */
    private List<Long> footprint(Wiring.Terminal terminal, UUID team) {
        var pos = terminal.machine();
        var chunk = Site.loaded(level,pos);
        if (chunk == null) return shapes.getOrDefault(terminal,List.of(ChunkPos.asLong(pos)));
        var state = chunk.getBlockState(pos);
        var id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (!id.getNamespace().equals("frontier")) return List.of();
        var base = Mill.anchor(pos,state);
        if (book.locked(base)) return List.of();
        if (Site.loaded(level,base) != null) {
            var owner = IndustryLedger.deviceOwner(level,base);
            if (owner != null && !IndustryLedger.same(owner,team)) return List.of();
        }
        if (!Mill.formed(state)) {
            if (id.getPath().equals("sky_receiver")) {
                if (terminal.side()!=Direction.SOUTH && terminal.side()!=Direction.DOWN) return List.of();
                return region(pos.getX()-1,pos.getZ()-2,pos.getX()+1,pos.getZ());
            }
            if (id.getPath().equals("sky_grid")) {
                if (terminal.side()!=Direction.EAST && terminal.side()!=Direction.DOWN) return List.of();
                var dockPos = pos.west(2);
                var local = Site.loaded(level,dockPos);
                if (local == null) return shapes.getOrDefault(terminal,List.of(ChunkPos.asLong(pos)));
                if (!(local.getBlockEntity(dockPos) instanceof SkyDock dock)) return List.of();
                UUID owner = dock.powerOwner();
                if (owner != null && !IndustryLedger.same(owner,team)) return List.of();
                // Each sector needs the same complete site. Identical footprints
                // share one allocation, including when several docks are wired.
                return dock.powerFootprint().stream().map(ChunkPos::asLong).toList();
            }
            boolean powered = Catalog.DATA.machines.containsKey(id.getPath()) || switch (id.getPath()) {
                case "drill","turbo_drill","pump","depot","trial_bench","upload_port","dispatch_board",
                     "hearth_generator","wind_rotor","solar_array","fuel_turbine","fusion_core",
                     "accumulator","matrix_bank","launch_pad" -> true;
                default -> false;
            };
            return powered ? List.of(ChunkPos.asLong(pos)) : List.of();
        }
        var port = Mill.port(pos,state);
        if (port == null || !port.role().equals("power") || port.face() != terminal.side()) return List.of();
        var box = Mill.bounds(Mill.key(state),base,Mill.facing(state),Mill.mirrored(state));
        return region((int)box.minX,(int)box.minZ,(int)box.maxX-1,(int)box.maxZ-1);
    }

    static List<Long> region(int minX, int minZ, int maxX, int maxZ) {
        var keys = new ArrayList<Long>(4);
        for (int x = minX >> 4; x <= (maxX >> 4); x++)
            for (int z = minZ >> 4; z <= (maxZ >> 4); z++)
                keys.add(ChunkPos.asLong(x,z));
        return keys;
    }

    private void add(ChunkPos c) { level.getChunkSource().addRegionTicket(LOAD,c,1,c); }
    private void remove(ChunkPos c) { level.getChunkSource().removeRegionTicket(LOAD,c,1,c); }

    void close() {
        stopped = true;
        pool.reconcile(Set.of(),0);
    }
}
