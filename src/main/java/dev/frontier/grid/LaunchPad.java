package dev.frontier.grid;

import java.lang.ref.WeakReference;
import java.util.UUID;
import dev.frontier.core.IndustryLedger;
import dev.frontier.research.Research;
import dev.frontier.tech.Binding;
import dev.frontier.tech.Technology;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

import static dev.frontier.grid.LaunchPlan.say;

/**
 * A countdown is a revocable reservation. The ship never leaves the pilot's
 * inventory until ignition. One server tick exchanges it for the log, then
 * starts an exclusively cosmetic ascent. Reloads can never run an award again.
 */
public final class LaunchPad extends BlockEntity implements Technology.Device {
    private static final java.util.List<BlockPos> GANTRY = LaunchPlan.STRUCTURE.stream()
        .map(cell -> cell.at(BlockPos.ZERO)).toList();
    private final Binding binding = new Binding(this, GANTRY);
    @Override public Binding binding() { return binding; }
    static final int REQUIRED = 8_192_000, RATE = 32_768;
    static final int IDLE = 0, COUNTDOWN = 1, FLIGHT = 2;
    static final int WAIT = 200, ASCENT = 160;
    private static final ResourceLocation ARK = Grid.id("ark");
    private final Port feed = new Port();
    private int energy, preferredSlot, received;
    private long budgetAt = Long.MIN_VALUE, visited = Long.MIN_VALUE;
    private WeakReference<ServerPlayer> pilot = new WeakReference<>(null);
    private UUID launchTeam;
    private long launchEpoch, launchClaim;
    int phase;
    long start;
    long previewUntil;
    LaunchPad(BlockPos pos, BlockState state) { super(Grid.PAD_ENTITY.get(), pos, state); }

    public Component status() {
        if (phase == FLIGHT) return say("airborne").withStyle(ChatFormatting.AQUA);
        if (phase == COUNTDOWN && level != null) {
            long seconds = Math.clamp((start + WAIT + 19 - level.getGameTime()) / 20, 1, 10);
            return say("count", seconds).withStyle(seconds <= 3 ? ChatFormatting.GOLD : ChatFormatting.AQUA);
        }
        if (level instanceof ServerLevel server && !Technology.has(server.getServer(), binding.team(), "D15"))
            return Technology.reason("D15");
        return say("meter", energy, REQUIRED).withStyle(energy == REQUIRED ? ChatFormatting.GREEN : ChatFormatting.AQUA);
    }

    static boolean ark(ItemStack stack) {
        return !stack.isEmpty() && ARK.equals(BuiltInRegistries.ITEM.getKey(stack.getItem()));
    }

    @Nullable IEnergyStorage capability(@Nullable Direction face) {
        return face == null || face == Direction.DOWN ? feed : null;
    }

    int signal() { return energy == 0 ? 0 : 1 + (int)(14L * energy / REQUIRED); }

    void restore(ItemStack item) {
        energy = Mth.clamp(PowerUnit.itemCharge(item), 0, REQUIRED);
        if (level instanceof ServerLevel server && energy > 0) refresh(server);
    }

    void preview(boolean visible) {
        if (level != null && level.isClientSide) previewUntil = visible ? level.getGameTime() + 900 : 0;
    }

    private void refresh(ServerLevel server) {
        setChanged();
        boolean active = energy == REQUIRED || phase != IDLE;
        BlockState state = getBlockState();
        if (!state.is(Grid.PAD.get())) return;
        if (state.getValue(GridBlock.ACTIVE) != active) {
            server.setBlock(worldPosition, state.setValue(GridBlock.ACTIVE, active), Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        } else server.sendBlockUpdated(worldPosition, state, state, Block.UPDATE_CLIENTS);
    }

    private void report(ServerPlayer owner, LaunchPlan.Check result) {
        if (!result.ready()) {
            owner.displayClientMessage(result.describe().copy().withStyle(ChatFormatting.GOLD), true);
        } else if (energy < REQUIRED) {
            owner.displayClientMessage(say("charge", energy, REQUIRED).withStyle(ChatFormatting.AQUA), true);
        } else owner.displayClientMessage(say("ready").withStyle(ChatFormatting.GREEN), true);
    }

    void inspect(ServerPlayer owner) {
        if (!(level instanceof ServerLevel server)) return;
        if (phase == COUNTDOWN && pilot.get() == owner && owner.isShiftKeyDown()) {
            cancel(server, "manual");
        } else if (phase != IDLE) {
            owner.displayClientMessage(say("busy").withStyle(ChatFormatting.GOLD), true);
        } else if (owner.isShiftKeyDown()) {
            owner.displayClientMessage(say("hidden").withStyle(ChatFormatting.GRAY), true);
        } else if (!binding.contact(owner)) {
            owner.displayClientMessage(Technology.reason("binding"), true);
        } else if (!IndustryLedger.unlocked(server.getServer(), binding.team(), "D15")) {
            owner.displayClientMessage(Technology.reason("D15"), true);
        } else {
            report(owner, LaunchPlan.inspect(server, worldPosition, owner));
        }
    }

    void request(ServerPlayer owner, InteractionHand hand) {
        if (!(level instanceof ServerLevel server)) return;
        if (phase != IDLE) {
            owner.displayClientMessage(say("busy").withStyle(ChatFormatting.GOLD), true);
            return;
        }
        if (!owner.canInteractWithBlock(worldPosition, 2) || !ark(owner.getItemInHand(hand))) return;
        if (!binding.contact(owner)) {
            owner.displayClientMessage(Technology.reason("binding"), true);
            return;
        }
        if (!permitted(server, owner, true)) return;
        LaunchPlan.Check result = LaunchPlan.inspect(server, worldPosition, owner);
        if (!result.ready() || energy != REQUIRED) {
            report(owner, result);
            return;
        }
        Inventory bag = owner.getInventory();
        preferredSlot = hand == InteractionHand.OFF_HAND ? Inventory.SLOT_OFFHAND : bag.selected;
        if (bag.getItem(preferredSlot).getCount() > 1 && bag.getFreeSlot() < 0) {
            owner.displayClientMessage(say("space").withStyle(ChatFormatting.GOLD), true);
            return;
        }
        pilot = new WeakReference<>(owner);
        phase = COUNTDOWN;
        start = visited = server.getGameTime();
        refresh(server);
        announce(server, say("start", owner.getGameProfile().getName()).withStyle(ChatFormatting.AQUA));
        server.playSound(null, worldPosition, SoundEvents.BEACON_ACTIVATE, SoundSource.BLOCKS, 1.0f, 1.1f);
    }

    /** The reservation is local to this countdown. A change of team cannot inherit it. */
    private boolean permitted(ServerLevel level, ServerPlayer owner, boolean reserve) {
        var server = level.getServer();
        UUID who = IndustryLedger.team(owner);
        UUID claim = IndustryLedger.claim(level, worldPosition);
        long land = claim == null ? 0 : IndustryLedger.claimEpoch(level, worldPosition);
        if (who == null || !binding.canManageInventory(owner) || !binding.territory()
                || claim != null && (!claim.equals(who) || land <= 0)
                || !ClaimAccess.canEdit(owner, worldPosition)) {
            owner.displayClientMessage(Technology.reason("binding"), true);
            return false;
        }
        long epoch = IndustryLedger.epoch(server, who);
        if (epoch <= 0 || !reserve && (!who.equals(launchTeam) || launchEpoch != epoch || launchClaim != land)) {
            owner.displayClientMessage(Technology.reason("binding"), true);
            return false;
        }
        if (!IndustryLedger.unlocked(server, who, "D15")) {
            owner.displayClientMessage(Technology.reason("D15"), true);
            return false;
        }
        if (reserve) {
            launchTeam = who;
            launchEpoch = epoch;
            launchClaim = land;
        }
        return true;
    }

    private int findShip(Inventory bag) {
        if (ark(bag.getItem(preferredSlot))) return preferredSlot;
        if (ark(bag.getItem(Inventory.SLOT_OFFHAND))) return Inventory.SLOT_OFFHAND;
        for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) if (ark(bag.getItem(i))) return i;
        return -1;
    }

    private void announce(ServerLevel server, Component line) {
        for (ServerPlayer watcher : server.players()) {
            if (worldPosition.distToCenterSqr(watcher.position()) <= 64 * 64) watcher.displayClientMessage(line, true);
        }
    }

    void cancel(ServerLevel server, String reason) {
        if (phase != COUNTDOWN) return;
        phase = IDLE;
        start = 0;
        pilot.clear();
        announce(server, say(reason).withStyle(ChatFormatting.GOLD));
        if (!reason.equals("removed")) refresh(server);
    }

    void serverTick(ServerLevel server) {
        if (phase == IDLE) return;
        long now = server.getGameTime();
        long elapsed = now - start;
        if (phase == FLIGHT) {
            if (elapsed >= ASCENT || elapsed < 0) {
                phase = IDLE;
                start = 0;
                refresh(server);
            }
            return;
        }
        if (now - visited > 1 || elapsed < 0) {
            cancel(server, "interrupted");
            return;
        }
        visited = now;
        ServerPlayer owner = pilot.get();
        if (owner == null || owner.hasDisconnected() || !owner.isAlive() || owner.isRemoved()
                || owner.isSpectator() || owner.level() != server || worldPosition.distToCenterSqr(owner.position()) > 32 * 32) {
            cancel(server, "absent");
            return;
        }
        if (!permitted(server, owner, false)) {
            cancel(server, "interrupted");
            return;
        }
        if (elapsed <= 0 || elapsed % 5 != 0) return;
        Inventory bag = owner.getInventory();
        int slot = findShip(bag);
        if (slot < 0) {
            cancel(server, "ship_missing");
            return;
        }
        if (elapsed % 20 != 0) return;
        // Check geometry once a second, and both geometry and all claim permissions
        // again at the actual commit. Partial builds never debit the player.
        LaunchPlan.Check check = LaunchPlan.inspect(server, worldPosition, elapsed >= WAIT ? owner : null);
        if (!check.ready() || energy < REQUIRED) {
            cancel(server, "interrupted");
            report(owner, check);
            return;
        }
        if (elapsed < WAIT) {
            int seconds = (int)((WAIT - elapsed) / 20);
            announce(server, say("count", seconds).withStyle(seconds < 4 ? ChatFormatting.GOLD : ChatFormatting.AQUA));
            server.playSound(null, worldPosition, SoundEvents.COPPER_BULB_TURN_ON, SoundSource.BLOCKS, .75f, 1.0f);
            return;
        }
        ItemStack stack = bag.getItem(slot);
        int dest = stack.getCount() == 1 ? slot : bag.getFreeSlot();
        if (dest < 0) { cancel(server, "space"); return; }
        if (!permitted(server, owner, false)) { cancel(server, "interrupted"); return; }
        ItemStack log = FlightRecord.create(owner, worldPosition, server.getDayTime() / 24000L + 1);
        // Both sides of the item exchange are in a single player's save.
        // No item entities, deferred mail, separate completion callback or replay.
        if (dest != slot) stack.shrink(1);
        bag.setItem(dest, log);
        energy = 0;
        phase = FLIGHT;
        start = now;
        pilot.clear();
        bag.setChanged();
        Research.flight(server.getServer(), launchTeam, log);
        owner.containerMenu.broadcastChanges();
        refresh(server);
        announce(server, say("lift", owner.getGameProfile().getName()).withStyle(ChatFormatting.AQUA));
        owner.sendSystemMessage(say("success").withStyle(ChatFormatting.GOLD));
        server.playSound(null, worldPosition, SoundEvents.FIREWORK_ROCKET_LAUNCH, SoundSource.BLOCKS, 1.8f, .55f);
    }

    @Override public void onChunkUnloaded() {
        if (phase == COUNTDOWN) {
            phase = IDLE;
            pilot.clear();
        }
        super.onChunkUnloaded();
    }

    @Override public boolean onlyOpCanSetNbt() { return true; }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        binding.save(tag);
        if (energy > 0) tag.putInt("GridEnergy", energy);
        // Only the visual phase may survive reload. An interrupted countdown
        // carries no debt or reward and therefore intentionally isn't saved.
        if (phase == FLIGHT) tag.putLong("FlightStart", start);
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        // Server reservations live only in memory. CountStart is a display field on client packets.
        pilot.clear();
        launchTeam = null;
        launchEpoch = launchClaim = visited = 0;
        binding.load(tag);
        energy = Mth.clamp(tag.getInt("GridEnergy"), 0, REQUIRED);
        phase = tag.contains("FlightStart") ? FLIGHT
                : level != null && level.isClientSide && tag.contains("CountStart") ? COUNTDOWN : IDLE;
        start = phase == IDLE ? 0 : tag.getLong(phase == FLIGHT ? "FlightStart" : "CountStart");
        if (phase != IDLE) previewUntil = 0;
    }

    @Override public CompoundTag getUpdateTag(HolderLookup.Provider registries) {
        CompoundTag data = new CompoundTag();
        if (phase == FLIGHT) data.putLong("FlightStart", start);
        if (phase == COUNTDOWN) data.putLong("CountStart", start);
        return data;
    }

    @Override public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    private final class Port implements IEnergyStorage {
        @Override public int receiveEnergy(int request, boolean simulate) {
            if (!canReceive() || request <= 0 || !(level instanceof ServerLevel server)) return 0;
            if (budgetAt != server.getGameTime()) {
                budgetAt = server.getGameTime();
                received = 0;
            }
            int n = Math.min(Math.min(RATE - received, request), REQUIRED - energy);
            if (!simulate && n > 0) {
                int oldSignal = signal();
                energy += n;
                received += n;
                if (energy == REQUIRED) refresh(server);
                else if (signal() != oldSignal) setChanged();
                else server.blockEntityChanged(worldPosition);
            }
            return n;
        }
        @Override public boolean canReceive() { return !isRemoved() && phase == IDLE; }
        @Override public boolean canExtract() { return false; }
        @Override public int getEnergyStored() { return energy; }
        @Override public int getMaxEnergyStored() { return REQUIRED; }
        @Override public int extractEnergy(int amount, boolean simulate) { return 0; }
    }
}
