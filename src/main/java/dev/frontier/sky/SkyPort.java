package dev.frontier.sky;

import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.Wiring;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

/** The five ports are passive shell blocks. They have no local inventories or tickers. */
final class SkyPort {
    private SkyPort() {}

    private static final ResourceLocation TAP = ResourceLocation.fromNamespaceAndPath("frontier", "line_tap");
    private static final ResourceLocation HIGH = ResourceLocation.fromNamespaceAndPath("frontier", "resonant_tap");

    private record Port(String key, int slot, int dx, int dz) {
        BlockPos at(BlockPos dock) { return dock.offset(dx, 0, dz); }

        @Nullable Contact resolve(Level level, BlockPos pos, @Nullable Direction side) {
            if (!(level instanceof ServerLevel server) || !server.getServer().isSameThread()
                    || (side != Direction.DOWN && side != (dx < 0 ? Direction.WEST : Direction.EAST))) return null;
            BlockPos anchor = pos.offset(-dx, 0, -dz);
            if (!server.hasChunkAt(anchor) || !(server.getBlockEntity(anchor) instanceof SkyDock dock)
                    || dock.isRemoved()) return null;
            // A side may be queried while the rest of the project is still loading.
            // Bind the real BE once and re-check live access on every operation.
            return new Contact(server, pos.immutable(), pos.relative(side), Sky.block(key), dock);
        }
    }

    private static final Port GRID = new Port("sky_grid", SkyDock.POWER, 2, 0);
    private static final Port[] PORTS = {
        new Port("sky_feed_a", 0, -2, 0),
        new Port("sky_feed_b", 1, -2, -1),
        new Port("sky_feed_c", 2, -2, -2),
        new Port("sky_liquid", SkyDock.LIQUID, 2, -2),
        GRID
    };

    static void register(RegisterCapabilitiesEvent event) {
        for (Port port : PORTS) {
            Block block = Sky.block(port.key);
            switch (port.slot) {
                case SkyDock.POWER -> event.registerBlock(Capabilities.EnergyStorage.BLOCK,
                    (level, pos, state, be, side) -> {
                        Contact hit = port.resolve(level, pos, side);
                        return hit == null ? null : new Power(hit);
                    }, block);
                case SkyDock.LIQUID -> event.registerBlock(Capabilities.FluidHandler.BLOCK,
                    (level, pos, state, be, side) -> {
                        Contact hit = port.resolve(level, pos, side);
                        return hit == null ? null : new Liquid(hit);
                    }, block);
                default -> event.registerBlock(Capabilities.ItemHandler.BLOCK,
                    (level, pos, state, be, side) -> {
                        Contact hit = port.resolve(level, pos, side);
                        return hit == null ? null : new Feed(hit, port.slot);
                    }, block);
            }
        }
    }

    static void invalidate(ServerLevel level, BlockPos dock) {
        for (Port port : PORTS) level.invalidateCapabilities(port.at(dock));
    }

    private static boolean awake(ServerLevel level, BlockPos pos) {
        return !level.isOutsideBuildHeight(pos) && level.getWorldBorder().isWithinBounds(pos)
            && level.shouldTickBlocksAt(pos) && level.hasChunkAt(pos);
    }

    private static boolean connected(ServerLevel level, BlockPos anchor, BlockPos pos, BlockPos peer, Block type) {
        // The BE and the queried face are two blocks apart. A BE-side wrapper
        // would guard a different chunk boundary. Check both actual spans live.
        return awake(level, pos) && awake(level, peer) && level.getBlockState(pos).is(type)
            && ClaimAccess.sameClaim(level, anchor, pos) && ClaimAccess.sameClaim(level, pos, peer);
    }

    private record Contact(ServerLevel level, BlockPos pos, BlockPos peer, Block type, SkyDock dock) {
        boolean open() {
            if (!dock.accessible(level)) return false;
            // A routed power tap has already passed the project/team check.
            // Item, fluid and direct-output paths still require a live peer.
            if (type == Sky.block(GRID.key) && Wiring.liveTap(level, pos, peer))
                return awake(level, pos) && level.getBlockState(pos).is(type)
                    && ClaimAccess.sameClaim(level, dock.getBlockPos(), pos);
            return connected(level, dock.getBlockPos(), pos, peer, type);
        }
    }

    @Nullable static IEnergyStorage eastSink(ServerLevel level, BlockPos dock) {
        BlockPos pos = GRID.at(dock);
        BlockPos peer = pos.east();
        if (!connected(level, dock, pos, peer, Sky.block(GRID.key))) return null;
        return sink(level, peer, Direction.WEST);
    }

    /** Call only after checking the loaded contact and live claim boundary. */
    @Nullable static IEnergyStorage sink(ServerLevel level, BlockPos peer, Direction input) {
        var state = level.getBlockState(peer);
        if (state.isAir()) return null;
        var key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        // Wires already pull on demand. Pushing into the terminal's optional
        // mailbox would consume budget before the grid sampled its real loads.
        if (TAP.equals(key) || HIGH.equals(key)) return null;
        return level.getCapability(Capabilities.EnergyStorage.BLOCK, peer, input);
    }

    private record Feed(Contact port, int channel) implements IItemHandler {
        @Override public int getSlots() { return 1; }
        @Override public ItemStack getStackInSlot(int slot) { return ItemStack.EMPTY; }
        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) { return ItemStack.EMPTY; }
        @Override public int getSlotLimit(int slot) {
            return slot == 0 && port.open() ? port.dock.space(channel) : 0;
        }
        @Override public boolean isItemValid(int slot, ItemStack stack) {
            return slot == 0 && port.open() && port.dock.accepts(channel, stack);
        }
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (!isItemValid(slot, stack)) return stack;
            int accepted = port.dock.credit(channel, stack.getCount(), simulate);
            return accepted == stack.getCount() ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - accepted);
        }
    }

    private record Liquid(Contact port) implements IFluidHandler {
        @Override public int getTanks() { return 1; }
        @Override public FluidStack getFluidInTank(int tank) { return FluidStack.EMPTY; }
        @Override public int getTankCapacity(int tank) {
            return tank == 0 && port.open() ? port.dock.space(SkyDock.LIQUID) : 0;
        }
        @Override public boolean isFluidValid(int tank, FluidStack stack) {
            return tank == 0 && port.open() && port.dock.accepts(stack);
        }
        @Override public int fill(FluidStack stack, FluidAction action) {
            return isFluidValid(0, stack) ? port.dock.credit(SkyDock.LIQUID, stack.getAmount(), !action.execute()) : 0;
        }
        @Override public FluidStack drain(FluidStack wanted, FluidAction action) { return FluidStack.EMPTY; }
        @Override public FluidStack drain(int amount, FluidAction action) { return FluidStack.EMPTY; }
    }

    private record Power(Contact port) implements IEnergyStorage {
        @Override public boolean canExtract() { return port.open() && port.dock.generating(); }
        @Override public boolean canReceive() { return port.open() && port.dock.space(SkyDock.POWER) > 0; }
        @Override public int getEnergyStored() {
            if (!port.open()) return 0;
            return port.dock.generating() ? port.dock.extract(SkyDock.RATE, true) : port.dock.amount(SkyDock.POWER);
        }
        @Override public int getMaxEnergyStored() {
            if (!port.open()) return 0;
            return port.dock.generating() ? SkyDock.RATE : port.dock.ceiling(SkyDock.POWER);
        }
        @Override public int receiveEnergy(int amount, boolean simulate) {
            return amount > 0 && port.open() ? port.dock.credit(SkyDock.POWER, amount, simulate) : 0;
        }
        @Override public int extractEnergy(int amount, boolean simulate) {
            return amount > 0 && port.open() ? port.dock.extract(amount, simulate) : 0;
        }
    }
}
