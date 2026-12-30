package dev.frontier.grid;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Both pole types have one network node. All column interactions resolve to its base. */
class PylonColumn extends Block {
    static final class Wood extends PylonColumn {
        private static final IntegerProperty SEGMENT = IntegerProperty.create("section", 1, 2);
        @Override IntegerProperty part() { return SEGMENT; }
        @Override Grid.Kind kind() { return Grid.Kind.POLE; }
    }
    IntegerProperty part() { return PART; }
    Grid.Kind kind() { return Grid.Kind.TOWER; }
    static final IntegerProperty PART = IntegerProperty.create("section", 1, 3);
    private static final VoxelShape FRAME = box(3, 0, 3, 13, 16, 13);
    private static final VoxelShape ARM = box(0, 0, 4, 16, 16, 12);
    private static final VoxelShape ARM_EW = box(4, 0, 0, 12, 16, 16);

    PylonColumn() {
        super(Properties.of().mapColor(MapColor.METAL).strength(1.4f, 6).noLootTable().noOcclusion()
            .sound(SoundType.METAL).requiresCorrectToolForDrops().pushReaction(PushReaction.BLOCK));
    }

    BlockState at(int section, Direction facing) {
        return defaultBlockState().setValue(part(), section)
            .setValue(BlockStateProperties.HORIZONTAL_FACING, facing.getAxis().isVertical() ? Direction.NORTH : facing);
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(part(), BlockStateProperties.HORIZONTAL_FACING);
    }

    @Override public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (state.getValue(part()) < kind().height() - 1) return kind() == Grid.Kind.POLE ? box(5, 0, 5, 11, 16, 11) : FRAME;
        return state.getValue(BlockStateProperties.HORIZONTAL_FACING).getAxis() == Direction.Axis.X ? ARM_EW : ARM;
    }

    static BlockPos root(BlockPos pos, BlockState state) {
        return state.getBlock() instanceof PylonColumn column ? pos.below(state.getValue(column.part())) : pos;
    }

    @Override protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level,
            BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        return stack.is(Grid.SPOOL.get()) ? ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION
            : ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        return GridEntity.interact(level, root(pos, state), player);
    }

    @Override public ItemStack getCloneItemStack(LevelReader level, BlockPos pos, BlockState state) {
        return new ItemStack(kind().block());
    }

    @Override public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState state, Player player) {
        BlockPos base = root(pos, state);
        if (!level.isClientSide) {
            BlockState foundation = level.getBlockState(base);
            if (foundation.is(kind().block()) && (player.isCreative() || !foundation.canHarvestBlock(level, base, player))) {
                level.removeBlock(base, false);
            }
        }
        return super.playerWillDestroy(level, pos, state, player);
    }

    @Override protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState next, boolean moved) {
        if (state.is(next.getBlock()) && state != next && level instanceof ServerLevel server
                && !level.restoringBlockSnapshots && Wiring.registered(server, root(pos, state)))
            Wiring.get(server).network.altered(root(pos, state));
        if (!state.is(next.getBlock()) && !level.isClientSide && !level.restoringBlockSnapshots) {
            BlockPos base = root(pos, state);
            if (level.getBlockState(base).is(kind().block())) level.destroyBlock(base, true);
        }
        super.onRemove(state, level, pos, next, moved);
    }
}
