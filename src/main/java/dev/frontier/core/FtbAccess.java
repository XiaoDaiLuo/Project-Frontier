package dev.frontier.core;

import dev.ftb.mods.ftbchunks.api.FTBChunksAPI;
import dev.ftb.mods.ftbchunks.api.ClaimedChunk;
import dev.ftb.mods.ftbchunks.data.ClaimedChunkManagerImpl;
import dev.ftb.mods.ftblibrary.math.ChunkDimPos;
import dev.ftb.mods.ftblibrary.snbt.SNBT;
import dev.ftb.mods.ftbteams.api.FTBTeamsAPI;
import dev.ftb.mods.ftbteams.api.Team;
import dev.ftb.mods.ftbteams.api.TeamManager;
import dev.ftb.mods.ftbteams.api.event.TeamEvent;
import dev.ftb.mods.ftbteams.data.TeamManagerImpl;
import java.nio.file.Files;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Isolates optional mod classes so basic machinery still works without FTB. */
public final class FtbAccess {
    private FtbAccess() {}

    // Concrete checks allow an incompatible optional mixin to disable delegation, not bypass a check.
    public interface ObservedClaim {}
    public interface ObservedManager {}
    public interface ObservedParty {}

    static void listen() {
        TeamEvent.CREATED.register(event -> {
            if (event.getTeam().isPartyTeam() && !event.getTeam().isClientTeam() && event.getCreator() != null) {
                var data = eventData();
                if (data != null) data.found(event.getTeam().getId(), event.getCreator().getUUID());
            }
        });
        TeamEvent.PLAYER_CHANGED.register(event -> {
            revise(event.getTeam());
            event.getPreviousTeam().ifPresent(FtbAccess::revise);
        });
        TeamEvent.OWNERSHIP_TRANSFERRED.register(event -> {
            var data = eventData();
            if (data != null) data.ownership(event.getTeam().getId(), event.getToProfile().getId());
        });
        TeamEvent.DELETED.register(event -> {
            var team = event.getTeam();
            if (team.isPartyTeam() && !team.isClientTeam()) {
                var data = eventData();
                if (data != null) data.close(team.getId());
            }
        });
    }

    private static LedgerData eventData() {
        var api = FTBTeamsAPI.api();
        if (!api.isManagerLoaded()) return null;
        var server = api.getManager().getServer();
        return server.overworld() == null || manager(server) == null ? null : LedgerData.get(server);
    }

    public static void revise(Team team) {
        if (team.isClientTeam() || team.isServerTeam()) return;
        var data = eventData();
        if (data != null) data.revise(team.getId());
    }

    public static void changing(ClaimedChunk chunk) {
        if (chunk == null) return;
        var server = chunk.getTeamData().getTeamManager().getServer();
        if (server.overworld() == null || manager(server) != chunk.getTeamData().getTeamManager()) return;
        var key = chunk.getPos();
        LedgerData.get(server).changeClaim(key.dimension().location().toString(), key.chunkPos().toLong());
    }

    private static TeamManager manager(MinecraftServer server) {
        var api = FTBTeamsAPI.api();
        if (!api.isManagerLoaded()) return null;
        var manager = api.getManager();
        if (manager.getServer() != server || !(manager instanceof TeamManagerImpl impl)) return null;
        var data = LedgerData.get(server);
        UUID id = manager.getId();
        return data.verifyManager(manager, id, () -> {
            // 2101.1.12 lazily allocates an ID but getId() does not mark the manager dirty.
            // A dedicated world with no players would otherwise get a different ID on every boot.
            var path = server.getWorldPath(TeamManagerImpl.FOLDER_NAME).resolve("ftbteams.snbt");
            if (Files.notExists(path)) {
                impl.markDirty();
                impl.saveNow();
            }
            var saved = SNBT.read(path);
            return saved != null && id.toString().equals(saved.getString("id"));
        }) ? manager : null;
    }

    private static boolean current(TeamManager manager, Team team) {
        if (team == null || !team.isValid() || (!team.isPlayerTeam() && !team.isPartyTeam())) return false;
        if (team.isPartyTeam() && !(team instanceof ObservedParty)) return false;
        UUID id = team.getId();
        if (!id.equals(team.getTeamId()) || manager.getTeamByID(id).orElse(null) != team) return false;
        UUID owner = team.isPlayerTeam() ? id : team.getOwner();
        return owner != null && !IndustryLedger.UNKNOWN_CLAIM.equals(owner) &&
                LedgerData.get(manager.getServer()).bind(manager.getId(), id, owner);
    }

    static UUID effective(ServerPlayer player, boolean officer) {
        return effective(player.getServer(), player.getUUID(), officer);
    }

    static UUID effective(MinecraftServer server, UUID player, boolean officer) {
        var manager = manager(server);
        if (manager == null) return null;
        var team = manager.getTeamForPlayerID(player).orElse(null);
        if (!current(manager, team)) return null;
        var rank = team.getRankForPlayer(player);
        return (officer ? rank.isOfficerOrBetter() : rank.isMemberOrBetter()) ? team.getId() : null;
    }

    static boolean active(MinecraftServer server, UUID id) {
        var manager = manager(server);
        return manager != null && current(manager, manager.getTeamByID(id).orElse(null));
    }

    static boolean movable(MinecraftServer server, UUID actor, UUID from, UUID target) {
        var manager = manager(server);
        if (manager == null) return false;
        var source = manager.getTeamByID(from).orElse(null);
        if (actor.equals(from)) {
            return source != null && source.isValid() && source.isPlayerTeam() && target.equals(source.getTeamId());
        }
        return source == null;
    }

    static UUID claim(ServerLevel level, BlockPos pos) {
        var manager = manager(level.getServer());
        var api = FTBChunksAPI.api();
        if (manager == null || !api.isManagerLoaded()) return IndustryLedger.UNKNOWN_CLAIM;
        var chunks = api.getManager();
        if (!(chunks instanceof ClaimedChunkManagerImpl registry) || registry.getTeamManager() != manager) {
            return IndustryLedger.UNKNOWN_CLAIM;
        }
        LedgerData.get(level.getServer()).observeManagers(manager, chunks);
        var chunk = chunks.getChunk(new ChunkDimPos(level, pos));
        if (chunk == null) return null;
        var data = chunk.getTeamData();
        if (data.getManager() != chunks || data.getTeamManager() != manager) return IndustryLedger.UNKNOWN_CLAIM;
        var team = data.getTeam();
        return current(manager, team) ? team.getId() : IndustryLedger.UNKNOWN_CLAIM;
    }

    static long claimEpoch(ServerLevel level, BlockPos pos, UUID owner) {
        var key = new ChunkDimPos(level, pos);
        var chunks = FTBChunksAPI.api().getManager();
        var chunk = chunks.getChunk(key);
        if (!(chunks instanceof ObservedManager) || !(chunk instanceof ObservedClaim)
                || !owner.equals(chunk.getTeamData().getTeam().getId())) return 0;
        return LedgerData.get(level.getServer()).claimEpoch(key.dimension().location().toString(),
                key.chunkPos().toLong(), owner, chunk.getTimeClaimed());
    }
}
