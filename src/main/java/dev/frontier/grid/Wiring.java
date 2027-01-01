package dev.frontier.grid;

import dev.frontier.core.IndustryLedger;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.energy.EnergyStorage;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import org.jetbrains.annotations.Nullable;

/** Server thread only. A server owns one address index, including sleeping towers. */
public final class Wiring {
    private static final Map<MinecraftServer, Wiring> SERVERS = new IdentityHashMap<>();

    @FunctionalInterface
    public interface RemotePort {
        /** null only for an unmanaged address. A closed managed address must return CLOSED. */
        @Nullable IEnergyStorage port(ServerLevel level, UUID team, BlockPos machine, Direction face);
    }
    public static final IEnergyStorage CLOSED = new EnergyStorage(0, 0);
    private static volatile RemotePort remote;
    public static void bindRemote(RemotePort provider) {
        remote = java.util.Objects.requireNonNull(provider);
    }
    static IEnergyStorage remote(ServerLevel level, UUID team, BlockPos machine, Direction face) {
        RemotePort provider = remote;
        return provider == null ? null : provider.port(level, team, machine, face);
    }

    public static void init(IEventBus bus) {
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGH, Wiring::dispatch);
        NeoForge.EVENT_BUS.addListener(Wiring::breaking);
        NeoForge.EVENT_BUS.addListener(Wiring::stopped);
    }

    final WireBook book;
    final TowerNetwork network;
    private final Map<ServerLevel, ArrayList<WireNode>> replacing = new IdentityHashMap<>();
    private Wiring(MinecraftServer server) {
        CompoundTag root = IndustryLedger.global(server, "wiring");
        book = new WireBook(server, section(root, "Lines"));
        network = new TowerNetwork(server, section(root, "Network"), book);
    }

    static CompoundTag section(CompoundTag parent, String key) {
        if (!parent.contains(key)) parent.put(key, new CompoundTag());
        if (parent.get(key) instanceof CompoundTag nbt) return nbt;
        throw new IllegalStateException("Corrupt wiring section " + key);
    }

    static Wiring get(ServerLevel level) {
        MinecraftServer server = level.getServer();
        if (!server.isSameThread()) throw new IllegalStateException("Off-thread wiring access");
        return SERVERS.computeIfAbsent(server, Wiring::new);
    }

    public static boolean registered(ServerLevel level, BlockPos root) {
        return level.dimension() == Level.OVERWORLD && get(level).network.has(root);
    }

    /** Immutable addresses for the endpoint scheduler. A relay never requests a ticket. */
    public record Terminal(BlockPos machine, BlockPos tap, Direction side, UUID team) {}
    public static List<Terminal> terminals(ServerLevel level) {
        return level.dimension() == Level.OVERWORLD ? get(level).network.terminals() : List.of();
    }

    /** Only true inside a dispatch which already verified both sides of this exact port.
     * A loaded machine may have a sleeping tap just over the chunk border. */
    public static boolean liveTap(ServerLevel level, BlockPos machine, BlockPos tap) {
        if (level.dimension() != Level.OVERWORLD || !level.getServer().isSameThread()) return false;
        Wiring wiring = SERVERS.get(level.getServer());
        return wiring != null && wiring.network.liveTap(machine, tap);
    }

    private static final boolean CLAIMS = ModList.get().isLoaded("ftbchunks");
    private static final boolean TEAMS = ModList.get().isLoaded("ftbteams");

    static UUID land(ServerLevel level, BlockPos pos) {
        return CLAIMS ? IndustryLedger.claim(level, pos) : null;
    }

    static UUID owner(ServerLevel level, BlockPos pos) {
        return CLAIMS ? IndustryLedger.deviceOwner(level, pos) : null;
    }

    static UUID team(ServerPlayer player) {
        return TEAMS ? IndustryLedger.team(player) : player.getUUID();
    }

    static boolean allowed(UUID owner, UUID team) {
        return team != null && !IndustryLedger.UNKNOWN_CLAIM.equals(team)
            && (owner == null || IndustryLedger.same(owner, team));
    }

    private static void breaking(BlockEvent.BreakEvent event) {
        var block = event.getState().getBlock();
        if (!(block instanceof PylonColumn || block instanceof GridBlock grid && grid.kind.node())
                || !(event.getLevel() instanceof ServerLevel level)) return;
        BlockPos root = PylonColumn.root(event.getPos(), event.getState());
        WireNode node = WireNode.nodeAt(level, root);
        if (node != null && !node.canRemove(event.getPlayer())) {
            event.setCanceled(true);
            event.getPlayer().displayClientMessage(text("issue.3"), true);
        }
    }

    static MutableComponent text(String key, Object... args) {
        return Component.translatable("wiring.frontier." + key, args);
    }

    private static void dispatch(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel level)) return;
        Wiring wiring = get(level);
        var candidates = wiring.replacing.remove(level);
        if (candidates != null) {
            for (WireNode old : candidates) {
                BlockPos p = old.getBlockPos();
                if (level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) == null) continue;
                WireNode now = WireNode.nodeAt(level, old.getBlockPos());
                if (now == null || !old.placement.equals(now.placement)) wiring.dismantle(level, old);
            }
        }
        if (level.dimension() == Level.OVERWORLD && level.tickRateManager().runsNormally()) wiring.network.step(level);
    }

    void dismantle(ServerLevel level, WireNode node) {
        if (level.restoringBlockSnapshots) return;
        if (level.captureBlockSnapshots) {
            replacing.computeIfAbsent(level, k -> new ArrayList<>()).add(node);
            return;
        }
        if (node.managed()) network.removed(level, node);
        book.dismantle(level, node);
    }

    private static void stopped(ServerStoppedEvent event) {
        SERVERS.remove(event.getServer());
    }
}
