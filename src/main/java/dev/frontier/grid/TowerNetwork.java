package dev.frontier.grid;

import com.mojang.logging.LogUtils;
import dev.frontier.core.IndustryLedger;
import dev.frontier.industry.Mill;
import dev.frontier.remote.RemoteWorks;
import dev.frontier.sky.Sky;
import dev.frontier.sky.SkyDock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import static dev.frontier.grid.GridMenu.*;

/**
 * Overworld wiring has one topology and one dispatcher, regardless of which
 * relay chunks are ticking. WireBook receipts are the edges. This ledger holds
 * only placement identities, endpoint geometry, modes and any unspent FE.
 * No chunk ticket and no energy storage capability is retained by a relay.
 */
final class TowerNetwork {
    private static final String DIM = Level.OVERWORLD.location().toString();
    private final MinecraftServer server;
    private final CompoundTag entries, isolated;
    private final WireBook book;
    private final Map<BlockPos, Node> nodes = new LinkedHashMap<>();
    private final Set<BlockPos> disputed = new HashSet<>();
    private final Map<Long, Area> areas = new HashMap<>();
    private final List<Group> groups = new ArrayList<>();
    private final Set<BlockPos> sources = new HashSet<>();
    private List<Wiring.Terminal> terminals = List.of();
    private Group dispatching;
    private long topology = -1, lastStep = Long.MIN_VALUE;
    private boolean dirty = true;

    TowerNetwork(MinecraftServer server, CompoundTag root, WireBook book) {
        this.server = server;
        this.book = book;
        entries = Wiring.section(root, "Nodes");
        isolated = Wiring.section(root, "Isolated");
        for (String key : entries.getAllKeys()) {
            BlockPos pos = null;
            try {
                pos = BlockPos.of(Long.parseLong(key));
                Node node = new Node(pos, entries.getCompound(key));
                if (nodes.putIfAbsent(pos, node) != null) throw new IllegalArgumentException("Duplicate wire node");
            } catch (RuntimeException error) {
                if (pos != null) disputed.add(pos);
                LogUtils.getLogger().error("Sealed inconsistent wire node at {}", key, error);
            }
        }
    }

    boolean has(BlockPos pos) { return nodes.containsKey(pos) || disputed.contains(pos); }
    List<Wiring.Terminal> terminals() { return terminals; }
    boolean hasSource(BlockPos machine) { return sources.contains(machine); }

    private static boolean ready(ServerLevel level, BlockPos pos) {
        if (level.isOutsideBuildHeight(pos) || !level.shouldTickBlocksAt(pos)
                || !level.getWorldBorder().isWithinBounds(pos)) return false;
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk != null && chunk.getFullStatus().isOrAfter(FullChunkStatus.BLOCK_TICKING)
            && level.areEntitiesLoaded(ChunkPos.asLong(pos));
    }

    private static boolean intact(ServerLevel level, WireNode node) {
        BlockPos base = node.getBlockPos();
        var chunk = level.getChunkSource().getChunkNow(base.getX() >> 4, base.getZ() >> 4);
        if (chunk == null || node.isRemoved() || chunk.getBlockEntity(base) != node) return false;
        var state = chunk.getBlockState(base);
        if (!state.is(node.kind.block()) || state.getValue(GridBlock.FACING) != node.facing) return false;
        for (int i = 1; i < node.kind.height(); i++)
            if (chunk.getBlockState(base.above(i)) != node.kind.column().at(i, node.facing)) return false;
        return true;
    }

    /** One claim lookup per distinct chunk and tick. Never keep chunk objects alive. */
    private static final class Area {
        final BlockPos sample;
        UUID land;
        int users, chunk;
        boolean entered;
        Area(BlockPos sample) { this.sample = sample; }
        void refresh(ServerLevel level) {
            land = Wiring.land(level, sample);
            int current = System.identityHashCode(level.getChunkSource().getChunkNow(sample.getX() >> 4, sample.getZ() >> 4));
            entered = current != 0 && current != chunk;
            chunk = current;
        }
    }

    private Area acquire(BlockPos pos) {
        Area area = areas.computeIfAbsent(ChunkPos.asLong(pos), ignored -> new Area(pos));
        area.users++;
        return area;
    }
    private void release(Area area) {
        if (--area.users == 0) areas.remove(ChunkPos.asLong(area.sample));
    }

    boolean mayEdit(WireNode be, UUID team) {
        Node node = nodes.get(be.getBlockPos());
        if (node == null || !node.placement.equals(be.placement)) return true;
        return Wiring.allowed(node.effective(Wiring.land(server.overworld(), node.pos)), team);
    }

    boolean mayJoin(ServerLevel level, WireNode be) {
        if (disputed.contains(be.getBlockPos()) || !intact(level, be)) return false;
        Node n = nodes.get(be.getBlockPos());
        return n == null ? be.binding == null : !n.sealed && n.same(be);
    }

    boolean changeMode(WireNode be, int next) {
        Node node = nodes.get(be.getBlockPos());
        if (node == null || !node.same(be) || !node.kind.terminal()) return false;
        node.mode = next;
        node.data.putInt("Mode", next);
        node.role = TowerPort.NONE;
        dirty = true;
        IndustryLedger.dirty(server);
        return true;
    }

    void linked(ServerLevel level, WireNode a, WireNode b, UUID builder) {
        adopt(level, a, builder);
        adopt(level, b, builder);
    }

    /** Restore pre-1.2.6 local networks as their real blocks come into view.
     * A paid span can be identified with just one end present. Anonymous
     * pre-receipt links need two matching block entities and never earn wire. */
    void observe(ServerLevel level, WireNode be) {
        var leads = book.leads(DIM, be.getBlockPos());
        if (be.links.isEmpty() && leads.isEmpty() && !has(be.getBlockPos())) {
            if (be.binding != null) {
                // The other end was dismantled while this chunk slept.
                be.binding = null;
                be.changed();
            }
            return;
        }
        // Only the surviving placement and receipt may repair a missing half.
        for (BlockPos dest : leads.keySet()) {
            WireNode other = WireNode.nodeAt(level, dest);
            if (other != null && book.repair(be, other))
                adopt(level, other, book.payer(other));
        }
        UUID fallback = book.payer(be);
        for (BlockPos dest : new ArrayList<>(be.links)) {
            if (be.serials.containsKey(dest)) continue;
            WireNode other = WireNode.nodeAt(level, dest);
            if (other == null || !book.connected(be, other)) continue;
            book.identify(be, other);
            if (fallback == null) fallback = IndustryLedger.placer(other);
            adopt(level, other, IndustryLedger.placer(be));
        }
        adopt(level, be, fallback);
    }

    private void adopt(ServerLevel level, WireNode be, @Nullable UUID fallback) {
        BlockPos pos = be.getBlockPos();
        if (disputed.contains(pos)) return;
        Node node = nodes.get(pos);
        if (node == null) {
            if (be.serials.isEmpty() || !intact(level, be)) return;
            UUID placer = IndustryLedger.placer(be);
            UUID land = Wiring.land(level, pos);
            if (IndustryLedger.UNKNOWN_CLAIM.equals(land)) return;
            UUID team = placer != null ? placer : land != null ? land : fallback;
            if (team == null || IndustryLedger.UNKNOWN_CLAIM.equals(team)) return;
            CompoundTag data = new CompoundTag();
            data.putString("Kind", be.kind.name());
            data.putInt("Face", be.facing.get3DDataValue());
            data.putInt("Mode", be.mode);
            data.putInt("Pending", be.binding == null ? be.pending : 0);
            data.putUUID("Team", team);
            data.putBoolean("Personal", placer != null ? IndustryLedger.personal(be) : land == null);
            data.putUUID("Binding", be.binding == null ? UUID.randomUUID() : be.binding);
            data.putUUID("Base", be.placement);
            node = new Node(pos, data);
            nodes.put(pos, node);
            entries.put(Long.toString(pos.asLong()), data);
            dirty = true;
            IndustryLedger.dirty(server);
        }
        if (!node.placement.equals(be.placement) || be.binding != null && !node.binding.equals(be.binding)
                || be.kind != node.kind || be.facing != node.face) {
            node.seal(true);
            return;
        }
        // The ledger owns any pending FE once bound. A stale pre-bind chunk
        // save must not contribute its old copy of that mailbox a second time.
        if (be.binding == null || be.pending != 0 || be.mode != node.mode) {
            be.binding = node.binding;
            be.pending = 0;
            be.mode = node.mode;
            be.changed();
        }
        node.check(level, be);
    }

    /** Release empty, detached nodes. Unloaded mirrors forget their obsolete
     * binding on first observation. A nonempty mailbox stays in exactly one place. */
    private void discardDetached(ServerLevel level) {
        var iterator = nodes.values().iterator();
        while (iterator.hasNext()) {
            Node n = iterator.next();
            if (n.pending != 0 || n.sealed || disputed.contains(n.pos) || !book.leads(DIM, n.pos).isEmpty()) continue;
            WireNode be = WireNode.nodeAt(level, n.pos);
            if (be != null && n.same(be)) {
                book.reconcile(be);
                if (!be.links.isEmpty()) continue;
                be.binding = null;
                be.changed();
            }
            iterator.remove();
            entries.remove(Long.toString(n.pos.asLong()));
            release(n.area);
            release(n.backing);
            IndustryLedger.dirty(server);
        }
    }

    void altered(BlockPos root) {
        Node node = nodes.get(root);
        if (node != null) node.seal(true);
    }

    void removed(ServerLevel level, WireNode be) {
        if (level.dimension() != Level.OVERWORLD) return;
        Node node = nodes.get(be.getBlockPos());
        if (node == null) return;
        if (!node.placement.equals(be.placement)) {
            node.seal(true);
            return;
        }
        nodes.remove(node.pos);
        entries.remove(Long.toString(node.pos.asLong()));
        release(node.area);
        release(node.backing);
        if (node.pending > 0) {
            // A replacement never inherits energy from a dismantled terminal.
            isolated.put(node.binding.toString(), node.data);
            node.data.putLong("Address", node.pos.asLong());
        }
        dirty = true;
        IndustryLedger.dirty(server);
    }

    private final class Node extends TowerPort {
        final BlockPos pos, support;
        final Area area, backing;
        final Direction face;
        final Grid.Kind kind;
        final UUID binding, placement, builder;
        final boolean personal;
        final CompoundTag data;
        final Set<BlockPos> rejected = new HashSet<>();
        UUID owner;
        Group group;
        BlockPos edgeProblem;
        boolean sealed, routed, commonBuffer;
        int fault, edgeFault, degree, portIssue;
        long lastProbe = Long.MIN_VALUE;

        Node(BlockPos pos, CompoundTag data) {
            super(Grid.Kind.valueOf(data.getString("Kind")).capacity, data.getInt("Mode"), data.getInt("Pending"));
            this.pos = pos;
            this.data = data;
            kind = Grid.Kind.valueOf(data.getString("Kind"));
            if (!kind.node()) throw new IllegalStateException("Invalid tower type");
            face = Direction.from3DDataValue(data.getInt("Face"));
            support = kind.terminal() ? pos.relative(face.getOpposite()) : pos;
            builder = data.getUUID("Team");
            if (IndustryLedger.UNKNOWN_CLAIM.equals(builder)) throw new IllegalArgumentException("Missing owner");
            personal = data.getBoolean("Personal");
            binding = data.getUUID("Binding");
            placement = data.getUUID("Base");
            sealed = switch (data.getString("Fault")) {
                case "", "land", "incomplete" -> false;
                default -> true;
            };
            for (long value : data.getLongArray("Rejected")) rejected.add(BlockPos.of(value));
            area = acquire(pos);
            backing = acquire(support);
        }

        boolean same(WireNode be) {
            return placement.equals(be.placement) && binding.equals(be.binding) && be.kind == kind
                && be.facing == face && mode == be.mode && be.pending == 0;
        }

        void seal(boolean value) {
            if (sealed == value) return;
            sealed = value;
            if (value) data.putString("Fault", "mismatch");
            else data.remove("Fault");
            dirty = true;
            IndustryLedger.dirty(server);
        }

        void check(ServerLevel level, @Nullable WireNode be) {
            if (be == null || !same(be) || !intact(level, be)) {
                seal(true);
                return;
            }
            seal(false);
            // A bad mirror only disables its own span, never the rest of a junction.
            var leads = book.leads(DIM, pos);
            boolean changed = rejected.removeIf(other -> !leads.containsKey(other));
            for (var edge : leads.entrySet()) {
                BlockPos p = edge.getKey();
                boolean match = edge.getValue().equals(be.serials.get(p)) && be.links.contains(p);
                changed |= match ? rejected.remove(p) : rejected.add(p);
            }
            if (changed) {
                data.putLongArray("Rejected", rejected.stream().mapToLong(BlockPos::asLong).toArray());
                dirty = true;
                IndustryLedger.dirty(server);
            }
        }

        UUID effective(@Nullable UUID land) {
            if (land == null) return IndustryLedger.holder(builder);
            if (IndustryLedger.UNKNOWN_CLAIM.equals(land) || personal && !IndustryLedger.same(land, builder))
                return IndustryLedger.UNKNOWN_CLAIM;
            return IndustryLedger.holder(land);
        }

        void validate(ServerLevel level, boolean edited) {
            if ((area.entered || edited) && area.chunk != 0) check(level, WireNode.nodeAt(level, pos));
            UUID next = effective(area.land);
            int issue = sealed ? 4 : !Wiring.allowed(backing.land, next) ? 3 : 0;
            if (issue != fault || !next.equals(owner)) {
                owner = next;
                fault = issue;
                dirty = true;
            }
        }

        @Override void savePending(int value) {
            data.putInt("Pending", value);
            IndustryLedger.dirty(server);
        }

        private IEnergyStorage unavailable(int issue) {
            portIssue = issue;
            return null;
        }

        private int inactive(ServerLevel level) {
            return !RemoteWorks.waiting(level, support) ? 1
                : IndustryLedger.unlocked(server, owner, "M2") ? 9 : 10;
        }

        @Override boolean passivePull() {
            return mode == WireNode.FEED && lastProbe >= lastStep - 20;
        }

        @Override boolean sharedBuffer() { return commonBuffer; }

        @Override IEnergyStorage resolve() {
            ServerLevel level = server.overworld();
            // M4 holds the only authoritative copy. A closed managed shell
            // must never fall through to the block that used to be here.
            IEnergyStorage controlled = Wiring.remote(level, owner, support, face);
            if (controlled != null) {
                commonBuffer = true;
                return controlled == Wiring.CLOSED ? unavailable(5) : controlled;
            }
            if (!ready(level, support)) return unavailable(inactive(level));
            var chunk = level.getChunkSource().getChunkNow(support.getX() >> 4, support.getZ() >> 4);
            if (chunk == null) return unavailable(1);
            var state = chunk.getBlockState(support);
            if (state.is(Sky.block("sky_grid"))) {
                BlockPos dockPos = support.west(2);
                if (!ready(level, dockPos)) return unavailable(inactive(level));
                if (!(level.getBlockEntity(dockPos) instanceof SkyDock dock)) return unavailable(2);
                UUID projectOwner = dock.powerOwner();
                if (projectOwner == null) return unavailable(inactive(level));
                if (!IndustryLedger.same(projectOwner, owner)) return unavailable(3);
            }
            // Third-party blocks may have independent FE stores on different faces.
            commonBuffer = shared != null && Grid.ID.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace());
            BlockPos base = Mill.anchor(support, state);
            if (!base.equals(support) && !ready(level, base)) return unavailable(inactive(level));
            if (!Wiring.allowed(Wiring.owner(level, support), owner)) return unavailable(3);
            var entity = chunk.getBlockEntity(support);
            var controller = base.equals(support) ? entity : level.getBlockEntity(base);
            if (controller instanceof PowerUnit power && power.reading(ISSUE) == 8) return unavailable(8);
            routed = true; // Permit this one face even when only the machine is ticking.
            var target = level.getCapability(Capabilities.EnergyStorage.BLOCK, support, state, entity, face);
            // Third-party push-only and pull-only adapters may expose no port of their own.
            if (target == null && !state.isAir() && (passivePull() || mode != WireNode.FEED && pending > 0))
                return Wiring.CLOSED;
            if (target == null || target instanceof WireNode.Dock) {
                routed = false;
                return unavailable(target == null && RemoteWorks.waiting(level, support) ? inactive(level) : 2);
            }
            return target;
        }

        void report() {
            // A capability object can exist even when its controller, facing
            // or manual direction currently offers no usable power interface.
            if (role == NONE && mode != WireNode.ISOLATE && portIssue == 0) {
                ServerLevel level = server.overworld();
                if (RemoteWorks.waiting(level, support)) portIssue = inactive(level);
                else if (wrongDirection) portIssue = 2;
            }
        }
    }

    private static final class Group {
        final List<Node> members;
        final LineDispatcher dispatcher;
        long dispatched = Long.MIN_VALUE;
        int issue;
        BlockPos problem = BlockPos.ZERO;

        Group(List<Node> members) {
            this.members = members;
            int towers = 0;
            List<TowerPort> ports = new ArrayList<>();
            Map<BlockPos, Node> faces = new HashMap<>();
            for (Node n : members) {
                n.group = this;
                if (n.kind == Grid.Kind.TOWER) towers++;
                if (!n.kind.terminal()) continue;
                ports.add(n);
                n.shared = null;
                Node first = faces.putIfAbsent(n.support, n);
                if (first != null) {
                    if (first.shared == null) first.shared = new TowerPort.Shared();
                    n.shared = first.shared;
                }
            }
            dispatcher = new LineDispatcher(ports.toArray(TowerPort[]::new), towers);
        }

        void directions() {
            for (var port : dispatcher.ports) {
                TowerPort.Shared pool = ((Node)port).shared;
                if (pool != null) pool.collect = pool.feed = false;
            }
            for (var port : dispatcher.ports) {
                Node n = (Node)port;
                if (n.shared != null) n.shared.include(n.mode);
            }
        }

        void step(long now) {
            dispatched = now;
            issue = 0;
            problem = BlockPos.ZERO;
            for (var port : dispatcher.ports) {
                Node n = (Node)port;
                n.portIssue = 0;
                if (n.shared != null) n.shared.reset();
            }
            try {
                dispatcher.step();
            } finally {
                for (var port : dispatcher.ports) {
                    Node n = (Node)port;
                    n.clearTarget();
                    n.routed = false;
                    n.report();
                    if (n.portIssue != 0 && issue == 0) {
                        issue = n.portIssue;
                        problem = n.support;
                    }
                }
            }
            if (issue == 0) for (Node n : members) {
                if (n.edgeFault == 0) continue;
                issue = n.edgeFault;
                problem = n.edgeProblem;
                break;
            }
            if (issue == 0) issue = dispatcher.issue();
        }
    }

    private boolean connects(Node n, Node other, UUID id) {
        if (!n.owner.equals(other.owner) || other.fault != 0 || n.rejected.contains(other.pos)
                || other.rejected.contains(n.pos)) return false;
        int max = Math.min(n.kind.range(), other.kind.range());
        return n.pos.distSqr(other.pos) <= (long)max * max
            && book.matches(id, DIM, n.pos, n.placement, other.pos)
            && book.matches(id, DIM, other.pos, other.placement, n.pos);
    }

    /** Repartition only on actual topology or ownership changes. Keep meters
     * and round-robin cursors for every component unaffected by an edit. */
    private void rebuild() {
        groups.clear();
        var endpoints = new ArrayList<Wiring.Terminal>();
        Set<Node> seen = new HashSet<>();
        for (Node root : nodes.values()) {
            if (root.fault != 0) {
                root.group = null;
                root.degree = root.edgeFault = 0;
                continue;
            }
            if (!seen.add(root)) continue;
            var members = new ArrayList<Node>();
            members.add(root);
            Group previous = root.group;
            int firstPort = endpoints.size();
            boolean distinct = false;
            for (int i = 0; i < members.size(); i++) {
                Node n = members.get(i);
                if (n.group != previous) previous = null;
                n.degree = n.edgeFault = 0;
                for (var edge : book.leads(DIM, n.pos).entrySet()) {
                    Node other = nodes.get(edge.getKey());
                    if (other == null || !connects(n, other, edge.getValue())) {
                        n.edgeFault = other == null ? 11 : other.fault == 3 || !n.owner.equals(other.owner) ? 3 : 4;
                        n.edgeProblem = edge.getKey();
                        continue;
                    }
                    n.degree++;
                    if (seen.add(other)) members.add(other);
                }
                if (n.degree > 0 && n.kind.terminal() && n.mode != WireNode.ISOLATE) {
                    if (firstPort < endpoints.size() && !n.support.equals(endpoints.get(firstPort).machine()))
                        distinct = true;
                    endpoints.add(new Wiring.Terminal(n.support, n.pos, n.face, n.owner));
                }
            }
            // A dangling span or two taps on one machine cannot need remote transfer.
            if (!distinct) endpoints.subList(firstPort, endpoints.size()).clear();
            if (members.size() == 1) root.group = null;
            else {
                Group group = previous != null && previous.members.size() == members.size()
                    ? previous : new Group(members);
                group.directions();
                groups.add(group);
            }
        }
        terminals = List.copyOf(endpoints);
        sources.clear();
        for (Wiring.Terminal end : endpoints) {
            Node n = nodes.get(end.tap());
            if (n.mode == WireNode.AUTO || n.mode == WireNode.COLLECT) sources.add(end.machine());
        }
        dirty = false;
        topology = book.topology();
    }

    void step(ServerLevel level) {
        long now = level.getGameTime();
        if (lastStep == now) return;
        lastStep = now;
        boolean edited = topology != book.topology();
        if (edited) discardDetached(level);
        for (Area area : areas.values()) area.refresh(level);
        for (Node node : nodes.values()) node.validate(level, edited);
        if (dirty || edited) rebuild();
        for (Group group : groups) {
            dispatching = group;
            try {
                group.step(now);
            } finally {
                dispatching = null;
            }
        }
    }

    boolean liveTap(BlockPos machine, BlockPos tap) {
        if (dispatching == null) return false;
        Node node = nodes.get(tap);
        return node != null && node.routed && node.group == dispatching && node.support.equals(machine)
            && node.mode != WireNode.ISOLATE && node.fault == 0 && !node.sealed;
    }

    boolean takes(ServerLevel level, WireNode be) {
        Node node = nodes.get(be.getBlockPos());
        return node != null && node.fault == 0 && !node.sealed && node.same(be)
            && (node.group != null || dirty || topology != book.topology());
    }

    boolean dispatched(WireNode be, long now) {
        Node n = nodes.get(be.getBlockPos());
        return n != null && n.same(be) && n.group != null && n.group.dispatched == now;
    }

    /** Push-only / pull-only third-party adapters use the same durable mailbox
     * as the dispatcher, and may not re-enter it during a dispatch. */
    @Nullable TowerPort mailbox(ServerLevel level, WireNode be) {
        if (dispatching != null || !ready(level, be.support)) return null;
        Node n = nodes.get(be.getBlockPos());
        if (n == null || !n.same(be) || n.fault != 0 || n.sealed || n.group == null) return null;
        UUID owner = n.effective(Wiring.land(level, n.pos));
        if (!IndustryLedger.same(owner, n.owner) || !Wiring.allowed(Wiring.owner(level, n.support), owner)
                || Wiring.remote(level, owner, n.support, n.face) != null) return null;
        n.lastProbe = level.getGameTime();
        return n;
    }

    int read(WireNode be, int channel) {
        Node n = nodes.get(be.getBlockPos());
        boolean matches = n != null && n.same(be);
        Group group = matches && n.fault == 0 ? n.group : null;
        LineDispatcher d = group == null ? null : group.dispatcher;
        int issue = !matches ? 4 : n.fault != 0 ? n.fault : n.mode == WireNode.ISOLATE ? 0
            : n.edgeFault != 0 ? n.edgeFault : group == null ? 0 : n.portIssue != 0 ? n.portIssue : group.issue;
        BlockPos problem = matches && n.edgeFault != 0 ? n.edgeProblem : group == null ? be.getBlockPos()
            : n.portIssue != 0 ? n.support : group.problem;
        return switch (channel) {
            case STATUS -> be.mode == WireNode.ISOLATE ? 4 : issue == 3 ? 6 : be.links.isEmpty() ? 0 :
                d == null ? 1 : issue == 7 ? 5 : d.meanFlow() > 0 ? 3 : 2;
            case ENERGY -> matches ? n.pending : 0;
            case LINKS -> be.links.size();
            case ACTIVE_LINKS -> group == null ? 0 : n.degree;
            case SIZE -> group == null ? 1 : group.members.size();
            case MODE -> be.mode;
            case FUNCTION -> be.kind.relay() ? 4 : group == null ? 0 : n.role;
            case RECEIVED -> group == null ? 0 : n.drawn;
            case SENT -> group == null ? 0 : n.sent;
            case FLOW -> d == null ? 0 : d.meanFlow();
            case LIMIT -> d == null ? LineDispatcher.BASE : d.limit;
            case DEMAND -> d == null ? 0 : d.meanDemand();
            case OFFER -> d == null ? 0 : d.meanSupply();
            case ISSUE -> issue;
            case ISSUE_X -> problem.getX();
            case ISSUE_Y -> problem.getY();
            case ISSUE_Z -> problem.getZ();
            default -> 0;
        };
    }
}
