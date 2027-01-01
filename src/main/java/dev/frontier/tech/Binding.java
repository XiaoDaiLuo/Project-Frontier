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

/**
 * Machines installed on team land belong to that land. Wilderness installations follow their builder
 * through changes of party. Enclosing one with another team's claim blocks it without transferring it.
 */
public final class Binding {
    private final BlockEntity owner;
    private final List<BlockPos> offsets;
    private UUID team;
    private long epoch;
    private BlockPos[] chunks;
    private BlockState footprint;
    private long[] claims = new long[0];
    private boolean personal;
    private boolean invalid;

    public Binding(BlockEntity owner) { this(owner, List.of()); }
    public Binding(BlockEntity owner, List<BlockPos> offsets) {
        this.owner = owner;
        this.offsets = List.copyOf(offsets);
    }
    public UUID team() { return team; }
    public long epoch() { return epoch; }
    public boolean claimed() { return claims.length > 0 && claims[0] > 0; }
    public boolean personal() { return personal; }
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
        return !owner.isRemoved() && team != null && !invalid && IndustryLedger.active(level.getServer(), team);
    }

    /** Take the current land into account. False while a part is unloaded, unverifiable or on foreign ground. */
    private boolean adopt(ServerLevel level) {
        if (team == null || invalid || owner.isRemoved()) return false;
        var positions = occupied();
        long[] current = new long[positions.length];
        UUID land = null;
        for (int i = 0; i < positions.length; ++i) {
            if (!level.hasChunkAt(positions[i])) return false;
            UUID claim = IndustryLedger.claim(level, positions[i]);
            if (claim == null) continue;
            if (IndustryLedger.UNKNOWN_CLAIM.equals(claim) || land != null && !IndustryLedger.same(land,claim)) return false;
            land = claim;
            if ((current[i] = IndustryLedger.claimEpoch(level, positions[i])) <= 0) return false;
        }
        if (!personal && current[0] == 0) {
            // A released claim no longer speaks for the builder. Legacy records without a builder
            // keep their existing registration. Never let a claimed corner take the unclaimed core.
            UUID builder = IndustryLedger.placer(owner);
            if (builder != null && !builder.equals(team)) register(level, builder);
        }
        if (land != null && !IndustryLedger.same(team, land)) {
            // Claiming a corner stops a machine that reaches into it. It does not hand the machine over.
            if (personal || current[0] == 0) return false;
            register(level, land);
        }
        if (!java.util.Arrays.equals(current, claims)) {
            claims = current;
            owner.setChanged();
        }
        return true;
    }

    private void register(ServerLevel level, UUID who) {
        team = who;
        epoch = IndustryLedger.epoch(level.getServer(), who);
        owner.setChanged();
    }

    /** For a base machine, absence of a team system must not disable pre-research gameplay. */
    public boolean canManageInventory(ServerPlayer player) {
        if (owner.getLevel() != player.serverLevel() || invalid || owner.isRemoved()) return false;
        if (team == null) {
            UUID builder = IndustryLedger.placer(owner);
            return builder == null || IndustryLedger.member(player, IndustryLedger.deviceOwner(player.serverLevel(), owner.getBlockPos()));
        }
        return adopt(player.serverLevel()) && identity(player.serverLevel()) && IndustryLedger.member(player, team);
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
            if (claim != null && !IndustryLedger.same(team, claim)) return false;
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
        if (who == null) return team == null && IndustryLedger.placer(owner) == null;
        boolean transferred = team != null && !IndustryLedger.same(team, who);
        for (BlockPos offset : offsets) {
            BlockPos cell = pos.offset(offset);
            if (!ClaimAccess.canEdit(player, cell) || RemoteWorks.managed(level, cell)) return false;
        }
        if (Mill.formed(state)) {
            if (!Mill.complete(level, pos, state)) return false;
            if (transferred) for (var cell : parts(state))
                if (RemoteWorks.managed(level, cell)) return false;
        }
        boolean wild = IndustryLedger.claim(level, pos) == null;
        for (BlockPos cell : occupied()) {
            UUID claim = IndustryLedger.claim(level, cell);
            if (claim != null && !IndustryLedger.same(who, claim)) return false;
        }
        // Nobody may walk off with another player's machine in the wilderness.
        if (transferred && (personal || wild && !IndustryLedger.same(IndustryLedger.placer(owner), who))) return false;
        if (team == null) {
            IndustryLedger.stamp(owner, player);
            personal = IndustryLedger.personal(owner);
            UUID registration = personal || wild ? IndustryLedger.placer(owner) : who;
            if (!IndustryLedger.same(registration, who)) return false;
            register(level, registration);
        }
        return adopt(level) && IndustryLedger.same(team, who);
    }

    /** Called again inside the server's accounting path. Never load a neighbouring chunk. */
    public boolean territory() {
        return owner.getLevel() instanceof ServerLevel level && adopt(level) && identity(level);
    }

    public boolean running() {
        if (!territory()) return false;
        ServerLevel level = (ServerLevel) owner.getLevel();
        return IndustryLedger.online(level.getServer(), team);
    }

    /** Kept for older integrations. Running an unlocked machine never requires a nearby operator. */
    public boolean attended() { return running(); }

    public boolean transfer() {
        return !owner.isRemoved() && !invalid && (team == null || running());
    }

    public void save(CompoundTag data) {
        if (team != null) {
            data.putUUID("TechTeam", team);
            data.putLong("TechEpoch", epoch);
            data.putLongArray("TechClaims", claims);
            data.putBoolean("TechPersonal", personal);
        }
        if (invalid) data.putBoolean("TechInvalid", true);
    }

    public void load(CompoundTag data) {
        team = data.hasUUID("TechTeam") ? data.getUUID("TechTeam") : null;
        epoch = data.getLong("TechEpoch");
        claims = data.getLongArray("TechClaims");
        personal = data.contains("TechPersonal") ? data.getBoolean("TechPersonal")
                : team != null && claims.length > 0 && claims[0] == 0;
        chunks = null;
        invalid = data.getBoolean("TechInvalid") || team == null && (data.contains("TechTeam") || epoch != 0)
                || team != null && epoch <= 0;
    }
}
