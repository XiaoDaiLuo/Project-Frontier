package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.TransferAccess;
import dev.frontier.sky.ClientChunks;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.CompoundContainer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.DoubleBlockCombiner;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.items.IItemHandler;
import net.neoforged.neoforge.items.wrapper.InvWrapper;
import org.jetbrains.annotations.Nullable;

/** Vanilla per-half persistence, comparator, waterlogging and split drops.
 * A baked shell needs neither a chest renderer nor a client lid animation ticker. */
final class IndustrialCrate extends ChestBlock {
    IndustrialCrate() {
        super(Properties.of().strength(2.5f, 6).noOcclusion().sound(SoundType.COPPER)
            .pushReaction(PushReaction.BLOCK), () -> Industry.STORAGE.get());
    }

    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.MODEL; }
    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new Storage(pos, state); }
    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state,
            BlockEntityType<T> type) { return null; }

    @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        BlockState state = super.getStateForPlacement(ctx);
        if (state == null || state.getValue(TYPE) == ChestType.SINGLE) return state;
        BlockPos pos = ctx.getClickedPos(), partner = pos.relative(getConnectedDirection(state));
        if (!ClaimAccess.canEdit(ctx.getPlayer(), partner) || !ClaimAccess.canLink(ctx.getPlayer(), pos, partner))
            return state.setValue(TYPE, ChestType.SINGLE);
        return state;
    }

    @Override @Nullable protected MenuProvider getMenuProvider(BlockState state, Level level, BlockPos pos) {
        if (state.getValue(TYPE) == ChestType.SINGLE) return super.getMenuProvider(state, level, pos);
        if (!ClientChunks.loaded(level, pos.relative(getConnectedDirection(state)))) return null;
        // Use the same order and lid obstruction checks as the vanilla combined inventory.
        return combine(state, level, pos, false).apply(new DoubleBlockCombiner.Combiner<ChestBlockEntity, MenuProvider>() {
            @Override public MenuProvider acceptSingle(ChestBlockEntity single) { return null; }
            @Override public MenuProvider acceptNone() { return null; }
            @Override public MenuProvider acceptDouble(ChestBlockEntity a, ChestBlockEntity b) {
                if (!(a instanceof Storage first) || !(b instanceof Storage second)) return null;
                Component name = first.hasCustomName() ? first.getDisplayName() : second.hasCustomName()
                    ? second.getDisplayName() : Component.translatable("container.frontier.industrial_crate_double");
                var pair = new CompoundContainer(first, second) {
                    @Override public boolean stillValid(Player player) {
                        BlockPos x = first.getBlockPos(), y = second.getBlockPos();
                        return level instanceof ServerLevel world && player.level() == world
                            && !first.isRemoved() && !second.isRemoved()
                            && y.equals(ClaimAccess.chestHalf(x, first.getBlockState()))
                            && x.equals(ClaimAccess.chestHalf(y, second.getBlockState()))
                            && ClaimAccess.canEdit(player, x) && ClaimAccess.canEdit(player, y)
                            && ClaimAccess.sameClaim(world, x, y) && super.stillValid(player);
                    }
                };
                return new SimpleMenuProvider((id, inv, player) -> {
                    if (!pair.stillValid(player) || !first.canOpen(player) || !second.canOpen(player)) return null;
                    first.unpackLootTable(player);
                    second.unpackLootTable(player);
                    return new FreightMenu(id, inv, pair, pair::stillValid);
                }, name);
            }
        });
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos,
            Player player, BlockHitResult hit) {
        if (!ClaimAccess.canEdit(player,pos)) return InteractionResult.FAIL;
        if (level instanceof ServerLevel server && state.getValue(TYPE) != ChestType.SINGLE) {
            BlockPos other = pos.relative(getConnectedDirection(state));
            if (!ClaimAccess.canEdit(player, other) || !ClaimAccess.sameClaim(server, pos, other))
                return InteractionResult.FAIL;
        }
        return super.useWithoutItem(state, level, pos, player, hit);
    }

    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> lines, TooltipFlag flags) {
        lines.add(Component.translatable("tip.frontier.industrial_crate"));
        lines.add(Component.translatable("tip.frontier.crate_feeds"));
    }

    static final class Storage extends ChestBlockEntity {
        Storage(BlockPos pos, BlockState state) {
            super(Industry.STORAGE.get(), pos, state);
            // ChestBlockEntity allocates 27 slots in its field initializer, even for subclasses.
            setItems(NonNullList.withSize(getContainerSize(), ItemStack.EMPTY));
        }
        @Override public int getContainerSize() { return FreightInventory.PAGE; }
        @Override public boolean stillValid(Player player) {
            return super.stillValid(player) && ClaimAccess.canEdit(player,worldPosition);
        }
        @Override protected AbstractContainerMenu createMenu(int id, Inventory bag) {
            return ChestMenu.sixRows(id, bag, this);
        }
        @Override protected Component getDefaultName() { return Industry.CRATE.get().getName(); }

        @Nullable IItemHandler items(@Nullable Direction side) {
            BlockState state = getBlockState();
            if (level == null || !(state.getBlock() instanceof IndustrialCrate crate)) return null;
            BlockPos other = ClaimAccess.chestHalf(worldPosition, state);
            if (other != null && !ClientChunks.loaded(level, other)) return null;
            var inventory = ChestBlock.getContainer(crate, state, level, worldPosition, true);
            if (inventory == null || other != null && inventory.getContainerSize() != 2 * getContainerSize()) return null;
            IItemHandler handler = new InvWrapper(inventory);
            // A cached capability must respect later ownership changes on either half.
            if (other != null) {
                if (!(level.getBlockEntity(other) instanceof Storage mate)
                        || !worldPosition.equals(ClaimAccess.chestHalf(other, mate.getBlockState()))) return null;
                handler = TransferAccess.pairedItems(this, mate, handler);
            }
            return TransferAccess.items(this, side, handler);
        }
    }
}
