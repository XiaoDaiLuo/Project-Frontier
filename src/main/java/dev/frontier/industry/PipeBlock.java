package dev.frontier.industry;

import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.phys.shapes.*;

/**
 * Pipe elbows and side entries are baked, not a block entity render pass.
 * Only recalculate the six connection flags on placement, load or neighbour change.
 */
final class PipeBlock extends LineBlock {
    private static final Direction[] SIDES=Direction.values();
    private static final BooleanProperty[] PORT={BlockStateProperties.DOWN,BlockStateProperties.UP,BlockStateProperties.NORTH,
        BlockStateProperties.SOUTH,BlockStateProperties.WEST,BlockStateProperties.EAST};
    private static final VoxelShape[] SHAPES=new VoxelShape[64];
    static{
        VoxelShape core=box(4,4,4,12,12,12);
        VoxelShape[] arms={box(4,0,4,12,4,12),box(4,12,4,12,16,12),box(4,4,0,12,12,4),
            box(4,4,12,12,12,16),box(0,4,4,4,12,12),box(12,4,4,16,12,12)};
        for(int mask=0;mask<64;mask++){
            var shape=core;
            for(int i=0;i<6;i++)if((mask&(1<<i))!=0)shape=Shapes.or(shape,arms[i]);
            SHAPES[mask]=shape.optimize();
        }
    }
    PipeBlock(){
        super("pipe");
        var s=defaultBlockState();
        for(var flag:PORT)s=s.setValue(flag,false);
        registerDefaultState(s);
    }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b){
        super.createBlockStateDefinition(b);b.add(PORT);
    }
    @Override public BlockState getStateForPlacement(BlockPlaceContext c){
        return connected(super.getStateForPlacement(c),c.getLevel(),c.getClickedPos());
    }
    private static BlockState connected(BlockState state,Level w,BlockPos p){
        Direction end=state.getValue(FACE);
        for(Direction side:SIDES){
            BlockPos at=p.relative(side);
            boolean input=false;
            if(side!=end&&w.hasChunkAt(at)){
                var src=w.getBlockState(at);
                if(src.getBlock() instanceof LineBlock link&&link.wet){
                    Direction aim=src.getValue(FACE);
                    input=aim==side.getOpposite()||link.manifold&&side.getAxis()==
                        (aim.getAxis().isHorizontal()?aim.getClockWise().getAxis():Direction.Axis.X);
                }else if(side==end.getOpposite() && Mill.formed(src)){
                    var port=Mill.port(at,src);
                    input=port!=null && port.face()==end && port.role().equals("fluid_out");
                }else if(side==end.getOpposite()&&src.hasBlockEntity())input=true;
            }
            state=state.setValue(PORT[side.ordinal()],input);
        }
        return state;
    }
    static void refresh(ServerLevel w,BlockPos p,BlockState state){
        var shape=connected(state,w,p);
        if(shape!=state)w.setBlock(p,shape,Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE);
    }
    @Override protected VoxelShape getShape(BlockState state,BlockGetter w,BlockPos p,CollisionContext ctx){
        int mask=0;
        for(int i=0;i<6;i++)if(state.getValue(PORT[i]))mask|=1<<i;
        Direction out=state.getValue(FACE);
        if(mask==0)mask=1<<out.getOpposite().ordinal();
        return SHAPES[mask|(1<<out.ordinal())];
    }
}
