package dev.frontier.grid;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.capabilities.BlockCapabilityCache;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import static dev.frontier.grid.Grid.Kind;
import static dev.frontier.grid.GridMenu.*;

final class WireNode extends GridEntity {
    static final int AUTO = 0, COLLECT = 1, FEED = 2, ISOLATE = 3;
    private static final int EMPTY = 0, SOURCE = 1, LOAD = 2, STORAGE = 3, RELAY = 4, PROTECTED = 5;
    final Set<BlockPos> links = new LinkedHashSet<>(8);
    final Map<BlockPos, UUID> serials = new LinkedHashMap<>();
    UUID placement = UUID.randomUUID();
    @Nullable UUID binding;
    private boolean checked;
    final Direction facing;
    final BlockPos support;
    final Endpoint endpoint = new Endpoint();
    final Dock dock = new Dock();
    @Nullable private BlockCapabilityCache<IEnergyStorage, Direction> cache;
    @Nullable private Circuit circuit;
    @Nullable private ArrayList<BlockPos> blocked;
    private long served = Long.MIN_VALUE;
    int mode, role, pending;
    private int online;
    // Filled on a client tag update, reusable across all render passes.
    volatile boolean spansSections;
    @Nullable AABB leadBounds;

    WireNode(BlockPos pos, BlockState state) {
        super(Grid.NODES.get(), pos, state);
        Direction orientation = state.getValue(GridBlock.FACING);
        // A command or external block-state component can set a pylon upright
        // facing even though normal placement only permits horizontal rotation.
        facing = kind.relay() && orientation.getAxis().isVertical() ? Direction.NORTH : orientation;
        support = pos.relative(facing.getOpposite());
        if (kind.relay()) role = RELAY;
    }

    @Nullable IEnergyStorage capability(@Nullable Direction side) {
        return kind.terminal() && (side == null || side == facing.getOpposite()) ? dock : null;
    }

    Vec3 anchor() {
        return kind.relay() ? Vec3.atBottomCenterOf(worldPosition).add(0, kind == Kind.POLE ? 2.75 : 3.94, 0)
            : Vec3.atCenterOf(worldPosition).relative(facing, 0.25);
    }

    static boolean within(WireNode a, WireNode b) {
        int max = Math.min(a.kind.range(), b.kind.range());
        return a.worldPosition.distSqr(b.worldPosition) <= (long)max * max;
    }

    @Nullable static WireNode nodeAt(Level level, BlockPos pos) {
        if (level.isOutsideBuildHeight(pos)) return null;
        var chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
        return chunk != null && chunk.getBlockEntity(pos) instanceof WireNode node && !node.isRemoved() ? node : null;
    }

    boolean canRemove(Player player) {
        for (int i = 0; i < kind.height(); i++)
            if (!ClaimAccess.canEdit(player, worldPosition.above(i))) return false;
        if (!(player instanceof ServerPlayer builder) || !(level instanceof ServerLevel server)) return false;
        UUID team = Wiring.team(builder);
        return Wiring.allowed(Wiring.owner(server, worldPosition), team)
            && (server.dimension() != Level.OVERWORLD || Wiring.get(server).network.mayEdit(this, team));
    }

    boolean canModify(Player player) {
        return canRemove(player) && (!kind.terminal() || ClaimAccess.canEdit(player, support)
            && player instanceof ServerPlayer builder && Wiring.allowed(Wiring.owner(builder.serverLevel(), support), Wiring.team(builder)));
    }

    boolean managed() {
        return binding != null || level instanceof ServerLevel server && Wiring.registered(server, worldPosition);
    }

    private boolean permitted() {
        // Preserve the Dock identity used by neighbours to avoid direct-push
        // loops, but apply the same live guard as any other boundary port.
        return !isRemoved() && level instanceof ServerLevel server && server.getServer().isSameThread()
            && !managed() && TransferAccess.permitted(this, support);
    }

    void cycle(Player player) {
        int next = (mode + 1) & 3;
        if (managed() && (!(level instanceof ServerLevel server) || !Wiring.get(server).network.changeMode(this, next))) {
            player.displayClientMessage(Wiring.text("issue.4"), true);
            return;
        }
        mode = next;
        changed();
        player.displayClientMessage(Component.translatable("grid.frontier.mode." + mode)
            .withStyle(mode == ISOLATE ? ChatFormatting.GOLD : ChatFormatting.AQUA), true);
    }

    void attach(BlockPos pos, UUID id) {
        links.add(pos);
        serials.put(pos, id);
    }

    boolean detach(BlockPos pos, UUID id) {
        if (!Objects.equals(id, serials.get(pos))) return false;
        serials.remove(pos);
        return links.remove(pos);
    }

    void changed() {
        invalidate();
        setChanged();
        if (level != null && !level.isClientSide) {
            BlockState state = getBlockState();
            level.sendBlockUpdated(worldPosition, state, state, Block.UPDATE_CLIENTS);
        }
    }

    private void invalidate() {
        if (circuit != null) circuit.invalidate();
        circuit = null;
        online = 0;
        endpoint.target = null;
    }

    @Override public void setRemoved() {
        invalidate();
        cache = null;
        super.setRemoved();
    }

    @Override public void onChunkUnloaded() {
        invalidate();
        checked = false;
        cache = null;
        super.onChunkUnloaded();
    }

    @Override void dismantle() {
        if (!(level instanceof ServerLevel server)) return;
        invalidate();
        Wiring.get(server).dismantle(server, this);
    }

    private void saveLinks(CompoundTag tag) {
        tag.putLongArray("Leads", links.stream().mapToLong(BlockPos::asLong).toArray());
        tag.putInt("Mode", mode);
        if (binding != null) tag.putUUID("GridBinding", binding);
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        saveLinks(tag);
        tag.putUUID("WireBase", placement);
        if (!serials.isEmpty()) {
            CompoundTag ids = new CompoundTag();
            serials.forEach((pos,id) -> ids.putUUID(Long.toString(pos.asLong()), id));
            tag.put("WireIds", ids);
        }
        if (binding == null && pending > 0) tag.putInt("Pending", pending);
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        invalidate();
        checked = false;
        links.clear();
        serials.clear();
        binding = tag.hasUUID("GridBinding") ? tag.getUUID("GridBinding") : null;
        if (tag.hasUUID("WireBase")) placement = tag.getUUID("WireBase");
        CompoundTag ids = tag.getCompound("WireIds");
        for (long value : tag.getLongArray("Leads")) {
            BlockPos linked = BlockPos.of(value);
            if (!linked.equals(worldPosition) && worldPosition.distSqr(linked) <= 4096) links.add(linked);
            if (links.contains(linked) && ids.hasUUID(Long.toString(value)))
                serials.put(linked, ids.getUUID(Long.toString(value)));
            if (links.size() >= kind.maxLinks()) break;
        }
        mode = kind.terminal() ? tag.getInt("Mode") & 3 : AUTO;
        pending = Mth.clamp(tag.getInt("Pending"), 0, kind.capacity);
        if (level == null || level.isClientSide) {
            boolean external = false;
            for (BlockPos p : links) {
                if (!ClaimAccess.sameChunk(worldPosition, p)
                    || (worldPosition.getY() >> 4) != (p.getY() >> 4)) {
                    external = true;
                    break;
                }
            }
            leadBounds = null;
            if (spansSections != external) {
                spansSections = external;
                if (level != null) GridClient.refreshSection(this);
            }
        }
    }

    @Override public CompoundTag getUpdateTag(HolderLookup.Provider lookup) {
        CompoundTag tag = new CompoundTag();
        saveLinks(tag);
        return tag;
    }

    @Override public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override void tick(ServerLevel server) {
        if (!checked) {
            checked = true;
            Wiring wiring = Wiring.get(server);
            wiring.book.reconcile(this);
            if (server.dimension() == Level.OVERWORLD) wiring.network.observe(server, this);
        }
        if (managed()) return;
        if (links.isEmpty()) return;
        long now = server.getGameTime();
        // Keep both halves across a new boundary. Only affected nodes poll
        // for reactivation. Active links are checked before every dispatch.
        if (circuit != null && blocked != null && (now + phase) % 20 == 0) {
            for (BlockPos pos : blocked) {
                if (server.shouldTickBlocksAt(pos) && ClaimAccess.sameClaim(server, worldPosition, pos)) {
                    invalidate();
                    break;
                }
            }
        }
        // Never wake a distant chunk to prune a lead. When both ends are active
        // the reciprocal check discards a missing, changed or moved remote node.
        if ((now + phase) % 80 == 0) {
            WireBook book = Wiring.get(server).book;
            for (BlockPos p : new ArrayList<>(links)) {
                if (!server.shouldTickBlocksAt(p)
                        || server.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) == null) continue;
                WireNode node = nodeAt(server, p);
                if (serials.containsKey(p) || book.id(this, p) != null) {
                    if (node != null && !node.managed() && !node.links.contains(worldPosition)) book.repair(this, node);
                } else if (node == null || !node.links.contains(worldPosition) || !within(this, node)) {
                    links.remove(p);
                    changed();
                }
            }
        }
        if (links.isEmpty()) return;
        if (circuit == null) circuit = new Circuit(this, server, now);
        circuit.step(server, now);
    }

    @Override int reading(int channel) {
        if (level instanceof ServerLevel server && managed()) return Wiring.get(server).network.read(this, channel);
        LineDispatcher dispatcher = circuit == null ? null : circuit.dispatcher;
        return switch (channel) {
            case ENERGY -> pending;
            case RECEIVED -> circuit == null ? 0 : endpoint.drawn;
            case SENT -> circuit == null ? 0 : endpoint.sent;
            case STATUS -> mode == ISOLATE ? 4 : links.isEmpty() ? 0
                : circuit != null && (blocked != null || role == PROTECTED) ? 6 : online == 0 ? 1
                : dispatcher != null && dispatcher.flow == dispatcher.limit && dispatcher.demand > dispatcher.limit ? 5
                : dispatcher != null && dispatcher.flow > 0 ? 3 : 2;
            case FLOW -> dispatcher == null ? 0 : dispatcher.meanFlow();
            case DEMAND -> dispatcher == null ? 0 : dispatcher.meanDemand();
            case OFFER -> dispatcher == null ? 0 : dispatcher.meanSupply();
            case ISSUE -> blocked != null || role == PROTECTED ? 3 : dispatcher == null ? 0 : dispatcher.issue();
            case ISSUE_X -> worldPosition.getX();
            case ISSUE_Y -> worldPosition.getY();
            case ISSUE_Z -> worldPosition.getZ();
            case LIMIT -> dispatcher == null ? LineDispatcher.BASE : dispatcher.limit;
            case LINKS -> links.size();
            case ACTIVE_LINKS -> online;
            case SIZE -> circuit == null ? 1 : circuit.nodes.length;
            case MODE -> mode;
            case FUNCTION -> kind.relay() ? RELAY : circuit == null ? EMPTY : role;
            default -> 0;
        };
    }

    /** Each connected component is discovered iteratively, once per topology change.
     * Object ownership follows the loaded BEs. There is no static world reference. */
    private static final class Circuit {
        final WireNode[] nodes;
        final BlockPos[] chunks;
        final LineDispatcher dispatcher;
        private long lastTick = Long.MIN_VALUE;

        Circuit(WireNode first, ServerLevel server, long tick) {
            ArrayDeque<WireNode> queue = new ArrayDeque<>();
            ArrayList<WireNode> found = new ArrayList<>();
            ArrayList<Endpoint> ports = new ArrayList<>();
            LinkedHashMap<Long,BlockPos> representatives = new LinkedHashMap<>();
            int towers = 0;
            queue.add(first);
            first.circuit = this;
            while (!queue.isEmpty()) {
                WireNode node = queue.removeFirst();
                found.add(node);
                representatives.putIfAbsent(ChunkPos.asLong(node.worldPosition), node.worldPosition);
                if (node.served == tick) lastTick = tick;
                if (node.kind.terminal()) ports.add(node.endpoint);
                else if (node.kind == Kind.TOWER) towers++; // Wooden relays add reach only.
                node.online = 0;
                node.blocked = null;
                for (BlockPos pos : node.links) {
                    if (!server.shouldTickBlocksAt(pos)) continue;
                    WireNode other = nodeAt(server, pos);
                    if (other == null || other.managed() || !Wiring.get(server).book.connected(node, other)) continue;
                    if (!ClaimAccess.sameClaim(server, node.worldPosition, pos)) {
                        if (node.blocked == null) node.blocked = new ArrayList<>();
                        node.blocked.add(pos);
                        continue;
                    }
                    node.online++;
                    if (other.circuit == this) continue;
                    other.invalidate();
                    other.circuit = this;
                    queue.addLast(other);
                }
            }
            nodes = found.toArray(WireNode[]::new);
            chunks = representatives.values().toArray(BlockPos[]::new);
            dispatcher = new LineDispatcher(ports.toArray(Endpoint[]::new), towers);
        }

        void invalidate() {
            for (WireNode node : nodes) {
                if (node.circuit != this) continue;
                node.circuit = null;
                node.online = 0;
                node.endpoint.target = null;
            }
        }

        void step(ServerLevel server, long now) {
            if (lastTick == now) return;
            lastTick = now;
            for (BlockPos pos : chunks) {
                if (!server.shouldTickBlocksAt(pos) || !ClaimAccess.sameClaim(server, chunks[0], pos)) {
                    invalidate();
                    return;
                }
            }
            for (WireNode node : nodes) node.served = now;
            dispatcher.step();
        }
    }

    /** Cached port opposite the terminal's mounting face. Generator and
     * consumer taps are automatic. Bidirectional stores absorb spare energy
     * or cover actual shortfalls and never feed one another in auto mode. */
    private final class Endpoint extends LineDispatcher.Port {
        @Nullable IEnergyStorage target;
        @Override void sample() {
            role = EMPTY;
            target = null;
            if (mode == ISOLATE || !(level instanceof ServerLevel server)
                    || !server.shouldTickBlocksAt(support)) return;
            if (!permitted()) { role = PROTECTED; return; }
            if (cache == null) {
                cache = BlockCapabilityCache.create(Capabilities.EnergyStorage.BLOCK, server, support, facing,
                    () -> !isRemoved(), () -> {});
            }
            IEnergyStorage side = cache.getCapability();
            if (side instanceof Dock) return;
            target = side;
            boolean pull = side != null && side.canExtract();
            boolean push = side != null && side.canReceive();
            if (mode == COLLECT) role = SOURCE;
            else if (mode == FEED) role = LOAD;
            else if (pull && push) role = STORAGE;
            else if (pull || pending > 0 && !push) role = SOURCE;
            else if (push) role = LOAD;
            storage = role == STORAGE;
            if (role == SOURCE || storage) {
                offer = pending;
                if (pull && pending < kind.rate) {
                    offer += Mth.clamp(side.extractEnergy(kind.rate - pending, true), 0, kind.rate - pending);
                }
            }
            if (role == LOAD && pending > 0 && push) {
                int accepted = Mth.clamp(side.receiveEnergy(pending, false), 0, pending);
                if (accepted > 0) {
                    pending -= accepted;
                    energyChanged();
                }
            }
            if (role == LOAD || storage) {
                if (push) need = Mth.clamp(side.receiveEnergy(kind.rate, true), 0, kind.rate);
                else if (mode == FEED) need = kind.capacity - pending;
            }
        }

        @Override int withdraw(int request) {
            int held = Math.min(request, pending);
            if (held > 0) {
                pending -= held;
                energyChanged();
            }
            if (held == request || target == null) return held;
            return held + Mth.clamp(target.extractEnergy(request - held, false), 0, request - held);
        }

        @Override int send(int available) {
            if (target != null && target.canReceive()) return target.receiveEnergy(available, false);
            if (mode != FEED) return 0;
            int accepted = Math.min(available, kind.capacity - pending);
            pending += accepted;
            if (accepted > 0) energyChanged();
            return accepted;
        }

        @Override void giveBack(int surplus) {
            pending += surplus;
            energyChanged();
        }
    }

    /** An optional one-tick mailbox for other mods which only push or only pull.
     * Active Frontier generators and stores are handled directly by the circuit. */
    final class Dock implements IEnergyStorage {
        @Nullable private TowerPort mailbox() {
            if (isRemoved() || !(level instanceof ServerLevel server) || !server.getServer().isSameThread()
                    || !managed() || server.dimension() != Level.OVERWORLD) return null;
            return Wiring.get(server).network.mailbox(server, WireNode.this);
        }

        private boolean input(int effectiveRole) {
            return mode == COLLECT || mode == AUTO && effectiveRole != STORAGE && effectiveRole != LOAD;
        }

        boolean takesFromSource() {
            if (isRemoved() || links.isEmpty() || mode != AUTO && mode != COLLECT) return false;
            return !managed() || level instanceof ServerLevel server && Wiring.get(server).network.takes(server, WireNode.this);
        }
        boolean hasDispatched(long now) {
            return served == now || managed() && level instanceof ServerLevel server
                && Wiring.get(server).network.dispatched(WireNode.this, now);
        }

        @Override public int receiveEnergy(int offered, boolean simulate) {
            if (offered <= 0) return 0;
            TowerPort port = mailbox();
            if (port == null ? !permitted() || !input(role) : !input(port.role)) return 0;
            int accepted = Math.min(kind.capacity - (port == null ? pending : port.pending), offered);
            if (accepted > 0 && !simulate) {
                if (port != null) port.set(port.pending + accepted);
                else {
                    pending += accepted;
                    energyChanged();
                }
            }
            return accepted;
        }

        @Override public int extractEnergy(int requested, boolean simulate) {
            if (mode != FEED || requested <= 0) return 0;
            TowerPort port = mailbox();
            if (port == null && !permitted()) return 0;
            int taken = Math.min(requested, port == null ? pending : port.pending);
            if (taken > 0 && !simulate) {
                if (port != null) port.set(port.pending - taken);
                else {
                    pending -= taken;
                    energyChanged();
                }
            }
            return taken;
        }
        @Override public int getEnergyStored() {
            TowerPort port = mailbox();
            return port != null ? port.pending : permitted() ? pending : 0;
        }
        @Override public int getMaxEnergyStored() { return mailbox() != null || permitted() ? kind.capacity : 0; }
        @Override public boolean canExtract() { return mode == FEED && (mailbox() != null || permitted()); }
        @Override public boolean canReceive() {
            TowerPort port = mailbox();
            return port == null ? input(role) && permitted() : input(port.role);
        }
    }
}
