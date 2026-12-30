package dev.frontier.field;

import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** A diagonal truss for ramps, cantilevers and bridge ends. */
final class BraceBlock extends RampBlock {
    private static final Map<Direction, VoxelShape> RIBS = new EnumMap<>(Direction.class);
    static {
        for (Direction d : Direction.Plane.HORIZONTAL) {
            VoxelShape shape=Shapes.empty();
            for (int i=0; i<8; ++i) {
                int start=2*i;
                shape=Shapes.or(shape,rotatedBox(d,4,Math.max(0,12-start),start,12,Math.min(16,18-start),start+2));
            }
            RIBS.put(d, shape.optimize());
        }
    }
    BraceBlock(Properties props) { super(props); }
    @Override protected VoxelShape getShape(BlockState s, BlockGetter g, BlockPos pos, CollisionContext ctx) {
        return RIBS.get(s.getValue(FACING));
    }
}
