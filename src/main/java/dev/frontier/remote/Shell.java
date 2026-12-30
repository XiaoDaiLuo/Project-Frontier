package dev.frontier.remote;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

/** The only block entity persisted for a delegated machine. No inventory,
 * menu, ticking, capabilities, native charge or item drops on this object. */
public final class Shell extends BlockEntity {
    private static final DeferredRegister<BlockEntityType<?>> TYPES =
            DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE, "frontier");
    private static final java.util.function.Supplier<BlockEntityType<Shell>> TYPE =
            TYPES.register("remote_shell", () -> BlockEntityType.Builder.of(Shell::new,
                    BuiltInRegistries.BLOCK.stream().filter(b -> b instanceof EntityBlock &&
                        BuiltInRegistries.BLOCK.getKey(b).getNamespace().equals("frontier"))
                    .toArray(Block[]::new)).build(null));
    static void register(IEventBus bus) { TYPES.register(bus); }

    private UUID world, ticket;
    private Shell(BlockPos pos, BlockState state) { super(TYPE.get(),pos,state); }
    Shell(BlockPos pos, BlockState state, UUID world, UUID ticket) {
        this(pos,state);
        this.world = world;
        this.ticket = ticket;
    }
    boolean matches(UUID expected, UUID id) { return expected.equals(world) && id.equals(ticket); }

    @Override protected void saveAdditional(CompoundTag data, HolderLookup.Provider registries) {
        super.saveAdditional(data,registries);
        if (world != null) data.putUUID("World",world);
        if (ticket != null) data.putUUID("Ticket",ticket);
    }
    @Override protected void loadAdditional(CompoundTag data, HolderLookup.Provider registries) {
        super.loadAdditional(data,registries);
        world = data.hasUUID("World") ? data.getUUID("World") : null;
        ticket = data.hasUUID("Ticket") ? data.getUUID("Ticket") : null;
    }
    @Override public boolean onlyOpCanSetNbt() { return true; }
}
