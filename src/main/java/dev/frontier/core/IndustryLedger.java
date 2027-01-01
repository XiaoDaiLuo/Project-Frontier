package dev.frontier.core;

import com.mojang.logging.LogUtils;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.ServerLifecycleHooks;

/**
 * Server-thread API. Store identifiers across ticks, never references to a previous world or team.
 *
 * <p>A team is known here by the player who owns it, so forming or disbanding a party changes nothing
 * for that player's machines, stock and research. Devices keep the identifier they were registered
 * with. Never compare two stored identifiers directly: {@link #same} resolves who they stand for now.
 */
public final class IndustryLedger {
    /** Only null means confirmed wilderness. This value never identifies a valid team. */
    public static final UUID UNKNOWN_CLAIM = new UUID(0, 0);
    private static boolean teams, chunks;
    private static final int SETTLE_PERIOD = 100;
    private static final Map<UUID, UUID> holders = new HashMap<>();
    // Resolving the same claim on all sides of hundreds of moving belts should cost one FTB lookup.
    // Server thread only. Never cache an unavailable result or keep a level between ticks.
    private static final Map<ServerLevel, Long2ObjectOpenHashMap<UUID>> lands = new java.util.IdentityHashMap<>();
    private static MinecraftServer resolved;
    private static boolean unsettled;
    private static int changes;

    private IndustryLedger() {}

    public static void init(IEventBus bus) {
        teams = ModList.get().isLoaded("ftbteams");
        chunks = teams && ModList.get().isLoaded("ftbchunks");
        if (teams) bus.addListener((FMLCommonSetupEvent event) -> event.enqueueWork(FtbAccess::listen));
        NeoForge.EVENT_BUS.addListener(LedgerCommands::register);
        // FTB's Architectury right-click hook runs at HIGH. Handle only our local operator screens.
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, MachineMaintenance::inspect);
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> {
            var server = event.getServer();
            LedgerData.get(server).beginSession();
            regroup();
            settle(server);
            checkpoint(server);
        });
        // Before anything else looks up an owner in this tick.
        NeoForge.EVENT_BUS.addListener(EventPriority.HIGHEST, (ServerTickEvent.Pre event) -> {
            holders.clear();
            lands.clear();
            if (unsettled) changes++;
            if (unsettled || event.getServer().getTickCount() % SETTLE_PERIOD == 0) settle(event.getServer());
        });
        NeoForge.EVENT_BUS.addListener((ServerStoppedEvent event) -> {
            MachineMaintenance.clear();
            holders.clear();
            lands.clear();
            resolved = null;
        });
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> LedgerData.get(event.getServer()).stopping());
    }

    /** Membership moved. Forget who stands for whom and bring accounts together on the next tick. */
    static void regroup() {
        holders.clear();
        lands.clear();
        unsettled = true;
        changes++;
    }

    /** Changes whenever teams may have been rearranged, for structures which group devices by owner. */
    public static int changes() { return changes; }

    private static void settle(MinecraftServer server) {
        if (!teams || server.overworld() == null) return;
        unsettled = false;
        try {
            FtbAccess.remember(server);
        } catch (RuntimeException | LinkageError unavailable) {
            return;
        }
        var data = LedgerData.get(server);
        for (String key : data.teams()) {
            UUID old = UUID.fromString(key), now = holder(server, old);
            if (!active(server, now)) continue;
            if (old.equals(now)) {
                data.prune(old, who -> same(who, old));
                continue;
            }
            if (data.fold(old, now)) LogUtils.getLogger().info("Frontier account {} now follows {}", old, now);
        }
    }

    /** The player whose account a stored identifier belongs to today. Unknown identifiers stand for themselves. */
    static UUID holder(MinecraftServer server, UUID id) {
        if (!teams || id == null || UNKNOWN_CLAIM.equals(id) || server == null || !server.isSameThread()) return id;
        if (resolved != server) {
            holders.clear();
            resolved = server;
        }
        // FTB reports a change halfway through making it. Look everything up afresh until the next tick.
        UUID known = unsettled ? null : holders.get(id);
        if (known != null) return known;
        UUID now;
        try {
            now = FtbAccess.holder(server, id);
        } catch (RuntimeException | LinkageError unavailable) {
            return id;
        }
        if (!unsettled) holders.put(id, now);
        return now;
    }

    public static UUID holder(UUID id) {
        return holder(ServerLifecycleHooks.getCurrentServer(), id);
    }

    /** Whether two stored owners are one team now. Never true for a missing or unverifiable owner. */
    public static boolean same(UUID a, UUID b) {
        if (a == null || b == null || UNKNOWN_CLAIM.equals(a) || UNKNOWN_CLAIM.equals(b)) return false;
        return a.equals(b) || holder(a).equals(holder(b));
    }

    /** The team holds a claim on this exact chunk. Wilderness belongs to nobody. */
    public static boolean owns(ServerLevel level, BlockPos pos, UUID team) {
        return same(team, claim(level, pos));
    }

    private static boolean present(ServerPlayer player) {
        if (player == null || player instanceof FakePlayer || player.isSpectator() || player.isRemoved()) return false;
        var server = player.getServer();
        return server != null && server.isSameThread() && player.connection != null && !player.hasDisconnected()
                && server.getPlayerList().getPlayer(player.getUUID()) == player;
    }

    /** Null when no effective, live membership can be verified. */
    public static UUID team(ServerPlayer player) {
        return effective(player, false);
    }

    private static UUID effective(ServerPlayer player, boolean officer) {
        if (!teams || !present(player)) return null;
        try {
            return FtbAccess.effective(player, officer);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    /** FTB's identifier for quest data. New wilderness machines must use the player's UUID. */
    public static UUID ftbTeam(ServerPlayer player) {
        if (!teams || !present(player)) return null;
        try {
            return FtbAccess.ftbId(player);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    public static UUID claim(ServerLevel level, BlockPos pos) {
        if (!chunks || level == null || pos == null || !level.getServer().isSameThread()) return UNKNOWN_CLAIM;
        try {
            if (unsettled) return FtbAccess.claim(level, pos);
            var index = lands.computeIfAbsent(level, ignored -> new Long2ObjectOpenHashMap<>());
            long chunk = ChunkPos.asLong(pos);
            if (index.containsKey(chunk)) return index.get(chunk);
            UUID result = FtbAccess.claim(level, pos);
            if (!UNKNOWN_CLAIM.equals(result)) index.put(chunk, result);
            return result;
        } catch (RuntimeException | LinkageError unavailable) {
            return UNKNOWN_CLAIM;
        }
    }

    /** Called on successful placement. A later interaction must never reassign a personal machine. */
    public static void stamp(BlockEntity be, ServerPlayer player) { DeviceIdentity.stamp(be, player); }
    /** Original builder, or a legacy registration if the original player was never recorded. */
    public static UUID placer(BlockEntity be) { return DeviceIdentity.placer(be); }
    /** True if the builder placed this machine outside any claim. */
    public static boolean personal(BlockEntity be) { return DeviceIdentity.personal(be); }
    /** Loaded device owner including multi-block ports. Compare via same(), never raw UUID equality. */
    public static UUID deviceOwner(ServerLevel level, BlockPos pos) { return DeviceIdentity.owner(level, pos); }

    /** Operator access to a local machine panel only. Never use this to authorize accounts or automation. */
    public static boolean maintenance(ServerPlayer player, BlockPos pos) {
        return present(player) && MachineMaintenance.allowed(player, pos);
    }

    /** Positive for a verifiable claim. Zero is never a valid binding. */
    public static long claimEpoch(ServerLevel level, BlockPos pos) {
        UUID owner = claim(level, pos);
        if (owner == null || UNKNOWN_CLAIM.equals(owner)) return 0;
        try {
            return FtbAccess.claimEpoch(level, pos, owner);
        } catch (RuntimeException | LinkageError unavailable) {
            return 0;
        }
    }

    public static boolean member(ServerPlayer player, UUID team) {
        return same(team, team(player));
    }

    public static boolean manager(ServerPlayer player, UUID team) {
        return same(team, effective(player, true));
    }

    /** Existing automation grants only. These overloads do not establish online presence. */
    public static boolean member(MinecraftServer server, UUID player, UUID team) {
        return authorized(server, player, team, false);
    }

    public static boolean manager(MinecraftServer server, UUID player, UUID team) {
        return authorized(server, player, team, true);
    }

    private static boolean authorized(MinecraftServer server, UUID player, UUID team, boolean officer) {
        if (!teams || server == null || !server.isSameThread() || player == null || team == null) return false;
        var connected = server.getPlayerList().getPlayer(player);
        if (connected != null && !present(connected)) return false;
        try {
            return same(team, FtbAccess.effective(server, player, officer));
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    public static boolean online(MinecraftServer server, UUID team) {
        if (team == null || !server.isSameThread()) return false;
        for (var player : server.getPlayerList().getPlayers()) if (member(player, team)) return true;
        return false;
    }

    /** Somebody can still be found behind this owner. */
    public static boolean active(MinecraftServer server, UUID team) {
        if (!teams || team == null || UNKNOWN_CLAIM.equals(team) || !server.isSameThread()) return false;
        try {
            return FtbAccess.active(server, team);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /** The shared account of a team: research, stock, permits. Not an authorization check. */
    public static CompoundTag account(MinecraftServer server, UUID team, String section) {
        return LedgerData.get(server).account(holder(server, team), section);
    }

    /** Pages of physical installations stay under the identifier they were registered with. */
    public static CompoundTag pages(MinecraftServer server, UUID registered, String section) {
        return LedgerData.get(server).account(registered, section);
    }

    /** Bring a device's saved row to the team that owns the device now. */
    public static boolean fetch(MinecraftServer server, UUID team, String section, String table, String address,
                                String seal, UUID serial) {
        return fetch(server,team,section,table,address,seal,serial,null);
    }

    /** Called once after the source seal and empty destination are verified,
     * while an installed device's old account still owns its row. */
    public static boolean fetch(MinecraftServer server, UUID team, String section, String table, String address,
                                String seal, UUID serial, java.util.function.BiPredicate<UUID,CompoundTag> beforeMove) {
        return serial != null && active(server, team)
                && LedgerData.get(server).fetch(holder(server, team), section, table, address, seal, serial,beforeMove);
    }

    public static CompoundTag personal(ServerPlayer player, String section) {
        return LedgerData.get(player.serverLevel().getServer()).personal(player.getUUID(), section);
    }

    public static CompoundTag global(MinecraftServer server, String section) {
        return LedgerData.get(server).global(section);
    }

    public static void dirty(MinecraftServer server) {
        LedgerData.get(server).setDirty();
    }

    /** Durable joint save. Zero on failure. Never treats external player, chunk or FTB files as committed. */
    public static long checkpoint(MinecraftServer server) {
        var data = LedgerData.get(server);
        return data.flush(LedgerData.path(server)) ? data.checkpoint() : 0;
    }

    public static UUID world(MinecraftServer server) {
        return LedgerData.get(server).world();
    }

    public static long epoch(MinecraftServer server, UUID team) {
        return LedgerData.get(server).team(holder(server, team)).getLong("Generation");
    }

    public static long revision(MinecraftServer server, UUID team) {
        return LedgerData.get(server).team(holder(server, team)).getLong("Revision");
    }

    public static boolean unlocked(MinecraftServer server, UUID team, String key) {
        return key != null && active(server, team) && LedgerData.get(server).unlocked(holder(server, team), key);
    }

    /** Research calls this only after the payment has committed on the same server thread. */
    public static void unlock(MinecraftServer server, UUID team, String key) {
        if (key == null || !key.matches("[A-Z][A-Z0-9_]{0,63}") || !active(server, team)) return;
        LedgerData.get(server).unlock(holder(server, team), key);
    }
}
