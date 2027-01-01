package dev.frontier.core;

import com.mojang.logging.LogUtils;
import dev.frontier.field.DrillEntity;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.GridEntity;
import dev.frontier.industry.Mill;
import dev.frontier.industry.PlantEntity;
import dev.frontier.remote.RemoteWorks;
import dev.frontier.tech.Technology;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/** Server-only operator inspection. Never toggle FTB bypass, change a team, or run an item's use action. */
final class MachineMaintenance {
    private MachineMaintenance() {}
    private record Visit(String dimension, BlockPos core, long tick) {}
    private static final Map<UUID,Visit> visits = new HashMap<>();
    static void clear() { visits.clear(); }

    private static boolean operator(ServerPlayer player) {
        var server = player.getServer();
        if (server == null || !server.isSameThread() || !player.isAlive() || player.isSpectator()) return false;
        // Read the live vanilla OP list on each menu validation, including immediately after /deop.
        var entry = server.getPlayerList().getOps().get(player.getGameProfile());
        return entry != null && entry.getLevel() >= 2;
    }

    static boolean allowed(ServerPlayer player, BlockPos pos) {
        if (!operator(player)) return false;
        var level = player.serverLevel();
        if (!level.hasChunkAt(pos) || !level.getWorldBorder().isWithinBounds(pos)) return false;
        var state = level.getBlockState(pos);
        var core = Mill.anchor(pos,state);
        if (!level.hasChunkAt(core) || !level.shouldTickBlocksAt(core)
                || RemoteWorks.managed(level,pos) || RemoteWorks.managed(level,core)) return false;
        var be = level.getBlockEntity(core);
        if (!(be instanceof PlantEntity || be instanceof GridEntity || be instanceof DrillEntity)
                || be.isRemoved() || !Mill.near(player, core, be.getBlockState(), 2.0)) return false;
        if (be instanceof Technology.Device device && device.binding()!=null && device.binding().team()==null) return false;
        if (!core.equals(pos) && !Mill.sameAssembly(state, be.getBlockState())) return false;
        if (Mill.formed(be.getBlockState()) && !Mill.complete(level,core,be.getBlockState())) return false;

        // stillValid runs every tick. Throttle logs, never the permission check.
        String dimension = level.dimension().location().toString();
        long tick = level.getGameTime();
        var prior = visits.get(player.getUUID());
        if (prior == null || !core.equals(prior.core) || !dimension.equals(prior.dimension)
                || tick < prior.tick || tick - prior.tick >= 1200) {
            var owner = IndustryLedger.deviceOwner(level,core);
            LogUtils.getLogger().info("Frontier operator maintenance op={} uuid={} dimension={} pos={} device={} owner={} builder={}",
                    player.getGameProfile().getName(),player.getUUID(),dimension,core.toShortString(),
                    BuiltInRegistries.BLOCK.getKey(be.getBlockState().getBlock()),IndustryLedger.holder(owner),IndustryLedger.placer(be));
            visits.put(player.getUUID(),new Visit(dimension,core.immutable(),tick));
        }
        return true;
    }

    static void inspect(PlayerInteractEvent.RightClickBlock event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || event.getHand()!=InteractionHand.MAIN_HAND
                || player.isShiftKeyDown() || !operator(player)) return;
        var pos = event.getPos();
        var level = player.serverLevel();
        if (!player.canInteractWithBlock(pos, 1.0) || !level.hasChunkAt(pos)) return;
        var state = level.getBlockState(pos);
        if (!BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("frontier")) return;
        var core = Mill.anchor(pos,state);
        if (!level.hasChunkAt(core)) return;
        var be = level.getBlockEntity(core);
        if (!(be instanceof PlantEntity || be instanceof GridEntity || be instanceof DrillEntity)
                || ClaimAccess.canEdit(player,pos) || !IndustryLedger.maintenance(player,pos)) return;
        // Drills normally hand over ore immediately. An inspection must never collect a player's output.
        if (be instanceof DrillEntity drill) {
            player.displayClientMessage(drill.status(),true);
            event.setCancellationResult(InteractionResult.SUCCESS);
        } else {
            event.setCancellationResult(state.useWithoutItem(level,player,event.getHitVec()));
        }
        event.setCanceled(true);
    }
}
