package dev.frontier.sky;

import dev.frontier.grid.ClaimAccess;
import java.util.Arrays;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.Nullable;

/**
 * One permanent receipt book per sector. Inputs are consumed on delivery.
 * The controller alone moves the stage and settles simultaneous trial rounds.
 */
public final class SkyDock extends BlockEntity {
    static final int LIQUID = 3, POWER = 4, RATE = SkyOrders.OUTPUT;
    private static final int TRIAL = 4, ONLINE = 5, ROUNDS = SkyOrders.ROUNDS;

    @Nullable private BlockPos center;
    @Nullable private UUID project;
    private int sector = -1, tier, rounds;
    private boolean sealed;
    private final int[] paid = new int[5];
    private final Item[] inputs = new Item[3];
    private Fluid medium = Fluids.EMPTY;
    @Nullable private SkyOrders.Order order;
    private long outputTick = Long.MIN_VALUE;
    private int sent;
    private final BlockPos eastPeer;

    public SkyDock(BlockPos pos, BlockState state) {
        super(Sky.DOCK.get(), pos, state);
        eastPeer = worldPosition.east(3);
    }

    @Nullable BlockPos center() { return center; }
    /** Address-only view for the ticket allocator. No call here may wake the controller. */
    public java.util.List<BlockPos> powerFootprint() {
        if (center == null || project == null || !matches(center, sector) || !attached()) return java.util.List.of();
        var world = (ServerLevel)level;
        if (world.hasChunkAt(center) && SkyCore.live(world, center, project) == null) return java.util.List.of();
        return SkySite.region(center);
    }
    @Nullable public UUID powerOwner() {
        if (center == null || project == null || !matches(center, sector) || !attached()) return null;
        var world = (ServerLevel)level;
        if (!world.hasChunkAt(center)) return null;
        var core = SkyCore.live(world, center, project);
        return core == null ? dev.frontier.core.IndustryLedger.UNKNOWN_CLAIM : core.gridTeam();
    }
    @Nullable UUID projectId() { return project; }
    int sector() { return sector; }
    int tier() { return tier; }
    boolean sealed() { return sealed; }
    int amount(int slot) { return slot >= 0 && slot < paid.length ? paid[slot] : 0; }

    private boolean matches(BlockPos origin, int index) {
        return index >= 0 && index < 8 && worldPosition.equals(origin.offset(SkyOrders.anchor(index)));
    }

    private boolean attached() {
        return !isRemoved() && level instanceof ServerLevel server && server.getServer().isSameThread()
            && server.hasChunkAt(worldPosition) && server.getBlockEntity(worldPosition) == this;
    }

    /** Re-evaluate the live controller and claims even for an old capability handle. */
    boolean accessible(ServerLevel server) {
        if (server != level || center == null || project == null || !attached()
                || !server.shouldTickBlocksAt(worldPosition) || !server.shouldTickBlocksAt(center)
                || !server.hasChunkAt(center) || !ClaimAccess.sameClaim(server, worldPosition, center)) return false;
        SkyCore core = SkyCore.live(server, center, project);
        return core != null && core.access(sector);
    }

    private boolean active() {
        return level instanceof ServerLevel server && accessible(server);
    }

    private void changed() {
        // The panel has no comparator. Avoid notifying nearby belts on every FE contribution.
        if (level instanceof ServerLevel server) server.blockEntityChanged(worldPosition);
    }

    void bind(BlockPos origin, UUID id, int index) {
        if (project != null || id == null || origin == null || !matches(origin, index) || !attached()) return;
        center = origin.immutable();
        project = id;
        sector = index;
        changed();
        wakePorts();
    }

    private void select(@Nullable SkyOrders.Order recipe) {
        order = recipe;
        for (int i = 0; i < inputs.length; i++) inputs[i] = recipe == null ? Items.AIR : recipe.item(i);
        medium = recipe == null ? Fluids.EMPTY : recipe.fluid();
    }

    void program(int next) {
        if (project == null || next <= tier || next > ONLINE || !attached()) return;
        select(next < ONLINE ? SkyOrders.order(sector, next) : null);
        tier = next;
        rounds = next == TRIAL ? ROUNDS : 0;
        Arrays.fill(paid, 0);
        changed();
        wakePorts();
    }

    boolean seal(ItemStack stack) {
        if (sealed || tier == ONLINE || !plain(stack) || !active() || !stack.is(SkyOrders.seal(sector))) return false;
        sealed = true;
        stack.shrink(1);
        changed();
        wakePorts();
        return true;
    }

    private static boolean plain(ItemStack stack) {
        return !stack.isEmpty() && stack.getComponentsPatch().isEmpty();
    }

    int ceiling(int slot) {
        if (!sealed || order == null || slot < 0 || slot >= paid.length) return 0;
        int multiplier = tier == TRIAL ? Math.min(2, rounds) : 1;
        return (int)Math.min(Integer.MAX_VALUE, (long)order.need(slot) * multiplier);
    }

    int space(int slot) { return Math.max(0, ceiling(slot) - amount(slot)); }

    boolean accepts(int slot, ItemStack stack) {
        return slot >= 0 && slot < LIQUID && plain(stack) && space(slot) > 0 && stack.is(inputs[slot]);
    }

    boolean accepts(FluidStack stack) {
        return !stack.isEmpty() && stack.getComponentsPatch().isEmpty() && space(LIQUID) > 0
            && stack.getFluid() == medium;
    }

    /** Only after a fresh permission and type check. Never stores a caller-owned object. */
    int credit(int slot, int offered, boolean simulate) {
        if (offered <= 0) return 0;
        int accepted = Math.min(space(slot), offered);
        if (!simulate && accepted > 0) {
            paid[slot] += accepted;
            changed();
        }
        return accepted;
    }

    int deposit(ItemStack stack) {
        if (!plain(stack) || !active()) return 0;
        for (int slot = 0; slot < LIQUID; slot++) {
            if (!accepts(slot, stack)) continue;
            int take = credit(slot, stack.getCount(), false);
            stack.shrink(take);
            return take;
        }
        return 0;
    }

    int acceptFluid(FluidStack stack, boolean simulate) {
        return active() && accepts(stack) ? credit(LIQUID, stack.getAmount(), simulate) : 0;
    }

    boolean ready() {
        if (!sealed || order == null || (tier == TRIAL && rounds <= 0)) return false;
        for (int i = 0; i < paid.length; i++) if (paid[i] < order.need(i)) return false;
        return true;
    }

    void spend() {
        if (tier != TRIAL || !ready() || !attached()) return;
        for (int i = 0; i < paid.length; i++) paid[i] -= order.need(i);
        rounds--;
        changed();
    }

    void remaining(int left) {
        // Tighten only. Never erase a delivered lot or permit an older menu to refill it.
        if (tier != TRIAL || left < 0 || left >= rounds || !attached()) return;
        rounds = left;
        changed();
    }

    boolean generating() { return tier == ONLINE && sealed; }

    /** All faces and the active east push debit this one game-time allowance. */
    int extract(int request, boolean simulate) {
        if (!generating() || request <= 0 || !(level instanceof ServerLevel server)) return 0;
        long now = server.getGameTime();
        int used = outputTick == now ? sent : 0;
        int take = Math.min(request, RATE - used);
        if (!simulate && take > 0) {
            outputTick = now;
            sent = used + take;
            changed();
        }
        return take;
    }

    void output(ServerLevel server) { push(server, false); }
    void topUp(ServerLevel server) { push(server, true); }

    private void push(ServerLevel server, boolean afterWires) {
        if (!generating() || !accessible(server) || extract(RATE, true) == 0) return;
        IEnergyStorage target = SkyPort.eastSink(server, worldPosition);
        if (target == null || !target.canReceive()) return;
        if (!afterWires && SkyReserve.defer(server, this, eastPeer)) return;
        // Reserve before the callback: a neighbour can synchronously poll the underside.
        int offer = extract(RATE, true);
        if (offer == 0) return;
        outputTick = server.getGameTime();
        sent = RATE;
        int took = 0;
        try {
            took = Math.clamp(target.receiveEnergy(offer, false), 0, offer);
        } finally {
            sent -= offer - took;
            if (took > 0) changed();
        }
    }

    private void wakePorts() {
        if (level instanceof ServerLevel server && server.getServer().isSameThread())
            SkyPort.invalidate(server, worldPosition);
    }

    @Override public void onLoad() {
        super.onLoad();
        wakePorts();
    }

    @Override public void setRemoved() {
        super.setRemoved();
        wakePorts();
    }

    @Override public void onChunkUnloaded() {
        super.onChunkUnloaded();
        wakePorts();
    }

    @Override public boolean onlyOpCanSetNbt() { return true; }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (project == null || center == null) return;
        tag.putInt("DockVersion", 1);
        tag.putLong("Center", center.asLong());
        tag.putUUID("Project", project);
        tag.putInt("Sector", sector);
        tag.putInt("Tier", tier);
        tag.putBoolean("Sealed", sealed);
        tag.putInt("Rounds", rounds);
        tag.putIntArray("Paid", paid.clone());
        if (tier == ONLINE && sent > 0) {
            tag.putLong("OutputTick", outputTick);
            tag.putInt("Sent", sent);
        }
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        center = null;
        project = null;
        select(null);
        sector = -1;
        tier = rounds = sent = 0;
        outputTick = Long.MIN_VALUE;
        sealed = false;
        Arrays.fill(paid, 0);
        if (tag.getInt("DockVersion") != 1 || !tag.hasUUID("Project") || !tag.contains("Center")) return;
        BlockPos from = BlockPos.of(tag.getLong("Center"));
        int index = tag.getInt("Sector"), phase = tag.getInt("Tier"), left = tag.getInt("Rounds");
        int[] counts = tag.getIntArray("Paid");
        boolean stamped = tag.getBoolean("Sealed");
        if (!matches(from, index) || phase < 0 || phase > ONLINE || counts.length != paid.length
                || left < 0 || left > (phase == TRIAL ? ROUNDS : 0)) return;
        SkyOrders.Order recipe = phase > 0 && phase < ONLINE ? SkyOrders.order(index, phase) : null;
        for (int i = 0; i < counts.length; i++) {
            long cap = stamped && recipe != null ? (long)recipe.need(i) * (phase == TRIAL ? 2 : 1) : 0;
            if (counts[i] < 0 || counts[i] > cap) return;
        }
        int used = tag.getInt("Sent");
        if (used < 0 || used > RATE || (used > 0 && (phase != ONLINE || !tag.contains("OutputTick")))) return;
        sector = index;
        center = from;
        project = tag.getUUID("Project");
        tier = phase;
        select(recipe);
        rounds = left;
        sealed = stamped;
        System.arraycopy(counts, 0, paid, 0, counts.length);
        sent = used;
        if (sent > 0) outputTick = tag.getLong("OutputTick");
    }
}
