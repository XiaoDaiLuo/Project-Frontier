package dev.frontier.grid;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.items.SlotItemHandler;
import org.jetbrains.annotations.Nullable;

/** A local panel. Only viewers receive 4 Hz readings. Each channel is split
 * into two 16-bit words so even a fully charged 64 MFE bank round-trips. */
final class GridMenu extends AbstractContainerMenu {
    static final int ENERGY = 0, PRODUCED = 1, SENT = 2, RECEIVED = 3, BURN = 4, TOTAL = 5,
        STATUS = 6, FLOW = 7, DEMAND = 8, LIMIT = 9, OFFER = 10, LINKS = 11,
        SIZE = 12, MODE = 13, FUNCTION = 14, ACTIVE_LINKS = 15,
        ISSUE = 16, ISSUE_X = 17, ISSUE_Y = 18, ISSUE_Z = 19, CHANNELS = 20;
    static final int WIDTH = 224, HEIGHT = 212, FUEL_X = 18, FUEL_Y = 43, INV_X = 32, INV_Y = 129;
    final Grid.Kind kind;
    @Nullable private final GridEntity unit;
    private final ContainerData data;

    static GridMenu client(int id, Inventory inventory, RegistryFriendlyByteBuf buf) {
        return new GridMenu(id, inventory, buf.readEnum(Grid.Kind.class), null);
    }

    static GridMenu server(int id, Inventory inventory, GridEntity unit) {
        return new GridMenu(id, inventory, unit.kind, unit);
    }

    private GridMenu(int id, Inventory inventory, Grid.Kind kind, @Nullable GridEntity unit) {
        super(Grid.PANEL.get(), id);
        this.unit = unit;
        this.kind = kind;
        data = new SimpleContainerData(CHANNELS * 2);
        snapshot();
        addDataSlots(data);
        if (kind.fueled()) {
            ItemStackHandler handler = unit instanceof PowerUnit machine ? machine.fuel : new ItemStackHandler(1);
            addSlot(new SlotItemHandler(handler, 0, FUEL_X, FUEL_Y) {
                @Override public boolean mayPlace(ItemStack item) { return PowerUnit.fuelTicks(kind, item) > 0; }
                @Override public void setChanged() {
                    if (unit != null) unit.setChanged();
                    super.setChanged();
                }
            });
        }
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 9; col++) {
                addSlot(new Slot(inventory, 9 + row * 9 + col, INV_X + col * 18, INV_Y + row * 18));
            }
        }
        for (int col = 0; col < 9; col++) addSlot(new Slot(inventory, col, INV_X + col * 18, INV_Y + 58));
    }

    private void snapshot() {
        if (unit == null) return;
        for (int i = 0; i < CHANNELS; i++) {
            int value = unit.reading(i);
            data.set(i * 2, value & 65535);
            data.set(i * 2 + 1, value >>> 16);
        }
    }

    int get(int channel) {
        return (data.get(channel * 2) & 65535) | (data.get(channel * 2 + 1) << 16);
    }

    @Override public void broadcastChanges() {
        if (unit != null && unit.getLevel() != null && unit.getLevel().getGameTime() % 5 == 0) snapshot();
        super.broadcastChanges();
    }

    @Override public boolean stillValid(Player player) {
        return unit == null || !unit.isRemoved() && unit.getLevel() == player.level()
            && dev.frontier.industry.Mill.near(player,unit.getBlockPos(),unit.getBlockState(),kind.relay() ? kind.height() + 1 : 2)
            && unit.canInspect(player);
    }

    @Override public boolean clickMenuButton(Player player, int button) {
        if (button != 0 || !kind.terminal() || !(unit instanceof WireNode tap)
                || !stillValid(player)) return false;
        if (!tap.canModify(player)) {
            player.displayClientMessage(Wiring.text("issue.3"), true);
            return false;
        }
        tap.cycle(player);
        snapshot();
        broadcastChanges();
        return true;
    }

    @Override public ItemStack quickMoveStack(Player player, int slotIndex) {
        if (slotIndex < 0 || slotIndex >= slots.size()) return ItemStack.EMPTY;
        Slot from = slots.get(slotIndex);
        if (!from.hasItem()) return ItemStack.EMPTY;
        ItemStack stack = from.getItem();
        ItemStack original = stack.copy();
        int start = kind.fueled() ? 1 : 0;
        boolean moved;
        if (slotIndex < start) {
            moved = moveItemStackTo(stack, start, start + 36, true);
        } else {
            moved = start == 1 && getSlot(0).mayPlace(stack) && moveItemStackTo(stack, 0, 1, false);
            if (!moved) moved = slotIndex < start + 27 ? moveItemStackTo(stack, start + 27, start + 36, false)
                : moveItemStackTo(stack, start, start + 27, false);
        }
        if (!moved) return ItemStack.EMPTY;
        if (stack.isEmpty()) from.setByPlayer(ItemStack.EMPTY);
        else from.setChanged();
        from.onTake(player, stack);
        return original;
    }
}
