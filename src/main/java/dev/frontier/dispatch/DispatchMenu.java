package dev.frontier.dispatch;

import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.item.ItemStack;
import org.jetbrains.annotations.Nullable;

/** Read-only live counters. All mutations use fixed command IDs on the server. */
public final class DispatchMenu extends AbstractContainerMenu {
    private static final int CONTRACT = 0, PHASE = 1, DONE = 2, ON_TIME = 3, TICKS = 4;
    private static final int A = 5, B = 6, FLUID = 7, LOW = 8, HIGH = 9, CONFIRM = 10, RECORDS = 11;
    private static final int WAITING_CHUNKS = RECORDS + Charter.ALL.size();
    private final SimpleContainerData data = new SimpleContainerData(WAITING_CHUNKS + 1);
    @Nullable private final DispatchBoard board;
    private final Player viewer;
    private final BlockPos pos;
    private long armedUntil = Long.MIN_VALUE;
    private long armedEpoch;
    private long viewedEpoch;

    static DispatchMenu client(int id, Inventory inventory, RegistryFriendlyByteBuf buffer) {
        return new DispatchMenu(id, inventory, null, buffer.readBlockPos());
    }

    DispatchMenu(int id, Inventory inventory, DispatchBoard board) {
        this(id, inventory, board, board.getBlockPos());
    }

    private DispatchMenu(int id, Inventory inventory, @Nullable DispatchBoard board, BlockPos pos) {
        super(Dispatch.MENU.get(), id);
        this.board = board;
        this.viewer = inventory.player;
        this.pos = pos;
        snapshot();
        addDataSlots(data);
    }

    public BlockPos pos() { return pos; }
    public int contract() { return board == null ? data.get(CONTRACT) - 1 : board.contract(); }
    public int phase() { return board == null ? data.get(PHASE) : board.phase(); }
    // sampleSignal() leaves signalDirty set when its two-block probe crosses an unloaded chunk.
    public boolean waitingChunks() { return board == null ? data.get(WAITING_CHUNKS)!=0 : phase()==3 && board.signalDirty; }
    public int rounds() { return board == null ? data.get(DONE) : board.rounds(); }
    public int punctual() { return board == null ? data.get(ON_TIME) : board.punctual(); }
    public int ticks() { return board == null ? data.get(TICKS) : board.ticks(); }
    public int itemA() { return board == null ? data.get(A) : board.itemA(); }
    public int itemB() { return board == null ? data.get(B) : board.itemB(); }
    public int mb() { return board == null ? data.get(FLUID) : board.mb(); }
    public int energy() { return board == null ? (data.get(LOW) & 0xffff) | (data.get(HIGH) << 16) : board.energy(); }
    public int best(int index) {
        if (index < 0 || index >= Charter.ALL.size()) return -1;
        return board == null ? data.get(RECORDS + index) - 1 : board.best(index);
    }
    public boolean abandoning() {
        if (board == null) return data.get(CONFIRM) == 1;
        return board.epoch() == armedEpoch && viewer.level().getGameTime() < armedUntil && board.canAbandon();
    }

    private void snapshot() {
        if (board == null) return;
        viewedEpoch = board.epoch();
        data.set(CONTRACT, contract() + 1);
        data.set(PHASE, phase());
        data.set(WAITING_CHUNKS, waitingChunks()?1:0);
        data.set(DONE, rounds());
        data.set(ON_TIME, punctual());
        data.set(TICKS, ticks());
        data.set(A, itemA());
        data.set(B, itemB());
        data.set(FLUID, mb());
        data.set(LOW, energy() & 0xffff);
        data.set(HIGH, energy() >>> 16);
        data.set(CONFIRM, abandoning() ? 1 : 0);
        for (int i = 0; i < Charter.ALL.size(); i++) data.set(RECORDS + i, best(i) + 1);
    }

    @Override public void broadcastChanges() {
        if (board != null && (board.epoch() != viewedEpoch || viewer.level().getGameTime() % 5 == 0
                || data.get(PHASE) != phase() || (data.get(CONFIRM) != 0) != abandoning())) snapshot();
        super.broadcastChanges();
    }

    @Override public boolean stillValid(Player player) {
        return player == viewer && (board == null || board.canUse(player));
    }

    @Override public boolean clickMenuButton(Player player, int id) {
        if (board == null || player.containerMenu != this || !stillValid(player)
                || !getCarried().isEmpty() || viewedEpoch != board.epoch()) return false;
        boolean changed;
        if (id >= 0 && id < Charter.ALL.size()) {
            changed = board.start(id);
        } else {
            switch (id) {
                case 10 -> changed = board.toggle();
                case 11 -> changed = board.claim(player);
                case 12 -> changed = board.cancel(false);
                case 13 -> {
                    if (!board.canAbandon()) return false;
                    armedUntil = player.level().getGameTime() + 100;
                    armedEpoch = board.epoch();
                    changed = true;
                }
                case 14 -> changed = abandoning() && board.cancel(true);
                case 15 -> changed = abandoning();
                default -> { return false; }
            }
        }
        if (!changed) return false;
        if (id != 13) armedUntil = Long.MIN_VALUE;
        snapshot();
        super.broadcastChanges();
        return true;
    }

    @Override public void clicked(int slot, int button, ClickType type, Player player) {}
    @Override public ItemStack quickMoveStack(Player player, int index) { return ItemStack.EMPTY; }
}
