package dev.frontier.rail;

import dev.frontier.grid.ClaimAccess;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.RailBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.block.state.properties.RailShape;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;

public final class RailDockBlock extends Block implements EntityBlock {
    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    public static final BooleanProperty UNLOADING = BooleanProperty.create("unloading");
    private static final ResourceLocation WRENCH = ResourceLocation.fromNamespaceAndPath("frontier", "wrench");

    RailDockBlock() {
        super(Properties.of().strength(2.5f, 6f).sound(SoundType.COPPER).requiresCorrectToolForDrops()
            .pushReaction(PushReaction.BLOCK));
        registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH).setValue(UNLOADING, false));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, UNLOADING);
    }

    @Override public BlockState getStateForPlacement(BlockPlaceContext context) {
        return defaultBlockState().setValue(FACING, context.getHorizontalDirection());
    }

    @Override protected BlockState rotate(BlockState state, Rotation rotation) {
        return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
    }

    @Override protected BlockState mirror(BlockState state, Mirror mirror) {
        return rotate(state, mirror.getRotation(state.getValue(FACING)));
    }

    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new RailDockEntity(pos, state);
    }

    @Override protected void onRemove(BlockState old, Level world, BlockPos pos, BlockState next, boolean moving) {
        if (world instanceof ServerLevel server && !next.is(this)
                && world.getBlockEntity(pos) instanceof RailDockEntity dock) dock.spill(server);
        super.onRemove(old, world, pos, next, moving);
    }

    /** The ballast usually covers the face pointing out along the track. After
     * the line is built, let either exposed platform side reverse the train. */
    private static Direction wrenchHeading(Direction current, Direction selected, BlockState above) {
        if (!above.is(Blocks.RAIL)) return selected;
        RailShape shape = above.getValue(RailBlock.SHAPE);
        if (shape != RailShape.EAST_WEST && shape != RailShape.NORTH_SOUTH) return selected;
        Direction along = shape == RailShape.EAST_WEST ? Direction.EAST : Direction.SOUTH;
        if (current.getAxis() == along.getAxis()) return current.getOpposite();
        return selected.getAxis() == along.getAxis() ? selected : along;
    }

    @Override protected ItemInteractionResult useItemOn(ItemStack held, BlockState state, Level world,
            BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        if (!WRENCH.equals(BuiltInRegistries.ITEM.getKey(held.getItem())))
            return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        if (world instanceof ServerLevel server && world.getBlockEntity(pos) instanceof RailDockEntity dock
                && ClaimAccess.canEdit(player, pos)) {
            if (player.isShiftKeyDown()) {
                dock.inspect(server, player, true);
            } else if (hit.getDirection().getAxis().isHorizontal()) {
                Direction dir = wrenchHeading(state.getValue(FACING), hit.getDirection(), world.getBlockState(pos.above()));
                world.setBlock(pos, state.setValue(FACING, dir), Block.UPDATE_ALL);
                dock.describe(player, "turned");
            } else {
                dock.describe(player, "side");
            }
        }
        return ItemInteractionResult.sidedSuccess(world.isClientSide);
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level world,
            BlockPos pos, Player player, BlockHitResult hit) {
        if (!player.getMainHandItem().isEmpty()) return InteractionResult.PASS;
        if (world instanceof ServerLevel server && world.getBlockEntity(pos) instanceof RailDockEntity dock
                && ClaimAccess.canEdit(player, pos)) {
            if (player.isShiftKeyDown()) {
                world.setBlock(pos, state.cycle(UNLOADING), Block.UPDATE_ALL);
                dock.describe(player, "changed");
            } else {
                dock.inspect(server, player, false);
            }
        }
        return InteractionResult.sidedSuccess(world.isClientSide);
    }

    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> lines, TooltipFlag flag) {
        for (int i = 1; i <= 5; i++) {
            lines.add(Component.translatable("frontier.rail.tip." + i)
                .withStyle(i == 1 ? ChatFormatting.GOLD : i == 2 ? ChatFormatting.AQUA : ChatFormatting.GRAY));
        }
    }
}
