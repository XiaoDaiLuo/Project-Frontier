package dev.frontier.grid;

import com.mojang.logging.LogUtils;
import dev.frontier.core.IndustryLedger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;

import static dev.frontier.grid.GridMenu.*;
import static dev.frontier.grid.Wiring.text;

/**
 * A signed span is an edge, not a ticket. A terminal only opens to a verified
 * ledger machine or to a ticking local Frontier neighbour. Relays never query
 * the blocks, entities or capabilities along the suspended line.
 */
final class TowerNetwork {
    static final int CHECK = 0, SIGN = 1, RUN = 2, STOP = 3, RETURN = 4;
    private static final int TEAM_LIMIT = 256, SERVER_LIMIT = 2048;
    private final MinecraftServer server;
    private final CompoundTag entries, isolated, returns;
    private final WireBook book;
    private final Map<BlockPos, Node> nodes = new HashMap<>();
    private final Set<BlockPos> disputed = new HashSet<>();
    private final Map<UUID, Team> teams = new LinkedHashMap<>();
    private int cursor;
    private long lastStep = Long.MIN_VALUE;

    TowerNetwork(MinecraftServer server, CompoundTag root, WireBook book) {
        this.server = server;
        this.book = book;
        entries = Wiring.section(root, "Nodes");
        isolated = Wiring.section(root, "Isolated");
        returns = Wiring.section(root, "Returned");
        for (String key : entries.getAllKeys()) {
            BlockPos pos = BlockPos.of(Long.parseLong(key));
            try {
                add(new Node(pos, entries.getCompound(key)));
            } catch (RuntimeException error) {
                disputed.add(pos);
                LogUtils.getLogger().error("Sealed inconsistent M2 node at {}", pos, error);
            }
        }
    }

    boolean has(BlockPos pos) { return nodes.containsKey(pos) || disputed.contains(pos); }

    void altered(BlockPos root) {
        Node node = nodes.get(root);
        if (node != null) node.fail("mismatch");
    }

    static boolean ready(ServerLevel level, BlockPos pos) {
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

    private void add(Node node) {
        if (nodes.putIfAbsent(node.pos, node) != null) throw new IllegalStateException("Duplicate tower address");
        node.owner = teams.computeIfAbsent(node.team, Team::new);
        node.owner.members.add(node);
        node.owner.changed = true;
    }

    private void drop(Node node) {
        if (!nodes.remove(node.pos, node)) return;
        entries.remove(Long.toString(node.pos.asLong()));
        Team owner = node.owner;
        owner.members.remove(node);
        owner.changed = true;
        if (owner.members.isEmpty()) teams.remove(owner.id);
        for (BlockPos p : node.edges.keySet()) {
            Node near = nodes.get(p);
            if (near != null && near.team.equals(node.team)) near.unsign(node.pos);
        }
        IndustryLedger.dirty(server);
    }

    /** Normal breaking is refused. For an unavoidable replacement, withdraw
     * the vertex immediately and preserve any stranded mailbox for audit. */
    void removed(ServerLevel level, WireNode be) {
        if (level.dimension() != Level.OVERWORLD) return;
        Node node = nodes.get(be.getBlockPos());
        if (node == null) return;
        if (!node.same(be)) { node.fail("mismatch"); return; }
        isolated.put(node.binding.toString(), node.data);
        node.data.putLong("Address", node.pos.asLong());
        drop(node);
    }

    private final class Node extends TowerPort {
        final BlockPos pos, support;
        final Direction face;
        final Grid.Kind kind;
        final UUID team, binding, placement;
        final CompoundTag data;
        final Map<BlockPos, UUID> edges = new LinkedHashMap<>();
        Team owner;
        Group group;
        boolean paused;
        String fault;
        int degree;
        long changedAt = Long.MIN_VALUE;
        String port = "sleep";

        Node(BlockPos pos, CompoundTag data) {
            super(Grid.Kind.valueOf(data.getString("Kind")).capacity, data.getInt("Mode"), data.getInt("Pending"));
            this.pos = pos;
            this.data = data;
            kind = Grid.Kind.valueOf(data.getString("Kind"));
            if (!kind.node()) throw new IllegalStateException("Invalid tower type");
            face = Direction.from3DDataValue(data.getInt("Face"));
            support = kind.terminal() ? pos.relative(face.getOpposite()) : pos;
            team = data.getUUID("Team");
            if (IndustryLedger.UNKNOWN_CLAIM.equals(team)) throw new IllegalArgumentException("Missing owner");
            binding = data.getUUID("Binding");
            placement = data.getUUID("Base");
            paused = data.getBoolean("Paused");
            fault = data.getString("Fault");
            CompoundTag links = Wiring.section(data, "Edges");
            for (String key : links.getAllKeys()) edges.put(BlockPos.of(Long.parseLong(key)), links.getUUID(key));
            if (edges.size() > kind.maxLinks() || data.getInt("Degree") > kind.maxLinks())
                throw new IllegalStateException("Invalid tower degree");
        }

        boolean same(WireNode be) {
            return placement.equals(be.placement) && binding.equals(be.binding) && be.kind == kind
                && be.facing == face && mode == be.mode && be.pending == 0;
        }

        boolean mirror(ServerLevel level, WireNode be) {
            if (be == null || !same(be) || !intact(level, be) || data.getInt("Degree") != be.links.size()) return false;
            for (var edge : edges.entrySet()) if (!edge.getValue().equals(be.serials.get(edge.getKey()))) return false;
            return true;
        }

        boolean complete() { return data.getInt("Degree") > 0 && data.getInt("Degree") == edges.size(); }

        void fail(String reason) {
            if (!fault.isEmpty()) return;
            fault = reason;
            data.putString("Fault", reason);
            pause(true);
            owner.changed = true;
            IndustryLedger.dirty(server);
        }

        void pause(boolean value) {
            if (paused == value) return;
            paused = value;
            data.putBoolean("Paused", value);
            owner.changed = true;
            changedAt = server.overworld().getGameTime();
            IndustryLedger.dirty(server);
        }

        void sign(BlockPos other, UUID id) {
            edges.put(other, id);
            Wiring.section(data, "Edges").putUUID(Long.toString(other.asLong()), id);
            owner.changed = true;
        }

        void unsign(BlockPos other) {
            edges.remove(other);
            Wiring.section(data, "Edges").remove(Long.toString(other.asLong()));
            fail("incomplete");
        }

        @Override void savePending(int value) {
            data.putInt("Pending", value);
            IndustryLedger.dirty(server);
        }

        @Override IEnergyStorage resolve() {
            ServerLevel level = server.overworld();
            IEnergyStorage controlled = Wiring.remote(level, team, support, face);
            if (controlled != null) {
                port = controlled == Wiring.CLOSED ? "closed" : "remote";
                return controlled == Wiring.CLOSED ? null : controlled;
            }
            port = "sleep";
            if (!ready(level, pos) || !ready(level, support)) return null;
            WireNode local = WireNode.nodeAt(level, pos);
            if (local == null || !same(local) || !local.owned(level, team)) return null;
            port = "missing";
            var chunk = level.getChunkSource().getChunkNow(support.getX() >> 4, support.getZ() >> 4);
            if (chunk == null) return null;
            var state = chunk.getBlockState(support);
            if (!Grid.ID.equals(BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace())) return null;
            var target = level.getCapability(Capabilities.EnergyStorage.BLOCK, support, state, chunk.getBlockEntity(support), face);
            if (target == null || target instanceof WireNode.Dock) return null;
            port = "local";
            return target;
        }
    }

    private static final class Group {
        final List<Node> members;
        final LineDispatcher dispatcher;
        long dispatched = Long.MIN_VALUE;
        Group(List<Node> members) {
            this.members = members;
            int towers = 0;
            List<TowerPort> ports = new ArrayList<>();
            for (Node n : members) {
                n.group = this;
                if (n.kind == Grid.Kind.TOWER) towers++;
                if (n.kind.terminal()) ports.add(n);
            }
            dispatcher = new LineDispatcher(ports.toArray(TowerPort[]::new), towers);
        }

        void step(long now) {
            if (dispatched == now) return;
            dispatched = now;
            try {
                dispatcher.step();
            } finally {
                for (var p : dispatcher.ports) ((TowerPort)p).clearTarget();
            }
        }
    }

    /** Partition only on edits, authority loss or return. Keep dispatchers and
     * their fairness cursors through normal load/unload and idle transitions. */
    private final class Team {
        final UUID id;
        final List<Node> members = new ArrayList<>();
        final List<Group> groups = new ArrayList<>();
        final Map<Long, Long> claims = new HashMap<>();
        boolean changed = true;
        String status = "offline";

        Team(UUID id) { this.id = id; }

        private long claim(ServerLevel level, BlockPos position) {
            return claims.computeIfAbsent(ChunkPos.asLong(position), ignored ->
                id.equals(IndustryLedger.claim(level, position)) ? IndustryLedger.claimEpoch(level, position) : 0L);
        }

        int validate(ServerLevel level) {
            claims.clear();
            int count = 0;
            long epoch = IndustryLedger.epoch(server, id);
            for (Node n : members) {
                if (!n.fault.isEmpty()) continue;
                if (n.data.getLong("Epoch") != epoch || !validClaim(n.data.getLong("Land"), claim(level, n.pos))
                        || !validClaim(n.data.getLong("Backing"), claim(level, n.support))) n.fail("land");
                else if (level.getChunkSource().getChunkNow(n.pos.getX() >> 4, n.pos.getZ() >> 4) != null
                        && !n.mirror(level, WireNode.nodeAt(level, n.pos))) n.fail("mismatch");
                else if (!n.paused) count++;
            }
            return count;
        }

        void rebuild() {
            groups.clear();
            for (Node n : members) { n.group = null; n.degree = 0; }
            Set<Node> seen = new HashSet<>();
            for (Node root : members) {
                if (root.paused || !root.fault.isEmpty() || !seen.add(root)) continue;
                List<Node> component = new ArrayList<>();
                component.add(root);
                for (int i = 0; i < component.size(); i++) {
                    Node n = component.get(i);
                    for (var edge : n.edges.entrySet()) {
                        Node other = neighbour(n, edge.getKey());
                        if (other == null || other.paused || !other.fault.isEmpty()) continue;
                        n.degree++;
                        if (seen.add(other)) component.add(other);
                    }
                }
                if (component.size() > 1) groups.add(new Group(component));
            }
            changed = false;
        }
    }

    private static boolean validClaim(long expected, long actual) {
        return expected > 0 && expected == actual;
    }

    private Node neighbour(Node n, BlockPos pos) {
        Node other = nodes.get(pos);
        UUID id = n.edges.get(pos);
        if (other == null || n.owner != other.owner || id == null || !id.equals(other.edges.get(n.pos))) return null;
        int max = Math.min(n.kind.range(), other.kind.range());
        if (pos.distSqr(n.pos) > (long)max * max) return null;
        String dim = Level.OVERWORLD.location().toString();
        return book.matches(id, dim, n.pos, n.placement, pos)
            && book.matches(id, dim, pos, other.placement, n.pos) ? other : null;
    }

    void step(ServerLevel level) {
        long now = level.getGameTime();
        if (lastStep == now || teams.isEmpty()) return;
        lastStep = now;
        var order = new ArrayList<>(teams.values());
        cursor = (cursor + 1) % order.size();
        int budget = SERVER_LIMIT;
        for (int i = 0; i < order.size(); i++) {
            Team team = order.get((i + cursor) % order.size());
            if (!IndustryLedger.online(server, team.id)) { team.status = "offline"; continue; }
            if (!IndustryLedger.unlocked(server, team.id, "M2")) { team.status = "permission"; continue; }
            int count = team.validate(level);
            if (count > budget || count > TEAM_LIMIT) { team.status = "budget"; continue; }
            budget -= count;
            if (team.changed) team.rebuild();
            team.status = "running";
            for (Group group : team.groups) {
                boolean switching = false;
                for (Node n : group.members) if (n.changedAt == now) { switching = true; break; }
                if (!switching) group.step(now);
            }
        }
    }

    boolean takes(ServerLevel level, WireNode be) {
        Node node = nodes.get(be.getBlockPos());
        return node != null && !node.paused && node.fault.isEmpty() && node.same(be) && node.complete()
            && ready(level, node.pos) && ready(level, node.support) && be.owned(level, node.team)
            && IndustryLedger.online(server, node.team) && IndustryLedger.unlocked(server, node.team, "M2");
    }

    boolean dispatched(WireNode be, long now) {
        Node n = nodes.get(be.getBlockPos());
        return n != null && n.same(be) && n.group != null && n.group.dispatched == now;
    }

    Component status(WireNode be) {
        Node n = nodes.get(be.getBlockPos());
        String reason = n == null || !n.same(be) ? "mismatch"
            : !n.fault.isEmpty() ? n.fault : n.paused ? "paused"
            : !n.owner.status.equals("running") ? n.owner.status
            : n.group == null || n.owner.changed ? "incomplete"
            : n.kind.terminal() ? n.mode == WireNode.ISOLATE ? "closed" : n.port : "running";
        boolean online = reason.equals("running") || reason.equals("local") || reason.equals("remote");
        return Component.literal("M2 · ").append(text(reason)).withStyle(online ? ChatFormatting.AQUA : ChatFormatting.GOLD);
    }

    int read(WireNode be, int channel) {
        Node n = nodes.get(be.getBlockPos());
        if (n == null || !n.same(be) || !n.fault.isEmpty()) return channel == STATUS ? 6 : 0;
        boolean live = !n.paused && n.group != null && n.owner.status.equals("running") && !n.owner.changed;
        LineDispatcher d = live ? n.group.dispatcher : null;
        return switch (channel) {
            case STATUS -> n.mode == WireNode.ISOLATE ? 4 : !live ? 1 :
                d.flow == d.limit && d.demand > d.limit ? 5 : d.flow > 0 ? 3 : 2;
            case ENERGY -> n.pending;
            case LINKS -> n.data.getInt("Degree");
            case ACTIVE_LINKS -> live ? n.degree : 0;
            case SIZE -> live ? n.group.members.size() : 1;
            case MODE -> n.mode;
            case FUNCTION -> n.kind.relay() ? 4 : live ? n.role : 0;
            case RECEIVED -> live ? n.drawn : 0;
            case SENT -> live ? n.sent : 0;
            case FLOW -> live ? d.flow : 0;
            case DEMAND -> live ? d.demand : 0;
            case OFFER -> live ? d.supply : 0;
            case LIMIT -> live ? d.limit : 0;
            default -> 0;
        };
    }

    // Actions and preflight share the same server-side footprint.

    private static final class Scan {
        final Map<BlockPos, WireNode> local = new LinkedHashMap<>();
        int unsigned, fresh, cells;
        BlockPos gap;
        Component error;
        Scan stop(String reason, BlockPos pos) {
            error = text(reason).copy().append("  " + pos.toShortString());
            return this;
        }
    }

    private Scan inspect(ServerPlayer player, UUID team, WireNode root) {
        ServerLevel level = player.serverLevel();
        Scan scan = new Scan();
        ArrayDeque<WireNode> next = new ArrayDeque<>();
        next.add(root);
        while (!next.isEmpty()) {
            WireNode be = next.removeFirst();
            BlockPos pos = be.getBlockPos();
            if (scan.local.putIfAbsent(pos, be) != null) continue;
            if (disputed.contains(pos) || !ready(level, pos) || !intact(level, be) || !be.canModify(player))
                return scan.stop("mismatch", pos);
            if (!be.owned(level, team) || IndustryLedger.claimEpoch(level, pos) == 0
                    || be.kind.terminal() && IndustryLedger.claimEpoch(level, be.support) == 0)
                return scan.stop("land", pos);
            if (be.kind.terminal() && !ready(level, be.support)) return scan.stop("sleep", be.support);
            Node current = nodes.get(pos);
            if (current == null && be.binding != null || current != null && (!current.team.equals(team)
                    || !current.same(be) || current.data.getLong("Epoch") != IndustryLedger.epoch(server, team)))
                return scan.stop("mismatch", pos);
            if (current == null) scan.fresh++;
            scan.cells += be.kind.height();
            if (scan.cells > TEAM_LIMIT) return scan.stop("capacity", pos);
            for (BlockPos peer : be.links) {
                if (!ready(level, peer)) {
                    if (current == null || neighbour(current, peer) == null) {
                        scan.unsigned++;
                        if (scan.gap == null) scan.gap = peer;
                    }
                    continue;
                }
                WireNode other = WireNode.nodeAt(level, peer);
                if (other == null || !book.connected(be, other)) return scan.stop("conflict", peer);
                if (!scan.local.containsKey(peer)) next.addLast(other);
            }
        }
        return scan;
    }

    private Component sign(ServerLevel level, UUID team, Scan scan) {
        Team owner = teams.get(team);
        if (scan.fresh + (owner == null ? 0 : owner.members.size()) > TEAM_LIMIT) return text("capacity");
        int pairs = 0;
        for (WireNode be : scan.local.values()) {
            Node current = nodes.get(be.getBlockPos());
            if (current != null && !current.paused) return text("stop_first");
            for (BlockPos other : be.links)
                if (scan.local.containsKey(other) && be.getBlockPos().compareTo(other) < 0) pairs++;
        }
        if (pairs == 0) return text("no_pair");
        for (WireNode be : scan.local.values()) {
            BlockPos pos = be.getBlockPos();
            Node node = nodes.get(pos);
            if (node == null) {
                CompoundTag nbt = new CompoundTag();
                nbt.putUUID("Binding", UUID.randomUUID());
                nbt.putUUID("Base", be.placement);
                nbt.putUUID("Team", team);
                nbt.putLong("Epoch", IndustryLedger.epoch(server, team));
                nbt.putString("Kind", be.kind.name());
                nbt.putInt("Face", be.facing.ordinal());
                nbt.putInt("Mode", be.mode);
                nbt.putInt("Pending", be.pending);
                nbt.putBoolean("Paused", true);
                node = new Node(pos, nbt);
                entries.put(Long.toString(pos.asLong()), nbt);
                add(node);
                be.binding = node.binding;
                be.pending = 0;
            }
            node.data.putLong("Land", IndustryLedger.claimEpoch(level, pos));
            node.data.putLong("Backing", IndustryLedger.claimEpoch(level, node.support));
            node.data.putInt("Degree", be.links.size());
            node.data.remove("Fault");
            node.fault = "";
            node.changedAt = level.getGameTime();
            for (BlockPos other : new ArrayList<>(node.edges.keySet())) {
                if (!node.edges.get(other).equals(be.serials.get(other))) {
                    node.edges.remove(other);
                    Wiring.section(node.data, "Edges").remove(Long.toString(other.asLong()));
                }
            }
        }
        for (WireNode be : scan.local.values()) {
            BlockPos pos = be.getBlockPos();
            for (BlockPos dest : be.links) {
                WireNode other = scan.local.get(dest);
                if (other == null || pos.compareTo(dest) >= 0) continue;
                UUID id = book.identify(be, other);
                nodes.get(pos).sign(dest, id);
                nodes.get(dest).sign(pos, id);
            }
            be.changed();
        }
        IndustryLedger.dirty(server);
        if (IndustryLedger.checkpoint(server) == 0) {
            for (BlockPos pos : scan.local.keySet()) nodes.get(pos).fail("save");
            return text("save");
        }
        return text("signed", scan.local.size(), pairs);
    }

    private Set<Node> component(Node root) {
        Set<Node> found = new java.util.LinkedHashSet<>();
        ArrayDeque<Node> queue = new ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            Node n = queue.removeFirst();
            if (!found.add(n)) continue;
            for (BlockPos p : n.edges.keySet()) {
                Node other = neighbour(n, p);
                if (other != null && !found.contains(other)) queue.addLast(other);
            }
        }
        return found;
    }

    private Component control(ServerLevel level, Node root, WireNode be, int action) {
        if (root == null || !root.same(be)) return text("no_record");
        if (action == RETURN) {
            if (!root.paused) return text("stop_first");
            if (!intact(level, be) || !be.owned(level, root.team)
                    || root.data.getLong("Epoch") != IndustryLedger.epoch(server, root.team)) return text("land");
            int pending = root.pending;
            // Consume the ledger's release right before opening a writable
            // world port. A late pre-return shell remains locked, never refilled.
            String key = Long.toString(root.pos.asLong());
            returns.put(key, root.data.copy());
            drop(root);
            if (IndustryLedger.checkpoint(server) == 0) {
                returns.remove(key);
                entries.put(key, root.data);
                add(root);
                root.fail("save");
                IndustryLedger.dirty(server);
                return text("save");
            }
            be.binding = null;
            be.pending = pending;
            be.handedBack(level.getGameTime());
            return text("returned");
        }
        Set<Node> segment = component(root);
        if (action == RUN) {
            root.owner.validate(level);
            for (Node n : segment) {
                if (!n.fault.isEmpty()) return text(n.fault).copy().append("  " + n.pos.toShortString());
                if (!n.complete()) return text("incomplete").copy().append("  " + n.pos.toShortString());
                for (BlockPos p : n.edges.keySet())
                    if (neighbour(n, p) == null) return text("conflict").copy().append("  " + p.toShortString());
            }
        }
        for (Node n : segment) n.pause(action == STOP);
        return text(action == STOP ? "stopped" : "started", segment.size());
    }

    List<Component> panel(ServerPlayer player, WireNode be, int action) {
        ServerLevel level = player.serverLevel();
        UUID team = IndustryLedger.team(player);
        if (level.dimension() != Level.OVERWORLD || team == null || !be.canModify(player)
                || !be.owned(level, team)) return List.of(text("land"));
        if (!IndustryLedger.unlocked(server, team, "M2")) return List.of(text("permission"));
        Node root = nodes.get(be.getBlockPos());
        if (root != null && !team.equals(root.team)) return List.of(text("land"));
        if (action != CHECK && action != STOP && !IndustryLedger.manager(player, team))
            return List.of(text("manager"));
        Scan scan = null;
        List<Component> lines = new ArrayList<>();
        if (action == CHECK || action == SIGN) {
            scan = inspect(player, team, be);
            if (scan.error != null && root == null) return List.of(scan.error);
            if (action == SIGN) {
                if (scan.error != null) return List.of(scan.error);
                lines.add(sign(level, team, scan));
            }
        } else lines.add(control(level, root, be, action));
        root = nodes.get(be.getBlockPos());
        Team owner = teams.get(team);
        lines.add(text("quota", owner == null ? 0 : owner.members.size(), TEAM_LIMIT, be.getBlockPos().toShortString()));
        if (scan != null) {
            if (scan.error != null) lines.add(scan.error);
            else lines.add(text("survey", scan.local.size(), scan.unsigned));
            if (scan.gap != null) lines.add(text("gap", scan.gap.toShortString()).copy().withStyle(ChatFormatting.YELLOW));
        }
        if (root == null) {
            lines.add(text("native"));
            lines.add(text("guide"));
            return lines;
        }
        int active = 0, asleep = 0, sealed = 0, remaining = 0, towers = 0;
        BlockPos blocked = null, sleeper = null, missing = null;
        Set<Node> all = component(root);
        for (Node n : all) {
            if (!n.fault.isEmpty()) {
                sealed++;
                if (blocked == null) blocked = n.pos;
            } else if (!n.complete()) {
                remaining++;
                if (missing == null) missing = n.pos;
            } else if (n.kind == Grid.Kind.TOWER) towers++;
            else if (n.kind.terminal() && n.mode != WireNode.ISOLATE) {
                if (!n.paused && (n.port.equals("remote") || n.port.equals("local"))) active++;
                else {
                    asleep++;
                    if (sleeper == null) sleeper = n.support;
                }
            }
        }
        String status = !root.fault.isEmpty() ? root.fault : root.paused ? "paused" : root.owner.status;
        lines.add(text("state", text(status), all.size(), towers, active));
        if (blocked != null) lines.add(text("sealed", sealed, blocked.toShortString()).copy().withStyle(ChatFormatting.RED));
        if (missing != null) lines.add(text("needed", remaining, missing.toShortString()).copy().withStyle(ChatFormatting.YELLOW));
        if (sleeper != null && !root.paused)
            lines.add(text("asleep", asleep, sleeper.toShortString()).copy().withStyle(ChatFormatting.GOLD));
        if (!root.paused) {
            lines.add(text("flow", read(be, FLOW), read(be, LIMIT), read(be, DEMAND)));
            if (root.kind.terminal()) lines.add(text("port", text(root.mode == WireNode.ISOLATE ? "closed" : root.port),
                root.pending, root.support.toShortString()));
            if (read(be, DEMAND) > 0 && read(be, OFFER) == 0 && read(be, FLOW) == 0)
                lines.add(text("blackout").copy().withStyle(ChatFormatting.GOLD));
        } else lines.add(text("guide"));
        return lines;
    }
}
