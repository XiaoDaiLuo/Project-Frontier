package dev.frontier.field;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Rails are a proper upper half. It occupies space, costs nothing extra and cannot drop twice. */
final class GuardedRampBlock extends RampBlock {
    static final EnumProperty<DoubleBlockHalf> HALF = BlockStateProperties.DOUBLE_BLOCK_HALF;
    private static final Map<Direction,VoxelShape> LOW = new EnumMap<>(Direction.class);
    private static final Map<Direction,VoxelShape> HIGH = new EnumMap<>(Direction.class);
    static {
        for (Direction facing : Direction.Plane.HORIZONTAL) {
            VoxelShape bottom=Shapes.empty(), top=Shapes.empty();
            for (int i = 0; i < 4; ++i) {
                int back = 4 * i, height = 16 - back;
                bottom = Shapes.or(bottom, rotatedBox(facing,0,0,back,16,height,back+4));
                for (int side : new int[]{0,14}) {
                    bottom = Shapes.or(bottom, rotatedBox(facing,side,0,back,side+2,16,back+4));
                    if (height + 12 > 16) top = Shapes.or(top,
                        rotatedBox(facing,side,0,back,side+2,height-4,back+4));
                }
            }
            LOW.put(facing,bottom.optimize());
            HIGH.put(facing,top.optimize());
        }
    }

    GuardedRampBlock(Properties props) {
        super(props);
        registerDefaultState(defaultBlockState().setValue(HALF, DoubleBlockHalf.LOWER));
    }

    static boolean upper(BlockState s) {
        return s.getBlock() instanceof GuardedRampBlock && s.getValue(HALF) == DoubleBlockHalf.UPPER;
    }

    static boolean clearance(Level level, BlockPos p, BlockState state, Player player) {
        if (p.getY() >= level.getMaxBuildHeight() - 1 || !level.getBlockState(p.above()).isAir()) return false;
        return level.isUnobstructed(state.setValue(HALF, DoubleBlockHalf.UPPER), p.above(),
            player == null ? CollisionContext.empty() : CollisionContext.of(player));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> b) { b.add(FACING, HALF); }
    @Override protected VoxelShape getShape(BlockState s, BlockGetter b, BlockPos p, CollisionContext c) {
        return (upper(s) ? HIGH : LOW).get(s.getValue(FACING));
    }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext c) {
        BlockState state = super.getStateForPlacement(c);
        var override = c.getItemInHand().get(net.minecraft.core.component.DataComponents.BLOCK_STATE);
        if (override != null) state = override.apply(state).setValue(HALF, DoubleBlockHalf.LOWER);
        return clearance(c.getLevel(),c.getClickedPos(),state,c.getPlayer()) ? state : null;
    }

    @Override
    public void setPlacedBy(Level level, BlockPos pos, BlockState s, LivingEntity placer, ItemStack stack) {
        if (!upper(s)) level.setBlock(pos.above(), s.setValue(HALF, DoubleBlockHalf.UPPER), Block.UPDATE_ALL);
    }

    @Override
    protected BlockState updateShape(BlockState s, Direction dir, BlockState other, LevelAccessor world, BlockPos p, BlockPos q) {
        if (dir == (upper(s) ? Direction.DOWN : Direction.UP)) {
            return other.is(this) && upper(s) != upper(other) ? s.setValue(FACING,other.getValue(FACING)) : Blocks.AIR.defaultBlockState();
        }
        return super.updateShape(s,dir,other,world,p,q);
    }

    @Override
    public BlockState playerWillDestroy(Level level, BlockPos pos, BlockState s, Player player) {
        if (!level.isClientSide && player.isCreative() && upper(s) && level.getBlockState(pos.below()).is(this)) {
            level.setBlock(pos.below(),Blocks.AIR.defaultBlockState(),Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS);
        }
        return super.playerWillDestroy(level,pos,s,player);
    }

    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tips, TooltipFlag flags) {
        tips.add(Field.text("build.guarded").copy().withStyle(ChatFormatting.GRAY));
    }
}
