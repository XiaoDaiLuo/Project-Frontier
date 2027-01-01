package dev.frontier.core;

import dev.frontier.industry.BeltSlope;
import dev.frontier.industry.FreightContainer;
import dev.frontier.industry.Mill;
import dev.frontier.sky.Sky;
import dev.frontier.tech.Technology;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Placement history is immutable. Current membership and claims are always looked up live. */
final class DeviceIdentity {
    private static final String BUILDER = "frontier:builder";
    private static final String PERSONAL = "frontier:personal";

    private DeviceIdentity() {}

    static void stamp(BlockEntity be, ServerPlayer player) {
        if (be == null || be.isRemoved() || be.getLevel() != player.serverLevel()
                || IndustryLedger.team(player) == null || be.getPersistentData().contains(BUILDER)) return;
        var land = IndustryLedger.claim(player.serverLevel(), be.getBlockPos());
        if (IndustryLedger.UNKNOWN_CLAIM.equals(land)) return;
        var data = be.getPersistentData();
        data.putUUID(BUILDER, player.getUUID());
        data.putBoolean(PERSONAL, land == null);
        be.setChanged();
    }

    static UUID placer(BlockEntity be) {
        var data = be.getPersistentData();
        if (data.hasUUID(BUILDER)) return data.getUUID(BUILDER);
        if (be instanceof Technology.Device d && d.binding() != null) return d.binding().team();
        return null;
    }

    static boolean personal(BlockEntity be) {
        var data = be.getPersistentData();
        if (data.hasUUID(BUILDER)) return data.getBoolean(PERSONAL);
        return be instanceof Technology.Device d && d.binding() != null && d.binding().personal();
    }

    static UUID owner(ServerLevel level, BlockPos pos) {
        if (!level.getServer().isSameThread() || !level.hasChunkAt(pos)) return IndustryLedger.UNKNOWN_CLAIM;
        UUID land = IndustryLedger.claim(level, pos);
        if (IndustryLedger.UNKNOWN_CLAIM.equals(land)) return land;
        var state = level.getBlockState(pos);
        var id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (!id.getNamespace().equals("frontier")) return land;
        if (id.getPath().equals("sky_grid") || id.getPath().equals("sky_receiver")) {
            UUID project = Sky.powerOwner(level, pos, state);
            if (project != null) return land == null || IndustryLedger.same(land,project)
                    ? project : IndustryLedger.UNKNOWN_CLAIM;
        }
        BlockPos base = Mill.anchor(pos, state);
        if (BeltSlope.isCap(state)) base = BeltSlope.root(pos, state);
        if (state.getBlock() instanceof FreightContainer) base = FreightContainer.origin(pos, state);
        if (!base.equals(pos)) {
            if (!level.hasChunkAt(base)) return IndustryLedger.UNKNOWN_CLAIM;
            var core = level.getBlockState(base);
            if (Mill.formed(state) && !Mill.sameAssembly(state, core)
                    || BeltSlope.isCap(state) && !BeltSlope.paired(core, state)
                    || state.getBlock() instanceof FreightContainer && (!core.is(state.getBlock())
                        || !base.equals(FreightContainer.origin(base, core)))) return IndustryLedger.UNKNOWN_CLAIM;
            UUID home = IndustryLedger.claim(level, base);
            if (home != null) {
                if (land != null && !IndustryLedger.same(home, land)) return IndustryLedger.UNKNOWN_CLAIM;
                land = home;
            }
        }
        BlockEntity be = level.getBlockEntity(base);
        if (be == null) return land;
        UUID builder = placer(be);
        if (land == null) return builder;
        // A foreign party surrounding an existing wilderness device cannot acquire its contents.
        if (personal(be) && !IndustryLedger.same(land, builder)) return IndustryLedger.UNKNOWN_CLAIM;
        return land;
    }
}
