package dev.frontier.tech;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.industry.Mill;
import dev.frontier.remote.RemoteWorks;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** A land change needs an on-site renewal. Changing team also needs a durable transfer receipt. */
public final class Binding {
    private final BlockEntity owner;
    private final List<BlockPos> offsets;
    private UUID team;
    private UUID operator;
    private long epoch;
    private BlockPos[] chunks;
    private BlockState footprint;
    private long[] claims = new long[0];
    private boolean invalid;

    public Binding(BlockEntity owner) { this(owner, List.of()); }
    public Binding(BlockEntity owner, List<BlockPos> offsets) {
        this.owner = owner;
        this.offsets = List.copyOf(offsets);
    }
    public UUID team() { return team; }
    public long epoch() { return epoch; }
    public boolean claimed() { return claims.length > 0 && claims[0] > 0; }
    private Iterable<BlockPos> parts(BlockState state) {
        return Mill.states(Mill.key(state), owner.getBlockPos(), Mill.facing(state), false, Mill.mirrored(state)).keySet();
    }
    private BlockPos[] occupied() {
        var state = owner.getBlockState();
        if (chunks == null || footprint != state && (Mill.formed(state) != Mill.formed(footprint)
                || Mill.facing(state) != Mill.facing(footprint) || Mill.mirrored(state) != Mill.mirrored(footprint))) {
            var pos = owner.getBlockPos();
            var unique = new LinkedHashMap<Long,BlockPos>();
            unique.put(ChunkPos.asLong(pos), pos);
            for (BlockPos offset : offsets) {
                BlockPos cell = pos.offset(offset);
                unique.putIfAbsent(ChunkPos.asLong(cell), cell);
            }
            if (Mill.formed(state)) for (BlockPos p : parts(state)) unique.putIfAbsent(ChunkPos.asLong(p), p);
            chunks = unique.values().toArray(BlockPos[]::new);
        }
        footprint = state;
        return chunks;
    }

    private boolean identity(ServerLevel level) {
        return !owner.isRemoved() && team != null && !invalid && IndustryLedger.active(level.getServer(), team)
                && epoch > 0 && IndustryLedger.epoch(level.getServer(), team) == epoch;
    }

    /** For a base machine, absence of a team system must not disable pre-research gameplay. */
    public boolean canManageInventory(ServerPlayer player) {
        return owner.getLevel() == player.serverLevel() && !invalid && !owner.isRemoved()
                && (team == null || identity(player.serverLevel()) && IndustryLedger.member(player, team));
    }

    boolean canDismantle(ServerPlayer player) {
        var level = player.serverLevel();
        var pos = owner.getBlockPos();
        if (!canManageInventory(player) || !Mill.permits(player, pos, owner.getBlockState())
                || RemoteWorks.managed(level, pos)) return false;
        if (team == null) return true;
        // The launcher drops only the controller. Its surrounding gantry remains in place.
        for (BlockPos cell : offsets.isEmpty() ? occupied() : new BlockPos[]{pos}) {
            if (!level.hasChunkAt(cell)) return false;
            UUID claim = IndustryLedger.claim(level, cell);
            if (claim != null && !team.equals(claim)) return false;
        }
        return true;
    }

    public boolean contact(ServerPlayer player) {
        ServerLevel level = player.serverLevel();
        var pos = owner.getBlockPos();
        var state = owner.getBlockState();
        if (invalid || owner.isRemoved() || owner.getLevel() != level || !level.hasChunkAt(pos)
                || level.getBlockEntity(pos) != owner || !Mill.permits(player, pos, state)
                || RemoteWorks.managed(level, pos)) return false;
        UUID who = IndustryLedger.team(player);
        if (who == null) return team == null;
        boolean transferred = team != null && (!team.equals(who) || epoch != IndustryLedger.epoch(level.getServer(), who));
        if (transferred && (!Mill.near(player, pos, state, 2) || !IndustryLedger.successor(player, team, epoch)))
            return false;
        for (BlockPos offset : offsets) {
            BlockPos cell = pos.offset(offset);
            if (!ClaimAccess.canEdit(player, cell) || RemoteWorks.managed(level, cell)) return false;
        }
        if (Mill.formed(state)) {
            if (!Mill.complete(level, pos, state)) return false;
            if (transferred) for (var cell : parts(state))
                if (RemoteWorks.managed(level, cell)) return false;
        }
        var positions = occupied();
        long[] current = new long[positions.length];
        boolean wild = false;
        for (int i = 0; i < positions.length; ++i) {
            UUID claim = IndustryLedger.claim(level, positions[i]);
            if (claim != null && !claim.equals(who)) return false;
            if (i == 0) wild = claim == null;
            if (wild != (claim == null)) return false;
            if (!wild && (current[i] = IndustryLedger.claimEpoch(level, positions[i])) <= 0) return false;
        }
        if (team == null || transferred || !java.util.Arrays.equals(current, claims)) {
            boolean renewed = team != null;
            long generation = IndustryLedger.epoch(level.getServer(), who);
            if (generation <= 0) return false;
            team = who;
            epoch = generation;
            claims = current;
            owner.setChanged();
            if (renewed) player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    transferred ? "已核实整账迁入凭据，设备由本队继受" : "已按当前机身占地重新授权"), true);
        }
        operator = wild ? player.getUUID() : null;
        return true;
    }

    /** Called again inside the server's accounting path. Never load a neighbouring chunk. */
    public boolean territory() {
        if (!(owner.getLevel() instanceof ServerLevel level) || !identity(level)) return false;
        BlockPos[] positions = occupied();
        if (claims.length != positions.length) return false;
        for (int i = 0; i < positions.length; ++i) {
            BlockPos pos = positions[i];
            if (!level.hasChunkAt(pos)) return false;
            UUID claim = IndustryLedger.claim(level, pos);
            if (claimed()) {
                if (!team.equals(claim) || claims[i] <= 0 || claims[i] != IndustryLedger.claimEpoch(level, pos)) return false;
            } else if (claim != null || claims[i] != 0) return false;
        }
        return true;
    }

    public boolean running() {
        if (!territory()) return false;
        ServerLevel level = (ServerLevel) owner.getLevel();
        return IndustryLedger.online(level.getServer(), team);
    }

    /** Wilderness trials require a local operator. Ordinary production follows real block ticking. */
    public boolean attended() {
        if (claimed()) return true;
        if (operator == null) return false;
        ServerLevel level = (ServerLevel) owner.getLevel();
        BlockPos pos = owner.getBlockPos();
        var p = level.getServer().getPlayerList().getPlayer(operator);
        if (p != null && p.serverLevel() == level && pos.distToCenterSqr(p.position()) <= 64 && p.isAlive()
                && IndustryLedger.member(p, team) && ClaimAccess.canEdit(p, pos)) return true;
        // A wilderness trial must be explicitly resumed on site after leaving or reloading.
        operator = null;
        return false;
    }

    public boolean transfer() {
        return !owner.isRemoved() && !invalid && (team == null || running());
    }

    public void save(CompoundTag data) {
        if (team != null) {
            data.putUUID("TechTeam", team);
            data.putLong("TechEpoch", epoch);
            data.putLongArray("TechClaims", claims);
        }
        if (invalid) data.putBoolean("TechInvalid", true);
    }

    public void load(CompoundTag data) {
        operator = null;
        team = data.hasUUID("TechTeam") ? data.getUUID("TechTeam") : null;
        epoch = data.getLong("TechEpoch");
        claims = data.getLongArray("TechClaims");
        chunks = null;
        invalid = data.getBoolean("TechInvalid") || team == null && (data.contains("TechTeam") || epoch != 0)
                || team != null && epoch <= 0;
    }
}
