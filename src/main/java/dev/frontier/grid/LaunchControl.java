package dev.frontier.grid;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;

public final class LaunchControl extends Block implements EntityBlock {
    LaunchControl() {
        super(Properties.of().mapColor(MapColor.COLOR_CYAN).strength(4f, 16f).sound(SoundType.METAL)
            .pushReaction(PushReaction.BLOCK).requiresCorrectToolForDrops().noOcclusion()
            .lightLevel(state -> state.getValue(GridBlock.ACTIVE) ? 12 : 3));
        registerDefaultState(stateDefinition.any().setValue(GridBlock.ACTIVE, false));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(GridBlock.ACTIVE);
    }

    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new LaunchPad(pos, state); }

    @Override public void setPlacedBy(Level world, BlockPos pos, BlockState state, LivingEntity owner, ItemStack item) {
        if (world.getBlockEntity(pos) instanceof LaunchPad pad) pad.restore(item);
    }

    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level world, BlockState state, BlockEntityType<T> type) {
        if (world.isClientSide) return (level, pos, block, entity) -> LaunchFx.tick((LaunchPad)entity);
        return (level, pos, block, entity) -> ((LaunchPad)entity).serverTick((ServerLevel)level);
    }

    @Override protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level,
            BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        if (!LaunchPad.ark(stack)) return stack.isEmpty() ? ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION
            : ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        if (level.getBlockEntity(pos) instanceof LaunchPad pad) {
            if (player instanceof ServerPlayer owner) pad.request(owner, hand);
            else if (level.isClientSide) pad.preview(true);
        }
        return ItemInteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (level.getBlockEntity(pos) instanceof LaunchPad pad) {
            if (player instanceof ServerPlayer owner) {
                if (LaunchPad.ark(owner.getOffhandItem()) && !owner.isShiftKeyDown()) pad.request(owner, InteractionHand.OFF_HAND);
                else pad.inspect(owner);
            }
            else if (level.isClientSide) pad.preview(!player.isShiftKeyDown());
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override protected boolean hasAnalogOutputSignal(BlockState state) { return true; }
    @Override protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof LaunchPad pad ? pad.signal() : 0;
    }

    @Override protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState next, boolean moved) {
        if (!state.is(next.getBlock()) && level instanceof ServerLevel server
            && level.getBlockEntity(pos) instanceof LaunchPad pad) pad.cancel(server, "removed");
        super.onRemove(state, level, pos, next, moved);
    }

    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tooltip, TooltipFlag flags) {
        tooltip.add(LaunchPlan.say("tip").withStyle(ChatFormatting.AQUA));
        tooltip.add(LaunchPlan.say("tip2").withStyle(ChatFormatting.GRAY));
        tooltip.add(LaunchPlan.say("tip3").withStyle(ChatFormatting.GRAY));
        int charge = PowerUnit.itemCharge(stack);
        if (charge > 0) tooltip.add(Component.translatable("grid.frontier.stored", charge).withStyle(ChatFormatting.GREEN));
    }
}
