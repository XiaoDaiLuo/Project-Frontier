package dev.frontier.core;

import dev.ftb.mods.ftbchunks.api.ClaimedChunk;
import dev.ftb.mods.ftbchunks.api.FTBChunksAPI;
import dev.ftb.mods.ftblibrary.math.ChunkDimPos;
import dev.ftb.mods.ftbteams.api.FTBTeamsAPI;
import dev.ftb.mods.ftbteams.api.Team;
import dev.ftb.mods.ftbteams.api.TeamManager;
import dev.ftb.mods.ftbteams.api.event.TeamEvent;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/** Isolates optional mod classes so basic machinery still works without FTB. */
public final class FtbAccess {
    private FtbAccess() {}

    // Implemented by the claim and party mixins. Kept so older test fixtures still link.
    public interface ObservedClaim {}
    public interface ObservedManager {}
    public interface ObservedParty {}

    static void listen() {
        TeamEvent.CREATED.register(event -> {
            var data = event.getTeam().isPartyTeam() && !event.getTeam().isClientTeam() && event.getCreator() != null
                    ? eventData() : null;
            if (data != null) data.ownership(event.getTeam().getId(), event.getCreator().getUUID());
            IndustryLedger.regroup();
        });
        TeamEvent.PLAYER_CHANGED.register(event -> IndustryLedger.regroup());
        TeamEvent.OWNERSHIP_TRANSFERRED.register(event -> {
            var data = eventData();
            if (data != null) {
                UUID party = event.getTeam().getId(), before = data.lastOwner(party), after = event.getToProfile().getId();
                if (before != null) data.handOver(before, after);
                data.ownership(party, after);
            }
            IndustryLedger.regroup();
        });
        TeamEvent.DELETED.register(event -> {
            var team = event.getTeam();
            if (team.isPartyTeam() && !team.isClientTeam()) {
                var data = eventData();
                if (data != null) data.close(team.getId());
            }
            IndustryLedger.regroup();
        });
    }

    private static LedgerData eventData() {
        var api = FTBTeamsAPI.api();
        if (!api.isManagerLoaded()) return null;
        var server = api.getManager().getServer();
        return server.overworld() == null ? null : LedgerData.get(server);
    }

    /** A rank change never touches ownership. Rights are looked up live wherever they are used. */
    public static void revise(Team team) {
        IndustryLedger.regroup();
    }

    /** FTB Chunks hands claims over some time after a party forms or splits. Installations follow at once. */
    public static void changing(ClaimedChunk chunk) {
        if (chunk != null) IndustryLedger.regroup();
    }

    private static TeamManager manager(MinecraftServer server) {
        var api = FTBTeamsAPI.api();
        if (!api.isManagerLoaded()) return null;
        var manager = api.getManager();
        return manager.getServer() == server && LedgerData.get(server).writable() ? manager : null;
    }

    /** Legacy machines can name a party directly. Its captain must outlive it in the ledger. */
    static void remember(MinecraftServer server) {
        var manager = manager(server);
        if (manager == null) return;
        var data = LedgerData.get(server);
        for (var team : manager.getTeams())
            if (team.isPartyTeam() && head(team) != null) data.ownership(team.getId(), head(team));
    }

    /** The player whose account a team shares: its owner, or the player on their own. */
    private static UUID head(Team team) {
        if (team == null || !team.isValid()) return null;
        if (team.isPlayerTeam()) return team.getId();
        if (!team.isPartyTeam()) return null;
        UUID owner = team.getOwner();
        return owner == null || IndustryLedger.UNKNOWN_CLAIM.equals(owner) ? null : owner;
    }

    /**
     * Whoever stands behind a stored owner today. A stamp may name a player, a live party or a party
     * which has been disbanded since. All of them lead to a player, and that player to a current team.
     */
    static UUID holder(MinecraftServer server, UUID id) {
        var manager = manager(server);
        if (manager == null) return id;
        var named = manager.getTeamByID(id).orElse(null);
        UUID person = named != null && named.isValid() ? head(named) : LedgerData.get(server).lastOwner(id);
        // A player may have a current party even if their private team isn't exposed by getTeamByID.
        if (person == null && named == null) person = id;
        if (person == null) return id;
        UUID now = head(manager.getTeamForPlayerID(person).orElse(null));
        return now == null ? person : now;
    }

    static UUID effective(ServerPlayer player, boolean officer) {
        return effective(player.getServer(), player.getUUID(), officer);
    }

    static UUID effective(MinecraftServer server, UUID player, boolean officer) {
        var team = team(server, player);
        if (team == null) return null;
        var rank = team.getRankForPlayer(player);
        return (officer ? rank.isOfficerOrBetter() : rank.isMemberOrBetter()) ? head(team) : null;
    }

    private static Team team(MinecraftServer server, UUID player) {
        var manager = manager(server);
        return manager == null ? null : manager.getTeamForPlayerID(player).orElse(null);
    }

    /** The identifier FTB itself uses, for its own quest data only. */
    static UUID ftbId(ServerPlayer player) {
        var team = team(player.getServer(), player.getUUID());
        return head(team) == null ? null : team.getId();
    }

    static boolean active(MinecraftServer server, UUID id) {
        return head(team(server, IndustryLedger.holder(server, id))) != null;
    }

    static UUID claim(ServerLevel level, BlockPos pos) {
        var manager = manager(level.getServer());
        var api = FTBChunksAPI.api();
        if (manager == null || !api.isManagerLoaded()) return IndustryLedger.UNKNOWN_CLAIM;
        var chunk = api.getManager().getChunk(new ChunkDimPos(level, pos));
        if (chunk == null) return null;
        var team = chunk.getTeamData().getTeam();
        return head(team) == null ? IndustryLedger.UNKNOWN_CLAIM : IndustryLedger.holder(level.getServer(), team.getId());
    }

    static long claimEpoch(ServerLevel level, BlockPos pos, UUID owner) {
        var key = new ChunkDimPos(level, pos);
        return LedgerData.get(level.getServer()).claimEpoch(key.dimension().location().toString(),
                key.chunkPos().toLong(), owner);
    }
}
