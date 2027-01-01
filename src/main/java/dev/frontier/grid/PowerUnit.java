package dev.frontier.grid;

import dev.frontier.core.IndustryLedger;
import dev.frontier.tech.Binding;
import dev.frontier.tech.Technology;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.util.Mth;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.BlockCapabilityCache;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.items.SlotItemHandler;
import org.jetbrains.annotations.Nullable;

import static dev.frontier.grid.Grid.Kind;
import static dev.frontier.grid.GridMenu.*;

public final class PowerUnit extends GridEntity implements dev.frontier.industry.MillUnit, Technology.Device {
    private final Binding binding;
    @Override public Binding binding() { return binding; }

    private String denied() {
        if (binding == null) return "";
        if (!(level instanceof ServerLevel server) || !binding.running()) return "binding";
        return Technology.has(server.getServer(), binding.team(), "D15") ? "" : "D15";
    }
    @Override public Component status() {
        String problem = denied();
        return problem.isEmpty() ? super.status() : Technology.reason(problem);
    }
    @Override public GridMenu createMenu(int id, Inventory inventory, Player player) {
        if (binding == null) return super.createMenu(id, inventory, player);
        if (!(player instanceof ServerPlayer p)) return null;
        boolean service = !binding.canManageInventory(p) && IndustryLedger.maintenance(p, worldPosition);
        if (!service && !binding.contact(p)) {
            player.displayClientMessage(Technology.reason("binding"), true);
            return null;
        }
        String problem = denied();
        if (!problem.isEmpty()) player.displayClientMessage(Technology.reason(problem), true);
        var menu = super.createMenu(id, inventory, player);
        // This fuel slot also covers vanilla shift-click, which may read the stack before mayPickup.
        // Bind the view to this player. Never let an open menu follow an account transfer.
        var team = binding.team();
        long epoch = binding.epoch();
        menu.slots.set(0, new SlotItemHandler(fuel, 0, FUEL_X, FUEL_Y) {
            private boolean access() {
                return java.util.Objects.equals(team, binding.team()) && epoch == binding.epoch()
                        && (service ? IndustryLedger.maintenance(p, worldPosition)
                            : team != null && binding.canManageInventory(p) && binding.territory());
            }
            @Override public ItemStack getItem() { return access() ? super.getItem() : ItemStack.EMPTY; }
            @Override public boolean mayPlace(ItemStack stack) { return access() && denied().isEmpty() && super.mayPlace(stack); }
            @Override public boolean mayPickup(Player actor) { return actor == p && access() && super.mayPickup(actor); }
            @Override public ItemStack remove(int n) { return access() ? super.remove(n) : ItemStack.EMPTY; }
            @Override public void set(ItemStack stack) { if (access()) super.set(stack); }
            @Override public void setChanged() { PowerUnit.this.setChanged(); super.setChanged(); }
        });
        return menu;
    }
    private final dev.frontier.industry.MillGuard casing=new dev.frontier.industry.MillGuard(this);
    @Override public dev.frontier.industry.MillGuard integrity(){return casing;}
    @Override public void onLoad(){super.onLoad();casing.invalidateHatches(false);}
    @Override public void onChunkUnloaded(){casing.invalidateHatches(true);super.onChunkUnloaded();}
    @Override public void setRemoved(){casing.invalidateHatches(true);super.setRemoved();}

    @Override public net.neoforged.neoforge.energy.IEnergyStorage internalPower(){return port;}
    @Override public net.neoforged.neoforge.items.IItemHandler internalItems(){return automation;}
    

    private static final ResourceLocation FUEL_CELL = Grid.id("fuel_cell");
    private static final ResourceLocation FUSION_CELL = Grid.id("fusion_cell");
    private static final String CHARGE_KEY = "GridEnergy";
    private static final String ITEM_KEY = "FrontierEnergy";
    private static final int RUN = 0, NO_FUEL = 1, FULL = 2, REDSTONE = 3, SHADED = 4,
        NIGHT = 5, WAKE = 6, RESERVE = 7;
    private static final Direction[] SIDES = Direction.values();
    // A queue of generators, never a queue of FE. Only mixed layouts with
    // both a directly touching store and a linked source tap enter it.
    private static final Map<ServerLevel, ArrayList<PowerUnit>> TOP_UP = new IdentityHashMap<>();
    private int holdForWire;
    private final List<BlockCapabilityCache<IEnergyStorage, Direction>> neighbours = new ArrayList<>(6);
    private int energy, burning, batch, generation, status, signal = -1;
    private int environment = -1, blockedBy;
    private int generated, incoming, outgoing, lastGen, lastIn, lastOut;
    private int spentIn, spentOut;
    private long budgetTick = Long.MIN_VALUE;
    private boolean stopped;
    boolean checkSignal = true;
    private final EnergyPort port = new EnergyPort();
    final ItemStackHandler fuel;
    @Nullable private final IItemHandler automation;

    PowerUnit(BlockPos pos, BlockState state) {
        super(Grid.UNITS.get(), pos, state);
        binding = kind == Kind.FUSION ? new Binding(this) : null;
        fuel = new ItemStackHandler(1) {
            @Override public boolean isItemValid(int slot, ItemStack stack) { return fuelTicks(kind, stack) > 0; }
            @Override public int getSlotLimit(int slot) { return 64; }
            @Override protected void onContentsChanged(int slot) { setChanged(); }
        };
        automation = kind.fueled() ? new FuelPort() : null;
    }

    IEnergyStorage electricFace(@Nullable Direction face) {
        return TransferAccess.power(this, face, port);
    }

    @Nullable IItemHandler fuelFace(@Nullable Direction face) {
        return TransferAccess.items(this, face, automation);
    }

    static int fuelTicks(Kind kind, ItemStack stack) {
        if (stack.isEmpty()) return 0;
        return switch (kind) {
            case HEARTH -> Math.max(0, stack.getBurnTime(RecipeType.SMELTING));
            case FUEL -> FUEL_CELL.equals(BuiltInRegistries.ITEM.getKey(stack.getItem())) ? 1200 : 0;
            case FUSION -> FUSION_CELL.equals(BuiltInRegistries.ITEM.getKey(stack.getItem())) ? 6000 : 0;
            default -> 0;
        };
    }

    static int itemCharge(ItemStack stack) {
        CustomData tag = stack.get(DataComponents.CUSTOM_DATA);
        return tag == null ? 0 : tag.copyTag().getInt(ITEM_KEY);
    }

    static void setItemCharge(ItemStack item, int amount) {
        CustomData.update(DataComponents.CUSTOM_DATA, item, tag -> tag.putInt(ITEM_KEY, amount));
    }

    void restoreCharge(ItemStack stack) {
        energy = Mth.clamp(itemCharge(stack), 0, kind.capacity);
        setChanged();
    }

    void insertFuel(Player player, ItemStack held) {
        if (binding != null) {
            String problem = player instanceof ServerPlayer p && binding.contact(p) ? denied() : "binding";
            if (!problem.isEmpty()) {
                player.displayClientMessage(Technology.reason(problem), true);
                return;
            }
        }
        int original = held.getCount();
        int inserted = original - fuel.insertItem(0, held.copy(), false).getCount();
        if (inserted > 0) {
            held.consume(inserted, player);
            player.displayClientMessage(Component.translatable("grid.frontier.loaded", inserted)
                .withStyle(ChatFormatting.AQUA), true);
        } else {
            player.displayClientMessage(Component.translatable("grid.frontier.inventory_full")
                .withStyle(ChatFormatting.GOLD), true);
        }
    }

    @Override void dismantle() {
        ItemStack rest = fuel.extractItem(0, Integer.MAX_VALUE, false);
        if (!rest.isEmpty() && level != null) {
            Containers.dropItemStack(level, worldPosition.getX() + 0.5, worldPosition.getY() + 0.55,
                worldPosition.getZ() + 0.5, rest);
        }
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (binding != null) binding.save(tag);
        if (energy > 0) tag.putInt(CHARGE_KEY, energy);
        if (kind.fueled()) {
            tag.putInt("Burning", burning);
            tag.putInt("Batch", batch);
            if (!fuel.getStackInSlot(0).isEmpty()) tag.put("Fuel", fuel.getStackInSlot(0).save(registries));
        }
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        if (binding != null) binding.load(tag);
        energy = Mth.clamp(tag.getInt(CHARGE_KEY), 0, kind.capacity);
        if (kind.fueled()) {
            batch = Math.max(0, tag.getInt("Batch"));
            burning = Mth.clamp(tag.getInt("Burning"), 0, batch);
            fuel.setStackInSlot(0, tag.contains("Fuel")
                ? ItemStack.parseOptional(registries, tag.getCompound("Fuel")) : ItemStack.EMPTY);
        }
        checkSignal = true;
        environment = -1;
    }

    private boolean startBatch() {
        ItemStack slot = fuel.getStackInSlot(0);
        if (slot.isEmpty()) return false;
        int ticks = fuelTicks(kind, slot);
        if (ticks <= 0) return false;
        ItemStack container = slot.getCraftingRemainingItem();
        if (!container.isEmpty() && slot.getCount() > 1) return false;
        fuel.extractItem(0, 1, false);
        if (!container.isEmpty()) fuel.setStackInSlot(0, container);
        burning = batch = ticks;
        return true;
    }

    /** Sample only on a spread-out schedule, with no global rotor list or forced neighbours. */
    private void sampleSky(ServerLevel server) {
        environment = 0;
        blockedBy = SHADED;
        if (!server.dimensionType().hasSkyLight() || !server.canSeeSky(worldPosition.above())) return;
        if (kind == Kind.SUN) {
            blockedBy = NIGHT;
            if (!server.isDay()) return;
            environment = server.isThundering() ? 16 : server.isRaining() ? 64 : 128;
        } else {
            int wind = Mth.clamp(24 + Math.floorDiv(worldPosition.getY() - 64, 4), 8, 48);
            boolean crowded = false;
            BlockPos.MutableBlockPos test = new BlockPos.MutableBlockPos();
            for (int z = -4; z <= 4 && !crowded; z++) {
                for (int x = -4; x <= 4; x++) {
                    if (x == 0 && z == 0 || x * x + z * z >= 25) continue;
                    test.setWithOffset(worldPosition, x, 0, z);
                    if (server.hasChunkAt(test) && server.getBlockState(test).is(Kind.WIND.block())) {
                        crowded = true;
                        break;
                    }
                }
            }
            blockedBy = crowded ? WAKE : RUN;
            environment = crowded ? Math.max(2, wind / 4) : wind;
        }
    }

    private void produce(ServerLevel server, long time) {
        if (kind.storage()) { status = RESERVE; return; }
        if (stopped) { status = REDSTONE; return; }
        if (binding != null && !denied().isEmpty()) { status = NO_FUEL; return; }
        generation = kind.production;
        if (kind.renewable()) {
            if (environment < 0 || (time + phase) % (kind == Kind.SUN ? 40 : 100) == 0) sampleSky(server);
            generation = environment;
            if (generation == 0) { status = blockedBy; return; }
        }
        // Pause paid batches with fewer than one whole tick free. A power cut
        // or full buffer never consumes a cell, even during an active batch.
        if (kind.capacity - energy < generation) { status = FULL; return; }
        if (kind.fueled()) {
            if (burning == 0 && !startBatch()) { status = NO_FUEL; return; }
            burning--;
        }
        status = kind == Kind.WIND && blockedBy == WAKE ? WAKE : RUN;
        energy += generation;
        generated += generation;
        energyChanged();
    }

    static void install() {
        NeoForge.EVENT_BUS.addListener(PowerUnit::finishCharging);
        NeoForge.EVENT_BUS.addListener(PowerUnit::unloadLevel);
    }

    private static void unloadLevel(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel server) TOP_UP.remove(server);
    }

    private static void finishCharging(LevelTickEvent.Post event) {
        if (!(event.getLevel() instanceof ServerLevel server)) return;
        var list = TOP_UP.get(server);
        if (list == null || list.isEmpty()) return;
        long now = server.getGameTime();
        try {
            for (int i = 0; i < list.size(); i++) {
                PowerUnit unit = list.get(i);
                if (unit.isRemoved() || unit.budgetTick != now || unit.level != server
                        || !server.shouldTickBlocksAt(unit.worldPosition) || !server.hasChunkAt(unit.worldPosition)) continue;
                unit.chargeNeighbours(server, now, unit.holdForWire);
            }
        } finally {
            list.clear();
        }
    }

    private void deliver(ServerLevel server, BlockPos pos, IEnergyStorage target, int available) {
        if (!server.shouldTickBlocksAt(pos) || !ClaimAccess.sameClaim(server, worldPosition, pos)) return;
        int accepted = Mth.clamp(target.receiveEnergy(available, false), 0, available);
        if (accepted > 0) {
            energy -= accepted;
            spentOut += accepted;
            outgoing += accepted;
            energyChanged();
        }
    }

    private void chargeNeighbours(ServerLevel server, long time, int keep) {
        int start = Math.floorMod(time + phase, 6);
        for (int n = 0; n < 6; n++) {
            int available = Math.min(energy - keep, kind.rate - spentOut);
            if (available <= 0) return;
            int index=(start+n)%6;
            if(dev.frontier.industry.Mill.formed(getBlockState()) && SIDES[index]!=dev.frontier.industry.Mill.facing(getBlockState()))continue;
            var cache = neighbours.get(index);
            IEnergyStorage target = cache.getCapability();
            if (target != null && !(target instanceof WireNode.Dock) && target.canReceive() && target.canExtract())
                deliver(server, cache.pos(), target, available);
        }
    }

    private void push(ServerLevel server, long time, int producedNow) {
        if (energy == 0) return;
        if (neighbours.isEmpty()) {
            for (Direction face : SIDES) {
                neighbours.add(BlockCapabilityCache.create(Capabilities.EnergyStorage.BLOCK, server,
                    worldPosition.relative(face), face.getOpposite(), () -> !isRemoved(), () -> {}));
            }
        }
        // Start at a different face every tick. Consumers take priority over
        // batteries, and two adjacent stores never pump energy back and forth.
        int start = Math.floorMod(time + phase, 6);
        boolean reserve = false, linked = false, wireRanFirst = false;
        for (int n = 0; n < 6; n++) {
            int available = Math.min(energy, kind.rate - spentOut);
            if (available <= 0) return;
            int index=(start+n)%6;
            if(dev.frontier.industry.Mill.formed(getBlockState()) && SIDES[index]!=dev.frontier.industry.Mill.facing(getBlockState()))continue;
            var cache = neighbours.get(index);
            IEnergyStorage target = cache.getCapability();
            if (target instanceof WireNode.Dock dock) {
                if (dock.takesFromSource()) {
                    linked = true;
                    wireRanFirst |= dock.hasDispatched(time);
                }
                continue;
            }
            if (target == null || !target.canReceive()) continue;
            if (target.canExtract()) {
                if (!kind.storage()) reserve = true;
                continue;
            }
            deliver(server, cache.pos(), target, available);
        }
        if (!reserve || energy <= 0 || spentOut >= kind.rate) return;
        // A tap across the chunk border may be sleeping while this generator
        // runs on an endpoint ticket. Keep the usual grid-before-storage order.
        if (!linked && server.dimension() == Level.OVERWORLD)
            linked = Wiring.get(server).network.hasSource(worldPosition);
        if (!linked) {
            chargeNeighbours(server, time, 0);
        } else {
            // The order in which chunks tick may put a wire BEFORE its generator.
            // Give that wire a first chance at today's production on its next tick.
            // Anything left from earlier ticks remains free to charge the cabinet.
            holdForWire = wireRanFirst ? Math.min(producedNow, energy) : 0;
            TOP_UP.computeIfAbsent(server, unused -> new ArrayList<>()).add(this);
        }
    }

    @Override void tick(ServerLevel server) {
        if(dev.frontier.industry.Mill.formed(getBlockState()) && !casing.tick(server))return;
        long time = server.getGameTime();
        budget();
        if (checkSignal || !kind.storage() && casing.signalPending() || (time + phase) % 100 == 0) {
            if (!kind.storage()) stopped = casing.powered(server);
            checkSignal = false;
        }
        int before = energy;
        produce(server, time);
        if (binding == null || binding.transfer()) push(server, time, energy - before);
        if ((time + phase) % 20 == 0) {
            lastGen = generated / 20;
            lastIn = incoming / 20;
            lastOut = outgoing / 20;
            boolean lit = kind.storage() ? energy > 0 : generated > 0;
            generated = incoming = outgoing = 0;
            if (lit != getBlockState().getValue(GridBlock.ACTIVE)) {
                server.setBlock(worldPosition, getBlockState().setValue(GridBlock.ACTIVE, lit), 2);
            }
            int reading = chargeSignal();
            if (reading != signal) {
                signal = reading;
                server.updateNeighbourForOutputSignal(worldPosition, getBlockState().getBlock());
                casing.signalChanged();
            }
        }
    }

    int chargeSignal() { return energy == 0 ? 0 : 1 + (int)(14L * energy / kind.capacity); }

    private void budget() {
        if (level != null && budgetTick != level.getGameTime()) {
            budgetTick = level.getGameTime();
            spentIn = spentOut = 0;
        }
    }

    @Override int reading(int channel) {
        if (channel == ISSUE) return denied().isEmpty() ? 0 : 8;
        return switch (channel) {
            case ENERGY -> energy;
            case PRODUCED -> lastGen;
            case SENT -> lastOut;
            case RECEIVED -> lastIn;
            case BURN -> burning;
            case TOTAL -> batch;
            case STATUS -> status;
            default -> 0;
        };
    }

    private final class EnergyPort implements IEnergyStorage {
        @Override public int receiveEnergy(int amount, boolean simulate) {
            if (!canReceive() || amount <= 0) return 0;
            budget();
            int value = Math.min(amount, Math.min(kind.capacity - energy, kind.rate - spentIn));
            if (!simulate && value > 0) {
                energy += value;
                spentIn += value;
                incoming += value;
                energyChanged();
            }
            return value;
        }
        @Override public int extractEnergy(int amount, boolean simulate) {
            if (!canExtract() || amount <= 0) return 0;
            budget();
            int value = Math.min(amount, Math.min(energy, kind.rate - spentOut));
            if (!simulate && value > 0) {
                energy -= value;
                spentOut += value;
                outgoing += value;
                energyChanged();
            }
            return value;
        }
        @Override public int getEnergyStored() { return energy; }
        @Override public int getMaxEnergyStored() { return kind.capacity; }
        @Override public boolean canReceive() { return kind.storage() && !isRemoved(); }
        @Override public boolean canExtract() { return !isRemoved() && (binding == null || binding.transfer()); }
    }

    /** Any face may feed fuel. Only spent containers may leave via automation. */
    private final class FuelPort implements IItemHandler {
        @Override public int getSlots() { return 1; }
        @Override public ItemStack getStackInSlot(int slot) { return !isRemoved() ? fuel.getStackInSlot(slot) : ItemStack.EMPTY; }
        @Override public int getSlotLimit(int slot) { return fuel.getSlotLimit(slot); }
        @Override public boolean isItemValid(int slot, ItemStack stack) { return !isRemoved() && denied().isEmpty() && fuel.isItemValid(slot, stack); }
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            return !isRemoved() && denied().isEmpty() ? fuel.insertItem(slot, stack, simulate) : stack;
        }
        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
            if (amount <= 0 || isRemoved() || fuel.isItemValid(slot, fuel.getStackInSlot(slot))) return ItemStack.EMPTY;
            return fuel.extractItem(slot, amount, simulate);
        }
    }
}
