package dev.frontier.field;

import dev.frontier.core.IndustryLedger;
import dev.frontier.tech.Binding;
import dev.frontier.tech.Technology;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.items.IItemHandler;

/** Extract-only output, receive-only power. The physical seam is always in the same chunk. */
public final class DrillEntity extends BlockEntity implements dev.frontier.industry.MillUnit, Technology.Device {
    private final Binding binding = new Binding(this);
    private boolean improve, batchImprove;
    private long confirmUntil;
    private java.util.UUID confirming;
    @Override public Binding binding() { return binding; }
    @Override public boolean onlyOpCanSetNbt() { return true; }
    private final dev.frontier.industry.MillGuard casing=new dev.frontier.industry.MillGuard(this);
    @Override public dev.frontier.industry.MillGuard integrity(){return casing;}
    @Override public void onLoad(){super.onLoad();casing.invalidateHatches(false);}
    @Override public void onChunkUnloaded(){casing.invalidateHatches(true);super.onChunkUnloaded();}
    @Override public void setRemoved(){casing.invalidateHatches(true);super.setRemoved();}

    @Override public net.neoforged.neoforge.energy.IEnergyStorage internalPower(){return power;}
    @Override public net.neoforged.neoforge.items.IItemHandler internalItems(){return outlet;}
    

    private final boolean turbo;
    private final int phase;
    private final BlockPos below;
    private ItemStack output = ItemStack.EMPTY;
    private int energy, progress, glow;
    private long nextToggle;
    private boolean paused, powered;
    boolean signalDirty = true;
    private Seam cut;
    private int grade = 1;
    private BlockState lastFloor;
    private Item ore;
    static final int PULSE = 5;

    public DrillEntity(BlockPos pos, BlockState state) {
        super(Field.DRILL_ENTITY.get(), pos, state);
        turbo = ((DrillBlock)state.getBlock()).turbo;
        phase = Math.floorMod(pos.hashCode(), PULSE);
        below = pos.below();
    }

    private boolean saving() { return progress > 0 ? batchImprove : improve; }
    public int watts() { return turbo ? 160 : saving() ? 20 : 24; }
    public int energy() { return energy; }
    public int capacity() { return (turbo ? 160 : 24) * 500; }
    public int buffered() { return output.getCount(); }
    public int progress() { return progress; }
    public int cycleTicks() { return cut == null ? 0 : cut.ticks(turbo, grade); }
    public int grade() { return grade; }
    public Seam seam() { return cut; }
    public boolean paused() { return paused; }
    private String denied() {
        if (!turbo && !saving()) return binding.transfer() ? "" : "binding";
        if (!(level instanceof ServerLevel server) || !binding.running()) return "binding";
        if (!turbo && !binding.attended()) return "binding";
        if (!turbo) return Technology.has(server.getServer(), binding.team(), "B3") ? "" : "B3";
        if (!Technology.has(server.getServer(), binding.team(), "D04")) return "D04";
        return cut == Seam.PRISM && !Technology.has(server.getServer(), binding.team(), "D11") ? "D11" : "";
    }

    void tune(ServerPlayer player) {
        if (turbo || !binding.contact(player) || !binding.running()) {
            player.displayClientMessage(Technology.reason("binding"), true);
            return;
        }
        if (paused && progress > 0 && batchImprove) {
            if (!IndustryLedger.manager(player, binding.team())) return;
            if (!player.getUUID().equals(confirming) || level.getGameTime() > confirmUntil) {
                confirming = player.getUUID();
                confirmUntil = level.getGameTime() + 80;
                player.displayClientMessage(Component.literal("4 秒内再次操作放弃本批，已耗电不返还"), true);
                return;
            }
            progress = 0;
            batchImprove = improve = false;
            confirming = null;
        } else {
            if (!improve && !Technology.has(player.getServer(), binding.team(), "B3")) {
                player.displayClientMessage(Technology.reason("B3"), true);
                return;
            }
            improve = !improve;
        }
        dirty();
        player.displayClientMessage(Component.literal("B3 · 下批 " + (improve ? "20 FE/t" : "24 FE/t")
                + (improve && !binding.claimed() ? " · 野外试用一批" : "")), true);
    }
    public String stateKey() {
        if (cut == null) return "missing";
        if (cycleTicks() <= 0) return "weak";
        if (paused) return "paused";
        if (powered) return "signal";
        if (!denied().isEmpty()) return "paused";
        if (blocked()) return "full";
        if (energy < watts() && glow == 0) return "low";
        return "active";
    }

    private boolean blocked() {
        return !output.isEmpty() && (!output.is(ore) || output.getCount() + cut.count > output.getMaxStackSize());
    }

    /** Exposed to Jade/diagnostics. format uses the observing client's language. */
    public Component status() {
        String problem = denied();
        if (!problem.isEmpty()) return Technology.reason(problem);
        Component state = Field.text("drill." + stateKey());
        if (cut == null || cycleTicks() == 0) return state;
        int pct = 100 * progress / cycleTicks();
        return Field.text("drill.status", Field.material(cut), Field.grade(grade), state, pct, energy, buffered())
                .copy().append(" · " + watts() + " FE/t" + (saving() ? " B3" : ""));
    }

    void interact(Player player) {
        if (!(player instanceof ServerPlayer sp) || !binding.contact(sp)) {
            player.displayClientMessage(Technology.reason("binding"), true);
            return;
        }
        if (player.isShiftKeyDown()) {
            if(level.getGameTime()>=nextToggle) {
                nextToggle=level.getGameTime()+6;
                paused = !paused;
                dirty();
                level.playSound(null, worldPosition, SoundEvents.LEVER_CLICK, SoundSource.BLOCKS, .5F, paused ? .6F : .9F);
            }
        } else if (!output.isEmpty()) {
            int before = output.getCount();
            Component name = output.getHoverName();
            player.addItem(output);
            int given = before - output.getCount();
            if (given > 0) {
                setChanged();
                player.displayClientMessage(Field.text("drill.taken", given, name, buffered()), true);
                return;
            }
            player.displayClientMessage(Field.text("drill.no_space"), true);
            return;
        }
        Component message = status();
        if (!turbo && !player.isShiftKeyDown() && Technology.has(sp.getServer(), binding.team(), "B3"))
            message = message.copy().append(" · ").append(Component.translatable("tech.frontier.drill"));
        player.displayClientMessage(message, true);
    }

    int comparator() {
        if (output.isEmpty()) return 0;
        // A three-item batch cannot fit in the final unused slot.
        if (cut != null && blocked()) return 15;
        return 1 + 14 * buffered() / output.getMaxStackSize();
    }

    ItemStack emptyOnRemoval() {
        ItemStack saved = output;
        output = ItemStack.EMPTY;
        return saved;
    }

    @Override public void setChanged() {
        super.setChanged();
        if (casing!=null)casing.signalChanged();
    }
    private void dirty() {
        // Energy changes do not need a neighbour comparator update.
        if (level != null) level.blockEntityChanged(worldPosition);
    }

    private void refreshFloor(Level level) {
        BlockState floor = level.getBlockState(below);
        if (lastFloor == floor) return;
        lastFloor = floor;
        Seam next = floor.getBlock() instanceof DepositBlock b ? b.seam : null;
        int quality = next != null ? floor.getValue(DepositBlock.GRADE) : 1;
        if (cut != next || quality != grade) {
            progress = 0;
            batchImprove = false;
            cut = next;
            grade = quality;
            dirty();
        }
        ore = cut == null ? null : Field.product(cut);
    }

    void tick(Level level, BlockPos pos, BlockState state) {
        if ((level.getGameTime() + phase) % PULSE != 0) return;
        if(dev.frontier.industry.Mill.formed(state) && !casing.tick((net.minecraft.server.level.ServerLevel)level))return;
        refreshFloor(level);
        if (signalDirty || casing.signalPending() || (level.getGameTime() + phase) % 100 == 0) {
            // Avoid signal propagation walking across an unloaded chunk boundary.
            powered = casing.powered(level);
            signalDirty = false;
        }
        int duration = cycleTicks();
        boolean worked = false;
        // One pulse may pay the tail of a B3 batch and a few ticks of a regular one.
        // Test space, permission and the new price again before paying the remainder.
        for (int remaining = PULSE; !paused && !powered && remaining > 0 && duration > 0 && !blocked();) {
            int price = watts();
            if (energy < price || !denied().isEmpty()) break;
            int ticks = Math.min(Math.min(remaining, energy / price), duration - progress);
            if (ticks <= 0) break;
            if (progress == 0) batchImprove = improve;
            progress += ticks;
            energy -= ticks * price;
            remaining -= ticks;
            if (progress == duration) {
                if (output.isEmpty()) output = new ItemStack(ore, cut.count);
                else output.grow(cut.count);
                progress = 0;
                if (batchImprove && !binding.claimed()) improve = false;
                batchImprove = false;
                setChanged();
            } else dirty();
            worked = true;
        }
        // Hysteresis avoids light engine churn on trickle supplies.
        glow = worked ? 4 : paused || powered || duration == 0 ? 0 : Math.max(0, glow - 1);
        if (state.getValue(DrillBlock.LIT) != (glow > 0)) {
            level.setBlock(pos, state.setValue(DrillBlock.LIT, glow > 0), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
    }

    final IEnergyStorage power = new IEnergyStorage() {
        @Override public int receiveEnergy(int amount, boolean simulate) {
            if (amount <= 0 || isRemoved()) return 0;
            int accepted = Math.min(amount, capacity() - energy);
            if (accepted > 0 && !simulate) { energy += accepted; dirty(); }
            return accepted;
        }
        @Override public int extractEnergy(int amount, boolean simulate) { return 0; }
        @Override public int getEnergyStored() { return energy; }
        @Override public int getMaxEnergyStored() { return capacity(); }
        @Override public boolean canExtract() { return false; }
        @Override public boolean canReceive() { return !isRemoved(); }
    };

    final IItemHandler outlet = new IItemHandler() {
        @Override public int getSlots() { return 1; }
        @Override public ItemStack getStackInSlot(int slot) { return slot == 0 && !isRemoved() ? output : ItemStack.EMPTY; }
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) { return stack; }
        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
            if (slot != 0 || amount <= 0 || output.isEmpty() || !binding.transfer()) return ItemStack.EMPTY;
            if (simulate) return output.copyWithCount(Math.min(amount, output.getCount()));
            ItemStack removed = output.split(amount);
            setChanged();
            return removed;
        }
        @Override public int getSlotLimit(int slot) { return slot == 0 ? 64 : 0; }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return false; }
    };

    @Override
    protected void saveAdditional(CompoundTag data, HolderLookup.Provider registries) {
        super.saveAdditional(data, registries);
        binding.save(data);
        data.putBoolean("TechImprove", improve);
        if (progress > 0) data.putBoolean("TechBatchImprove", batchImprove);
        data.putInt("energy", energy);
        data.putInt("progress", progress);
        data.putBoolean("paused", paused);
        data.putInt("grade", grade);
        if (cut != null) data.putString("seam", cut.id);
        if (!output.isEmpty()) data.put("output", output.save(registries));
    }

    @Override
    protected void loadAdditional(CompoundTag data, HolderLookup.Provider registries) {
        super.loadAdditional(data, registries);
        binding.load(data);
        improve = !turbo && data.getBoolean("TechImprove");
        batchImprove = !turbo && data.getBoolean("TechBatchImprove");
        energy = Math.clamp(data.getInt("energy"), 0, capacity());
        paused = data.getBoolean("paused");
        grade = Math.clamp(data.getInt("grade"), 0, 2);
        try { cut = Seam.valueOf(data.getString("seam").toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { cut = null; }
        progress = Math.clamp(data.getInt("progress"), 0, Math.max(0, cycleTicks() - 1));
        output = ItemStack.parseOptional(registries, data.getCompound("output"));
        output.limitSize(output.getMaxStackSize());
        ore = cut == null ? null : Field.product(cut);
        lastFloor = null;
        signalDirty = true;
    }
}
