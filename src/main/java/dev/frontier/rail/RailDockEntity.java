package dev.frontier.rail;

import dev.frontier.grid.ClaimAccess;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.MinecartChest;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PoweredRailBlock;
import net.minecraft.world.level.block.RailBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.ItemHandlerHelper;
import net.neoforged.neoforge.items.ItemStackHandler;
import net.neoforged.neoforge.items.wrapper.InvWrapper;
import org.jetbrains.annotations.Nullable;

import static dev.frontier.rail.RailDockBlock.FACING;
import static dev.frontier.rail.RailDockBlock.UNLOADING;

/** Each transaction is synchronous and touches only two owned inventories in one column. */
public final class RailDockEntity extends BlockEntity {
    private static final int SLOTS = 4, BATCH = 16, TARGET = 64, TIMEOUT = 100;
    private final ItemStackHandler buffer = new ItemStackHandler(SLOTS) {
        @Override protected void onContentsChanged(int slot) {
            // Dirty the on-disk buffer without a synchronous neighbour/comparator callback.
            if (level instanceof ServerLevel world) world.blockEntityChanged(worldPosition);
        }
        @Override public int getSlotLimit(int slot) { return 64; }
    };

    // A cached sided capability must respect subsequent tool toggles and removal.
    final IItemHandler port = new IItemHandler() {
        @Override public int getSlots() { return SLOTS; }
        @Override public int getSlotLimit(int slot) { return buffer.getSlotLimit(slot); }
        @Override public ItemStack getStackInSlot(int slot) {
            return closing || isRemoved() ? ItemStack.EMPTY : buffer.getStackInSlot(slot);
        }
        @Override public boolean isItemValid(int slot, ItemStack stack) {
            return !closing && !isRemoved() && !unloading() && buffer.isItemValid(slot, stack);
        }
        @Override public ItemStack insertItem(int slot, ItemStack stack, boolean simulate) {
            if (!isItemValid(slot, stack) || stack.isEmpty()) return stack;
            // Isolate accepted stacks from callers that still own the incoming object.
            return buffer.insertItem(slot, simulate ? stack : stack.copy(), simulate);
        }
        @Override public ItemStack extractItem(int slot, int amount, boolean simulate) {
            return !closing && !isRemoved() && unloading() && amount > 0
                ? buffer.extractItem(slot, amount, simulate) : ItemStack.EMPTY;
        }
    };

    // Timing state alone is transient. A newly loaded partial cart gets the full grace period.
    private UUID active;
    private long lastSeen, nextWork, quietSince;
    private int previousCount;
    private boolean closing;

    RailDockEntity(BlockPos pos, BlockState state) {
        super(Rail.DOCK_TYPE.get(), pos, state);
    }

    private Direction heading() { return getBlockState().getValue(FACING); }
    private boolean unloading() { return getBlockState().getValue(UNLOADING); }
    private RailShape axis() {
        return heading().getAxis() == Direction.Axis.X ? RailShape.EAST_WEST : RailShape.NORTH_SOUTH;
    }

    @Nullable private String platform(ServerLevel world) {
        var rail = world.getBlockState(worldPosition.above());
        if (!rail.is(Blocks.RAIL) || rail.getValue(BlockStateProperties.WATERLOGGED)) return "track";
        RailShape shape = rail.getValue(RailBlock.SHAPE);
        if (shape != RailShape.EAST_WEST && shape != RailShape.NORTH_SOUTH) return "track";
        return shape == axis() ? null : "align";
    }

    @Nullable private String exit(ServerLevel world, @Nullable MinecartChest here) {
        var next = worldPosition.above().relative(heading());
        if (!world.hasChunkAt(next) || !world.isPositionEntityTicking(next)) return "sleeping";
        if (!ClaimAccess.sameClaim(world, worldPosition, next)) return "boundary";
        BlockState rail = world.getBlockState(next);
        if (rail.is(Blocks.POWERED_RAIL)) {
            if (!rail.getValue(PoweredRailBlock.POWERED)) return "brake";
            if (rail.getValue(PoweredRailBlock.SHAPE) != axis()) return "exit";
        } else if (!rail.is(Blocks.RAIL) || rail.getValue(RailBlock.SHAPE) != axis()) return "exit";
        if (rail.getValue(BlockStateProperties.WATERLOGGED)) return "exit";
        if (!world.getEntitiesOfClass(AbstractMinecart.class, new AABB(next),
                cart -> cart != here && cart.isAlive()).isEmpty()) return "busy";
        return null;
    }

    /** Both adapters are private: a station buffer and the exact vanilla chest cart.
     * No third-party simulation, event, external export or asynchronous callback occurs
     * between acceptance and source removal. Only debit what actually fitted. */
    private static int move(IItemHandler from, IItemHandler to, int limit) {
        int moved = 0;
        for (int i = 0; i < from.getSlots() && moved < limit; i++) {
            ItemStack existing = from.getStackInSlot(i);
            if (existing.isEmpty()) continue;
            int take = Math.min(limit - moved, Math.min(existing.getCount(), existing.getMaxStackSize()));
            ItemStack offered = existing.copyWithCount(take);
            int accepted = take - ItemHandlerHelper.insertItemStacked(to, offered, false).getCount();
            if (accepted <= 0) continue;
            from.extractItem(i, accepted, false);
            moved += accepted;
        }
        return moved;
    }

    private static int contents(MinecartChest cart) {
        int count = 0;
        for (int i = 0; i < cart.getContainerSize(); i++) count += cart.getItem(i).getCount();
        return count;
    }

    private void hold(MinecartChest cart) {
        if (cart.getDeltaMovement().horizontalDistanceSqr() > 1.0e-8) cart.hasImpulse = true;
        cart.setDeltaMovement(Vec3.ZERO);
        cart.setPos(worldPosition.getX() + 0.5, worldPosition.getY() + 1.0625, worldPosition.getZ() + 0.5);
    }

    private void depart(ServerLevel world, MinecartChest cart) {
        hold(cart);
        FreightPass.depart(cart, worldPosition, world.getGameTime());
        cart.setDeltaMovement(Vec3.atLowerCornerOf(heading().getNormal()).scale(0.38));
        cart.hasImpulse = true;
        world.playSound(null, worldPosition, SoundEvents.TRIPWIRE_CLICK_ON, SoundSource.BLOCKS, .42F, .86F);
        active = null;
    }

    void serve(ServerLevel world, MinecartChest cart) {
        if (closing || isRemoved() || !FreightPass.registered(cart)) return;
        long now = world.getGameTime();
        if (FreightPass.leaving(cart, worldPosition, now)) return;
        boolean same = cart.getUUID().equals(active);
        if (!same && active != null && lastSeen >= now - 1) return;
        boolean arrived = !same || lastSeen < now - 1;
        // A stationary cart does no permission lookups or inventory work between strokes.
        if (!arrived && now < nextWork && cart.getDeltaMovement().horizontalDistanceSqr() < 1.0e-8) {
            lastSeen = now;
            return;
        }
        if (platform(world) != null || !FreightPass.accepts(world, worldPosition, cart)) {
            active = null;
            return;
        }
        lastSeen = now;
        if (arrived) {
            active = cart.getUUID();
            previousCount = 0;
            quietSince = now;
            nextWork = now;
        }
        hold(cart);
        if (now < nextWork) return;

        int count = contents(cart);
        boolean drop = unloading();
        int transferred = 0;
        if (drop && count > 0) {
            transferred = move(new InvWrapper(cart), buffer, BATCH);
            count -= transferred;
        } else if (!drop && count < TARGET) {
            transferred = move(buffer, new InvWrapper(cart), Math.min(BATCH, TARGET - count));
            count += transferred;
        }
        if (count == 0 || count != previousCount || transferred > 0) quietSince = now;
        previousCount = count;
        boolean ready = drop ? count == 0 : count >= TARGET || count > 0 && now - quietSince >= TIMEOUT;
        if (ready && exit(world, cart) == null) {
            depart(world, cart);
        } else {
            // Slow blocked and empty ports, but always service a waiting partial cart on time.
            nextWork = now + (transferred > 0 || (!drop && count > 0 && !ready) ? 4 : 16);
        }
    }

    void describe(Player player, String reason, Object... args) {
        int stored = 0;
        for (int i = 0; i < SLOTS; i++) stored += buffer.getStackInSlot(i).getCount();
        var mode = Component.translatable("frontier.rail." + (unloading() ? "unload" : "load"))
            .withStyle(unloading() ? ChatFormatting.AQUA : ChatFormatting.GOLD);
        var face = Component.translatable("frontier.rail." + heading().getName());
        var detail = Component.translatable("frontier.rail." + reason, args);
        player.displayClientMessage(Component.translatable("frontier.rail.status", mode, face, stored, detail), true);
    }

    void inspect(ServerLevel world, Player player, boolean manual) {
        var track = worldPosition.above();
        var problem = platform(world);
        if (problem != null) { describe(player, problem); return; }
        if (!ClaimAccess.canEdit(player, track) || !world.isPositionEntityTicking(track)) {
            describe(player, "locked");
            return;
        }
        var carts = world.getEntitiesOfClass(MinecartChest.class, new AABB(track),
            cart -> cart.blockPosition().equals(track) && Rail.eligible(cart));
        if (carts.size() != 1) {
            problem = exit(world, null);
            describe(player, carts.isEmpty() ? (problem == null ? "idle" : problem) : "busy");
            return;
        }
        var cart = carts.getFirst();
        if (!FreightPass.registered(cart)) {
            if (manual) { describe(player, "unregistered"); return; }
            if (!cart.isEmpty()) { describe(player, "empty_first"); return; }
            if (!FreightPass.register(world, worldPosition, cart)) { describe(player, "locked"); return; }
            hold(cart);
            describe(player, "registered");
            return;
        }
        if (!FreightPass.accepts(world, worldPosition, cart)) { describe(player, "locked"); return; }
        if (FreightPass.leaving(cart, worldPosition, world.getGameTime())) {
            describe(player, "sent"); return;
        }
        problem = exit(world, cart);
        if (problem != null) { describe(player, problem); return; }
        if (manual) {
            depart(world, cart);
            describe(player, "sent");
        } else {
            int count = contents(cart);
            if (unloading()) describe(player, "receiving", count);
            else if (count == 0) describe(player, "waiting");
            else describe(player, "filling", count);
        }
    }

    void spill(ServerLevel server) {
        if (closing) return;
        closing = true;
        for (int slot = 0; slot < SLOTS; slot++) {
            var stack = buffer.extractItem(slot, Integer.MAX_VALUE, false);
            if (!stack.isEmpty()) Containers.dropItemStack(server,
                worldPosition.getX(), worldPosition.getY(), worldPosition.getZ(), stack);
        }
    }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.put("Cargo", buffer.serializeNBT(registries));
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        var cargo = tag.getCompound("Cargo");
        cargo.putInt("Size", SLOTS);
        buffer.deserializeNBT(registries, cargo);
    }
}
