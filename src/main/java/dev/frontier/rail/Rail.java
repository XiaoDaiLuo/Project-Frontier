package dev.frontier.rail;

import dev.frontier.grid.TransferAccess;
import java.util.function.Supplier;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.vehicle.MinecartChest;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.EntityTickEvent;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Vanilla chest minecarts drive the dock. Empty stations have no ticker or entity search. */
public final class Rail {
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("frontier");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("frontier");
    private static final DeferredRegister<BlockEntityType<?>> ENTITIES =
        DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE, "frontier");
    public static final DeferredBlock<RailDockBlock> DOCK = BLOCKS.register("rail_dock", RailDockBlock::new);
    static final Supplier<BlockEntityType<RailDockEntity>> DOCK_TYPE = ENTITIES.register("rail_dock",
        () -> BlockEntityType.Builder.of(RailDockEntity::new, DOCK.get()).build(null));

    private Rail() {}

    public static void init(IEventBus bus) {
        ITEMS.registerSimpleBlockItem(DOCK);
        BLOCKS.register(bus);
        ITEMS.register(bus);
        ENTITIES.register(bus);
        bus.addListener(Rail::ports);
        NeoForge.EVENT_BUS.addListener(Rail::onCartTick);
    }

    private static void ports(RegisterCapabilitiesEvent event) {
        event.registerBlockEntity(Capabilities.ItemHandler.BLOCK, DOCK_TYPE.get(), (dock, side) ->
            side == Direction.UP ? null : TransferAccess.items(dock, side, dock.port));
    }

    static boolean eligible(MinecartChest cart) {
        // Leave structures' ungenerated loot and any passengers completely untouched.
        return cart.getType() == EntityType.CHEST_MINECART && cart.isAlive()
            && !cart.isPassenger() && !cart.isVehicle() && cart.getLootTable() == null
            && cart.getY() - cart.blockPosition().getY() <= 0.20;
    }

    private static void onCartTick(EntityTickEvent.Pre event) {
        if (!(event.getEntity() instanceof MinecartChest cart)
                || !(cart.level() instanceof ServerLevel world) || !eligible(cart)) return;
        var pos = cart.blockPosition().below();
        // Never search a neighbouring column or touch the overlapping edge of a cart.
        if (!world.hasChunkAt(pos) || !world.getBlockState(pos).is(DOCK.get())
                || !world.isPositionEntityTicking(pos)) return;
        if (world.getBlockEntity(pos) instanceof RailDockEntity dock) dock.serve(world, cart);
    }
}
