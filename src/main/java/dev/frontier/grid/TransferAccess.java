package dev.frontier.grid;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

/**
 * Sided capabilities for passive automation, including vanilla's NeoForge hopper hooks.
 * Keep the returned object usable through a claim change. Never cache the permission
 * alongside the object: external block capability caches can live much longer than
 * a claim. An unsided query is internal access, e.g. a guarded hand-held canister.
 */
public final class TransferAccess {
    private TransferAccess() {}

    /** Two builders may share a wilderness chunk but belong to different teams. */
    @Nullable private static BlockPos adjacent(BlockEntity owner, BlockPos point, @Nullable Direction side) {
        return side == null || !(owner.getLevel() instanceof ServerLevel) ? null : point.relative(side);
    }

    static boolean permitted(BlockEntity owner, BlockPos adjacent) {
        if (owner.isRemoved() || !(owner.getLevel() instanceof ServerLevel world)
                || !world.getServer().isSameThread()) return false;
        BlockPos self = owner.getBlockPos();
        // Both tests are presence checks. Neither calls getChunk or creates a ticket.
        return world.shouldTickBlocksAt(self) && world.shouldTickBlocksAt(adjacent)
            && world.hasChunkAt(self) && world.hasChunkAt(adjacent)
            && ClaimAccess.sameClaim(world, self, adjacent);
    }

    @Nullable public static IItemHandler items(BlockEntity owner, @Nullable Direction side, @Nullable IItemHandler delegate) {
        return items(owner, owner.getBlockPos(), side, delegate);
    }

    /** A sloped belt's upper port is one block above its block entity. */
    @Nullable public static IItemHandler items(BlockEntity owner, BlockPos point, @Nullable Direction side, @Nullable IItemHandler delegate) {
        if (delegate == null) return null;
        BlockPos other = adjacent(owner, point, side);
        return other == null ? delegate : new ItemGate(owner, other, delegate, null);
    }

    public static IItemHandler pairedItems(BlockEntity owner, BlockEntity partner, IItemHandler handler) {
        return new ItemGate(owner, partner.getBlockPos(), handler, partner);
    }

    @Nullable public static IFluidHandler fluid(BlockEntity owner, @Nullable Direction side, @Nullable IFluidHandler delegate) {
        if (delegate == null) return null;
        BlockPos other = adjacent(owner, owner.getBlockPos(), side);
        return other == null ? delegate : new FluidGate(owner, other, delegate);
    }

    @Nullable public static IEnergyStorage power(BlockEntity owner, @Nullable Direction side, @Nullable IEnergyStorage delegate) {
        if (delegate == null) return null;
        BlockPos other = adjacent(owner, owner.getBlockPos(), side);
        return other == null ? delegate : new PowerGate(owner, other, delegate);
    }

    private record ItemGate(BlockEntity owner, BlockPos other, IItemHandler source, @Nullable BlockEntity partner) implements IItemHandler {
        private boolean open() {
            // Never expose a removed half through an old combined inventory after a split or reload.
            return permitted(owner, other) && (partner == null || !partner.isRemoved()
                && other.equals(ClaimAccess.chestHalf(owner.getBlockPos(), owner.getBlockState()))
                && owner.getBlockPos().equals(ClaimAccess.chestHalf(other, partner.getBlockState())));
        }
        // Keep slot topology stable for caches. Contents, filters and limits
        // are private while closed. A refused insert returns the original stack.
        @Override public int getSlots() { return source.getSlots(); }
        @Override public ItemStack getStackInSlot(int slot) { return open() ? source.getStackInSlot(slot) : ItemStack.EMPTY; }
        @Override public int getSlotLimit(int slot) { return open() ? source.getSlotLimit(slot) : 0; }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return open() && source.isItemValid(slot, stack); }
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            return open() ? source.insertItem(slot, stack, simulate) : stack;
        }
        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
            return open() ? source.extractItem(slot, amount, simulate) : ItemStack.EMPTY;
        }
    }

    private record FluidGate(BlockEntity owner, BlockPos other, IFluidHandler source) implements IFluidHandler {
        private boolean open() { return permitted(owner, other); }
        @Override public int getTanks() { return source.getTanks(); }
        @Override public FluidStack getFluidInTank(int tank) { return open() ? source.getFluidInTank(tank) : FluidStack.EMPTY; }
        @Override public int getTankCapacity(int tank) { return open() ? source.getTankCapacity(tank) : 0; }
        @Override public boolean isFluidValid(int tank, FluidStack stack) { return open() && source.isFluidValid(tank, stack); }
        @Override public int fill(FluidStack stack, FluidAction action) {
            return open() ? source.fill(stack, action) : 0;
        }
        @Override public FluidStack drain(FluidStack stack, FluidAction action) {
            return open() ? source.drain(stack, action) : FluidStack.EMPTY;
        }
        @Override public FluidStack drain(int amount, FluidAction action) {
            return open() ? source.drain(amount, action) : FluidStack.EMPTY;
        }
    }

    private record PowerGate(BlockEntity owner, BlockPos other, IEnergyStorage source) implements IEnergyStorage {
        private boolean open() {
            return permitted(owner, other) || !owner.isRemoved() && owner.getLevel() instanceof ServerLevel world
                    && world.getServer().isSameThread() && world.shouldTickBlocksAt(owner.getBlockPos())
                    && Wiring.liveTap(world, owner.getBlockPos(), other);
        }
        @Override public int receiveEnergy(int amount, boolean simulate) {
            return open() ? source.receiveEnergy(amount, simulate) : 0;
        }
        @Override public int extractEnergy(int amount, boolean simulate) {
            return open() ? source.extractEnergy(amount, simulate) : 0;
        }
        @Override public boolean canExtract() { return open() && source.canExtract(); }
        @Override public boolean canReceive() { return open() && source.canReceive(); }
        @Override public int getEnergyStored() { return open() ? source.getEnergyStored() : 0; }
        @Override public int getMaxEnergyStored() { return open() ? source.getMaxEnergyStored() : 0; }
    }
}
