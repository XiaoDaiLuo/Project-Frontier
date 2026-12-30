package dev.frontier.core;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModList;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

/** Server-thread API. Store identifiers across ticks, never references to a previous world or team. */
public final class IndustryLedger {
    /** Only null means confirmed wilderness. This value never identifies a valid team. */
    public static final UUID UNKNOWN_CLAIM = new UUID(0, 0);
    private static boolean teams, chunks;

    private IndustryLedger() {}

    public static void init(IEventBus bus) {
        teams = ModList.get().isLoaded("ftbteams");
        chunks = teams && ModList.get().isLoaded("ftbchunks");
        if (teams) bus.addListener((FMLCommonSetupEvent event) -> event.enqueueWork(FtbAccess::listen));
        NeoForge.EVENT_BUS.addListener(LedgerCommands::register);
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent event) -> {
            var server = event.getServer();
            LedgerData.get(server).beginSession();
            checkpoint(server);
        });
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent event) -> LedgerData.get(event.getServer()).stopping());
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

    public static UUID claim(ServerLevel level, BlockPos pos) {
        if (!chunks || level == null || pos == null || !level.getServer().isSameThread()) return UNKNOWN_CLAIM;
        try {
            return FtbAccess.claim(level, pos);
        } catch (RuntimeException | LinkageError unavailable) {
            return UNKNOWN_CLAIM;
        }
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
        return team != null && team.equals(team(player));
    }

    public static boolean manager(ServerPlayer player, UUID team) {
        return team != null && team.equals(effective(player, true));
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
            return team.equals(FtbAccess.effective(server, player, officer));
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    public static boolean online(MinecraftServer server, UUID team) {
        if (team == null || !server.isSameThread()) return false;
        for (var player : server.getPlayerList().getPlayers()) if (member(player, team)) return true;
        return false;
    }

    /** An inactive personal team keeps its inventory but cannot operate it. */
    public static boolean active(MinecraftServer server, UUID team) {
        if (!teams || team == null || UNKNOWN_CLAIM.equals(team) || !server.isSameThread()) return false;
        try {
            return FtbAccess.active(server, team);
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /** Raw storage, not an authorization check. Validate the actor or device before spending. */
    public static CompoundTag account(MinecraftServer server, UUID team, String section) {
        return LedgerData.get(server).account(team, section);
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

    /** A detached personal account or the last owner's closed party, to an empty destination only. */
    public static boolean transfer(ServerPlayer player, UUID from, UUID to) {
        if (from == null || to == null || !manager(player, to) || !player.isAlive() || player.hasInfiniteMaterials()) {
            return false;
        }
        var server = player.serverLevel().getServer();
        var data = LedgerData.get(server);
        var actor = player.getUUID();
        try {
            if (!FtbAccess.movable(server, actor, from, to)) return false;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
        return data.transferAndSave(actor, from, to, LedgerData.path(server));
    }

    /** Eligibility for on-site re-registration only. Caller must still validate range, access and all cells. */
    public static boolean successor(ServerPlayer player, UUID oldTeam, long oldEpoch) {
        UUID current = team(player);
        return current != null && player.isAlive() && LedgerData.get(player.serverLevel().getServer())
                .successor(oldTeam, oldEpoch, current);
    }

    public static UUID world(MinecraftServer server) {
        return LedgerData.get(server).world();
    }

    public static long epoch(MinecraftServer server, UUID team) {
        return LedgerData.get(server).team(team).getLong("Generation");
    }

    public static long revision(MinecraftServer server, UUID team) {
        return LedgerData.get(server).team(team).getLong("Revision");
    }

    public static boolean unlocked(MinecraftServer server, UUID team, String key) {
        return key != null && active(server, team) && LedgerData.get(server).unlocked(team, key);
    }

    /** Research calls this only after the payment has committed on the same server thread. */
    public static void unlock(MinecraftServer server, UUID team, String key) {
        if (key == null || !key.matches("[A-Z][A-Z0-9_]{0,63}") || !active(server, team)) return;
        LedgerData.get(server).unlock(team, key);
    }
}
