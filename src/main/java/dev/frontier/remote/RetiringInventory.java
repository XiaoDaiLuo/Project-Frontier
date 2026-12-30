package dev.frontier.remote;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandler;

/** Keep slot topology stable but reject further transfers through retired references. */
public final class RetiringInventory implements IItemHandler {
    private final BlockEntity owner;
    private final IItemHandler delegate;
    public RetiringInventory(BlockEntity owner, IItemHandler delegate) {
        this.owner = owner;
        this.delegate = delegate;
    }
    private boolean open() {
        return !owner.isRemoved() && owner.getLevel() instanceof ServerLevel world && world.getServer().isSameThread()
                && !RemoteWorks.managed(world,owner.getBlockPos());
    }
    public int getSlots() { return delegate.getSlots(); }
    public int getSlotLimit(int slot) { return open() ? delegate.getSlotLimit(slot) : 0; }
    public ItemStack getStackInSlot(int slot) { return open() ? delegate.getStackInSlot(slot) : ItemStack.EMPTY; }
    public boolean isItemValid(int slot,ItemStack stack) { return open() && delegate.isItemValid(slot,stack); }
    public ItemStack insertItem(int slot,ItemStack stack,boolean simulate) {
        return open() ? delegate.insertItem(slot,stack,simulate) : stack;
    }
    public ItemStack extractItem(int slot,int count,boolean simulate) {
        return open() ? delegate.extractItem(slot,count,simulate) : ItemStack.EMPTY;
    }
}
