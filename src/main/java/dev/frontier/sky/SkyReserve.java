package dev.frontier.sky;

import dev.frontier.grid.PowerUnit;
import java.util.IdentityHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/** Let a wired load draw before a directly adjacent cabinet. The queue holds
 * identities only, never FE, a reservation against the budget or a capability. */
@EventBusSubscriber(modid = "frontier")
public final class SkyReserve {
    private SkyReserve() {}

    private static final ResourceLocation SMALL = ResourceLocation.fromNamespaceAndPath("frontier", "accumulator");
    private static final ResourceLocation LARGE = ResourceLocation.fromNamespaceAndPath("frontier", "matrix_bank");
    private static final IdentityHashMap<ServerLevel, Batch> LEVELS = new IdentityHashMap<>();

    private static final class Batch {
        final IdentityHashMap<BlockEntity, BlockEntity> targets = new IdentityHashMap<>();
        long tick = Long.MIN_VALUE;
    }

    /** Called only for a live, accessible front face. Other receivers,
     * including machines with a bidirectional interface, still run inline. */
    static boolean defer(ServerLevel world, BlockEntity source, BlockPos pos) {
        if (!world.shouldTickBlocksAt(pos) || !world.hasChunkAt(pos)) return true;
        var key = BuiltInRegistries.BLOCK.getKey(world.getBlockState(pos).getBlock());
        if (!SMALL.equals(key) && !LARGE.equals(key)) return false;
        if (!(world.getBlockEntity(pos) instanceof PowerUnit cabinet) || cabinet.isRemoved()) return true;
        Batch batch = LEVELS.computeIfAbsent(world, unused -> new Batch());
        if (batch.tick != world.getGameTime()) {
            if (!batch.targets.isEmpty()) batch.targets.clear();
            batch.tick = world.getGameTime();
        }
        batch.targets.put(source, cabinet);
        return true;
    }

    private static boolean current(ServerLevel world, BlockEntity be) {
        BlockPos p = be.getBlockPos();
        return !be.isRemoved() && be.getLevel() == world && world.shouldTickBlocksAt(p)
            && world.hasChunkAt(p) && world.getBlockEntity(p) == be;
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void finish(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel world)) return;
        Batch batch = LEVELS.get(world);
        if (batch == null || batch.targets.isEmpty()) return;
        try {
            if (batch.tick != world.getGameTime()) return;
            batch.targets.forEach((source, cabinet) -> {
                if (!current(world, source) || !current(world, cabinet)) return;
                // Each source re-resolves the actual contact, live ownership
                // and the remainder of its one shared game-time allowance.
                if (source instanceof SkyDock dock) dock.topUp(world);
                else if (source instanceof ReceiverUnit unit) unit.topUp(world);
            });
        } finally {
            batch.targets.clear();
        }
    }

    @SubscribeEvent
    public static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel world) LEVELS.remove(world);
    }
}
