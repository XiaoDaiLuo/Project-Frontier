package dev.frontier.dispatch;

import dev.frontier.grid.ClaimAccess;
import java.util.Arrays;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;
import org.jetbrains.annotations.Nullable;

/** A contract consumes exactly one round of ordinary parts, fluid and power at a time.
 * Counters represent deliveries, never an extractable inventory or client-supplied state. */
public final class DispatchBoard extends BlockEntity implements MenuProvider {
    private final int[] records = new int[Charter.ALL.size()];
    private int selected = -1;
    @Nullable private Charter job;
    private Item a, b;
    private Fluid medium;
    private int rounds, punctual, ticks, itemA, itemB, mb, energy;
    private boolean paused, powered, sealed;
    boolean signalDirty = true;
    private long queuedAt = Long.MIN_VALUE;
    private long epoch;
    @Nullable private UUID ticket;

    DispatchBoard(BlockPos pos, BlockState state) {
        super(Dispatch.TYPE.get(), pos, state);
        Arrays.fill(records, -1);
    }

    public int contract() { return selected; }
    public int phase() {
        if (job == null) return 0;
        if (rounds == job.rounds()) return 4;
        return paused ? 2 : powered ? 3 : 1;
    }
    public int rounds() { return rounds; }
    public int punctual() { return punctual; }
    public int ticks() { return ticks; }
    public int itemA() { return itemA; }
    public int itemB() { return itemB; }
    public int mb() { return mb; }
    public int energy() { return energy; }
    public int best(int index) { return index >= 0 && index < records.length ? records[index] : -1; }
    long epoch() { return epoch; }

    private boolean delivered() {
        return rounds > 0 || itemA > 0 || itemB > 0 || mb > 0 || energy > 0;
    }

    boolean hasRecords() {
        if (job != null || ticket != null) return true;
        for (int n : records) if (n >= 0) return true;
        return false;
    }

    boolean canUse(Player player) {
        return !isRemoved() && !sealed && ticket == null && player.isAlive()
            && player instanceof ServerPlayer sender && !sender.hasDisconnected()
            && level instanceof ServerLevel world && world.getServer().isSameThread()
            && player.level() == world && world.hasChunkAt(worldPosition)
            && world.shouldTickBlocksAt(worldPosition) && world.getBlockEntity(worldPosition) == this
            && player.canInteractWithBlock(worldPosition, 2.0) && ClaimAccess.canEdit(player, worldPosition);
    }

    private void dirty() {
        if (level instanceof ServerLevel world) world.blockEntityChanged(worldPosition);
    }

    private void sampleSignal(ServerLevel world) {
        if (!signalDirty) return;
        // Redstone conductors can inspect one more block beyond their own position.
        // Don't ask vanilla to resolve a signal across an absent chunk.
        if (!world.hasChunksAt(worldPosition.offset(-2,0,-2), worldPosition.offset(2,0,2))) {
            powered = true;
            return;
        }
        powered = world.hasNeighborSignal(worldPosition);
        signalDirty = false;
    }

    private void light() {
        boolean running = phase() == 1;
        var state = getBlockState();
        if (level instanceof ServerLevel world && !isRemoved() && state.getValue(DispatchBlock.LIT) != running)
            world.setBlock(worldPosition, state.setValue(DispatchBlock.LIT, running), Block.UPDATE_CLIENTS);
    }

    private boolean accepting() {
        if (job == null || paused || rounds >= job.rounds() || sealed || ticket != null || isRemoved()
                || !(level instanceof ServerLevel world) || !world.getServer().isSameThread()
                || !world.shouldTickBlocksAt(worldPosition) || !world.hasChunkAt(worldPosition)) return false;
        sampleSignal(world);
        return !powered;
    }

    private boolean ready() {
        return job != null && itemA == job.quantityA() && itemB == job.quantityB()
            && mb == job.mb() && energy == job.energy();
    }

    private void due(ServerLevel world) {
        long now = world.getGameTime();
        if (queuedAt != now) {
            queuedAt = now;
            Dispatch.due(world, this);
        }
    }

    private void received() {
        dirty();
        if (ticks >= Charter.PERIOD && ready() && level instanceof ServerLevel world) due(world);
    }

    void tick(ServerLevel world) {
        if (sealed || isRemoved()) return;
        if (ticket != null) {
            // Wait for a real tick. Placement hooks can still cancel and restore
            // the original item after Block#setPlacedBy returns.
            CompoundTag saved = DispatchArchive.get(world).take(ticket);
            ticket = null;
            if (saved != null) readRun(saved);
            dirty();
            if (job != null) sampleSignal(world);
            light();
            return;
        }
        if (job == null || paused || rounds == job.rounds()) {
            if (getBlockState().getValue(DispatchBlock.LIT)) light();
            return;
        }
        if ((world.getGameTime() + worldPosition.hashCode()) % 40 == 0) signalDirty = true;
        sampleSignal(world);
        light();
        if (powered) return;
        if (ticks < Charter.PERIOD) {
            ticks++;
            dirty();
        }
        if (ticks == Charter.PERIOD || ticks > Charter.PERIOD && ready()) due(world);
    }

    void settle(ServerLevel world) {
        if (world != level || queuedAt != world.getGameTime() || ticks < Charter.PERIOD
                || !accepting() || world.getBlockEntity(worldPosition) != this) return;
        if (!ready()) {
            // Latch a single missed deadline. Time never runs into the next
            // round until the remainder of this round has actually arrived.
            ticks = Charter.PERIOD + 1;
        } else {
            if (ticks == Charter.PERIOD) punctual++;
            rounds++;
            if (rounds == job.rounds()) {
                records[selected] = Math.max(records[selected], punctual);
                epoch++;
                light();
            } else {
                ticks = itemA = itemB = mb = energy = 0;
            }
        }
        dirty();
    }

    private void select(int index) {
        selected = index;
        job = Charter.ALL.get(index);
        a = job.itemA();
        b = job.itemB();
        medium = job.medium();
        signalDirty = true;
    }

    private void clearRun() {
        selected = -1;
        job = null;
        a = b = null;
        medium = null;
        ticks = itemA = itemB = mb = energy = rounds = punctual = 0;
        paused = powered = false;
        signalDirty = true;
        epoch++;
    }

    boolean start(int index) {
        if (index < 0 || index >= Charter.ALL.size() || job != null || ticket != null
                || !(level instanceof ServerLevel world)) return false;
        select(index);
        epoch++;
        sampleSignal(world);
        light();
        dirty();
        return true;
    }

    boolean toggle() {
        if (job == null || rounds == job.rounds() || !(level instanceof ServerLevel world)) return false;
        paused = !paused;
        epoch++;
        signalDirty = true;
        sampleSignal(world);
        light();
        dirty();
        return true;
    }

    boolean canAbandon() { return phase() == 2 && delivered(); }

    boolean cancel(boolean confirmed) {
        if (job == null || phase() == 4 || (confirmed ? !canAbandon() : delivered())) return false;
        clearRun();
        light();
        dirty();
        return true;
    }

    boolean claim(Player player) {
        if (phase() != 4 || !canUse(player)) return false;
        Inventory inv = player.getInventory();
        ItemStack prize = new ItemStack(job.award());
        if (prize.isEmpty()) return false;
        int slot = inv.getSlotWithRemainingSpace(prize);
        if (slot < 0) slot = inv.getFreeSlot();
        if (slot < 0) {
            player.displayClientMessage(Component.literal("§e背包已满。奖励保留在验收台，请先腾出一格。"), true);
            return false;
        }
        // The whole award goes into one reserved slot. Consume the run before
        // any notification so a second viewer can never claim the same award.
        var old = inv.getItem(slot);
        var result = old.isEmpty() ? prize : old.copyWithCount(old.getCount() + 1);
        clearRun();
        dirty();
        inv.setItem(slot, result);
        inv.setChanged();
        // Vanilla ignores normal inventory menu deltas outside the hotbar
        // while another container is open. Use the direct inventory channel
        // used by Inventory.placeItemBackInInventory, targeting one slot only.
        if (player instanceof ServerPlayer recipient)
            recipient.connection.send(new ClientboundContainerSetSlotPacket(
                ClientboundContainerSetSlotPacket.PLAYER_INVENTORY, 0, slot, result));
        player.displayClientMessage(Component.literal("§a已领取 ").append(prize.getHoverName()), true);
        return true;
    }

    @Override public boolean onlyOpCanSetNbt() { return true; }
    @Override public Component getDisplayName() { return getBlockState().getBlock().getName(); }
    @Override public AbstractContainerMenu createMenu(int id, Inventory inv, Player player) {
        return canUse(player) ? new DispatchMenu(id, inv, this) : null;
    }

    private static int indexOf(String id) {
        for (int i = 0; i < Charter.ALL.size(); i++)
            if (Charter.ALL.get(i).id().equals(id)) return i;
        return -1;
    }

    private CompoundTag writeRun() {
        var saved = new CompoundTag();
        var best = new CompoundTag();
        for (int i = 0; i < records.length; i++)
            if (records[i] >= 0) best.putInt(Charter.ALL.get(i).id(), records[i]);
        if (!best.isEmpty()) saved.put("Best", best);
        if (job != null) {
            saved.putString("Charter", job.id());
            saved.putBoolean("Paused", paused);
            saved.putInt("Complete", rounds);
            saved.putInt("OnTime", punctual);
            saved.putInt("Ticks", ticks);
            saved.putInt("A", itemA);
            saved.putInt("B", itemB);
            saved.putInt("Fluid", mb);
            saved.putInt("FE", energy);
        }
        return saved;
    }

    private void readRun(CompoundTag saved) {
        clearRun();
        Arrays.fill(records, -1);
        var best = saved.getCompound("Best");
        for (int i = 0; i < records.length; i++) {
            Charter contract = Charter.ALL.get(i);
            if (best.contains(contract.id())) {
                int n = best.getInt(contract.id());
                if (n >= 0 && n <= contract.rounds()) records[i] = n;
            }
        }
        int index = indexOf(saved.getString("Charter"));
        if (index < 0) return;
        select(index);
        paused = saved.getBoolean("Paused");
        rounds = saved.getInt("Complete");
        punctual = saved.getInt("OnTime");
        ticks = saved.getInt("Ticks");
        itemA = saved.getInt("A");
        itemB = saved.getInt("B");
        mb = saved.getInt("Fluid");
        energy = saved.getInt("FE");
        if (rounds < 0 || rounds > job.rounds() || punctual < 0 || punctual > rounds
                || ticks < 0 || ticks > Charter.PERIOD + 1 || itemA < 0 || itemA > job.quantityA()
                || itemB < 0 || itemB > job.quantityB() || mb < 0 || mb > job.mb()
                || energy < 0 || energy > job.energy()
                || rounds == job.rounds() && (paused || !ready() || ticks < Charter.PERIOD)) clearRun();
    }

    void placed(@Nullable UUID key) {
        // Ignore block entity tags supplied by a picked/edited item. Only a
        // server-issued ticket may hydrate a newly placed board.
        clearRun();
        Arrays.fill(records, -1);
        ticket = key;
        sealed = false;
        dirty();
    }

    void seal(ServerLevel world, ItemStack stack) {
        if (ticket == null) ticket = DispatchArchive.get(world).put(writeRun());
        sealed = true;
        DispatchArchive.mark(stack, ticket);
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (ticket != null) tag.putUUID("Restore", ticket);
        else if (hasRecords()) tag.put("Dispatch", writeRun());
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        sealed = false;
        ticket = tag.hasUUID("Restore") ? tag.getUUID("Restore") : null;
        readRun(ticket == null ? tag.getCompound("Dispatch") : new CompoundTag());
    }

    // The two inputs are consuming chutes. No item or fluid stack is available
    // for extraction, including when a downstream conveyor polls a cached port.
    final IItemHandler items = new IItemHandler() {
        @Override public int getSlots() { return 2; }
        @Override public ItemStack getStackInSlot(int slot) { return ItemStack.EMPTY; }
        @Override public int getSlotLimit(int slot) {
            if (!accepting()) return 0;
            return switch (slot) {
                case 0 -> job.quantityA() - itemA;
                case 1 -> job.quantityB() - itemB;
                default -> 0;
            };
        }
        @Override public boolean isItemValid(int slot, ItemStack stack) {
            return !stack.isEmpty() && stack.getComponentsPatch().isEmpty() && getSlotLimit(slot) > 0
                && stack.is(slot == 0 ? a : b);
        }
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (!isItemValid(slot, stack)) return stack;
            int take = Math.min(stack.getCount(), slot == 0 ? job.quantityA() - itemA : job.quantityB() - itemB);
            if (!simulate) {
                if (slot == 0) itemA += take; else itemB += take;
                received();
            }
            return take == stack.getCount() ? ItemStack.EMPTY : stack.copyWithCount(stack.getCount() - take);
        }
        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) { return ItemStack.EMPTY; }
    };

    final IFluidHandler liquid = new IFluidHandler() {
        @Override public int getTanks() { return 1; }
        @Override public FluidStack getFluidInTank(int tank) { return FluidStack.EMPTY; }
        @Override public int getTankCapacity(int tank) {
            return tank == 0 && accepting() ? job.mb() - mb : 0;
        }
        @Override public boolean isFluidValid(int tank, FluidStack stack) {
            return !stack.isEmpty() && stack.getComponentsPatch().isEmpty()
                && getTankCapacity(tank) > 0 && stack.getFluid() == medium;
        }
        @Override public int fill(FluidStack stack, FluidAction action) {
            if (!isFluidValid(0, stack)) return 0;
            int take = Math.min(stack.getAmount(), job.mb() - mb);
            if (action.execute()) {
                mb += take;
                received();
            }
            return take;
        }
        @Override public FluidStack drain(FluidStack resource, FluidAction action) { return FluidStack.EMPTY; }
        @Override public FluidStack drain(int amount, FluidAction action) { return FluidStack.EMPTY; }
    };

    final IEnergyStorage power = new IEnergyStorage() {
        @Override public int getEnergyStored() { return isRemoved() || sealed ? 0 : energy; }
        @Override public int getMaxEnergyStored() { return job == null || isRemoved() || sealed ? 0 : job.energy(); }
        @Override public boolean canExtract() { return false; }
        @Override public boolean canReceive() { return accepting() && energy < job.energy(); }
        @Override public int extractEnergy(int amount, boolean simulate) { return 0; }
        @Override public int receiveEnergy(int amount, boolean simulate) {
            if (amount <= 0 || !canReceive()) return 0;
            int take = Math.min(amount, job.energy() - energy);
            if (!simulate) {
                energy += take;
                received();
            }
            return take;
        }
    };
}
