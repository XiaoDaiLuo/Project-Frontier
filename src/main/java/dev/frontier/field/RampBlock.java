package dev.frontier.field;

import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

class RampBlock extends Block {
    static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    private static final Map<Direction,VoxelShape> SHAPES = new EnumMap<>(Direction.class);
    static {
        for (Direction dir : Direction.Plane.HORIZONTAL) {
            VoxelShape shape = Shapes.empty();
            for (int i = 0; i < 4; ++i) {
                int h = (i + 1) * 4;
                VoxelShape step = switch (dir) {
                    case NORTH -> box(0, i * 4, 0, 16, h, 16 - i * 4);
                    case SOUTH -> box(0, i * 4, i * 4, 16, h, 16);
                    case EAST -> box(i * 4, i * 4, 0, 16, h, 16);
                    case WEST -> box(0, i * 4, 0, 16 - i * 4, h, 16);
                    default -> throw new IllegalArgumentException();
                };
                shape = Shapes.or(shape, step);
            }
            SHAPES.put(dir, shape);
        }
    }
    RampBlock(Properties props) { super(props); registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH)); }

    /** Coordinates in the north-facing model, rotated around its vertical centre. */
    static VoxelShape rotatedBox(Direction d, double x, double y, double z, double a, double b, double c) {
        return switch (d) {
            case NORTH -> box(x,y,z,a,b,c);
            case EAST -> box(16-c,y,x,16-z,b,a);
            case SOUTH -> box(16-a,y,16-c,16-x,b,16-z);
            case WEST -> box(z,y,16-a,c,b,16-x);
            default -> throw new IllegalArgumentException();
        };
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> b) { b.add(FACING); }
    @Override public BlockState getStateForPlacement(BlockPlaceContext c) { return defaultBlockState().setValue(FACING, c.getHorizontalDirection()); }
    @Override protected BlockState rotate(BlockState s, Rotation r) { return s.setValue(FACING, r.rotate(s.getValue(FACING))); }
    @Override protected BlockState mirror(BlockState s, Mirror m) { return s.setValue(FACING, m.mirror(s.getValue(FACING))); }
    @Override protected VoxelShape getShape(BlockState s, BlockGetter b, BlockPos pos, CollisionContext c) { return SHAPES.get(s.getValue(FACING)); }
}
