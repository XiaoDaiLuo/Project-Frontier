package dev.frontier.industry;

import dev.frontier.sky.ClientChunks;
import java.util.function.Function;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.loot.LootParams;

/** Baked belt joints are relative to the output, independent of tier. The flow engine
 * remains the authority for routing. No per-frame mesh, neighbour ticker or chunk ticket. */
final class BeltBlock extends LineBlock {
    static final BooleanProperty LEFT = BooleanProperty.create("in_left");
    static final BooleanProperty RIGHT = BooleanProperty.create("in_right");
    static final BooleanProperty BACK = BooleanProperty.create("in_back");
    static final BooleanProperty FRONT = BooleanProperty.create("out_front");

    BeltBlock(String key) {
        super(key);
        registerDefaultState(defaultBlockState().setValue(LEFT,false).setValue(RIGHT,false)
            .setValue(BACK,false).setValue(FRONT,false).setValue(BeltSlope.SLOPE,BeltSlope.Grade.FLAT));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder) {
        super.createBlockStateDefinition(builder);
        builder.add(LEFT, RIGHT, BACK, FRONT, BeltSlope.SLOPE);
    }

    @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        var state=super.getStateForPlacement(ctx);
        Direction face=ctx.getClickedFace();
        if (face.getAxis().isHorizontal() && MillControls.belt(ctx.getPlayer())==null) {
            var support=ctx.getClickedPos().relative(face.getOpposite());
            if (BeltSlope.loaded(ctx.getLevel(),support)) {
                var other=ctx.getLevel().getBlockState(support);
                if (BeltSlope.port(other,face,true)) state=state.setValue(FACE,face);
                else if (BeltSlope.port(other,face,false)) state=state.setValue(FACE,face.getOpposite());
            }
        }
        return connected(state,ctx.getLevel(),ctx.getClickedPos());
    }

    @Override public boolean onDestroyedByPlayer(BlockState state,Level world,BlockPos pos,Player player,boolean harvest,FluidState fluid) {
        if (world.isClientSide || BeltSlope.rise(state)==0)
            return super.onDestroyedByPlayer(state,world,pos,player,harvest,fluid);
        return SlopeRecovery.remove(world,pos,state,player,harvest);
    }

    @Override protected java.util.List<ItemStack> getDrops(BlockState state,LootParams.Builder params) {
        return BeltSlope.rise(state)==0 ? super.getDrops(state,params) : java.util.List.of();
    }

    @Override protected void onExplosionHit(BlockState s,Level w,BlockPos p,net.minecraft.world.level.Explosion e,
            java.util.function.BiConsumer<ItemStack,BlockPos> drops) {
        if (BeltSlope.rise(s)!=0 && SlopeRecovery.occupied(w,p)) return;
        super.onExplosionHit(s,w,p,e,drops);
    }

    @Override protected void onRemove(BlockState s,Level w,BlockPos p,BlockState to,boolean moving) {
        if (BeltSlope.rise(s)!=0 && (!to.is(this) || BeltSlope.rise(to)==0)
                && !w.isClientSide && !w.restoringBlockSnapshots && BeltSlope.paired(s,w.getBlockState(p.above())))
            w.removeBlock(p.above(),false);
        super.onRemove(s,w,p,to,moving);
    }

    @Override protected BlockState mirror(BlockState state, Mirror mirror) {
        if (mirror == Mirror.NONE) return state;
        return super.mirror(state, mirror).setValue(LEFT,state.getValue(RIGHT)).setValue(RIGHT,state.getValue(LEFT));
    }

    // Look only at real outlets. Parallel belts touching each other must not sprout branches.
    static boolean feeds(BlockState state, Direction into) {
        if (BeltSlope.rise(state)!=0) return BeltSlope.port(state,into,true);
        if (!(state.getBlock() instanceof LineBlock link) || link.wet) return false;
        Direction facing = state.getValue(FACE);
        Direction right = facing.getAxis().isHorizontal() ? facing.getClockWise() : Direction.EAST;
        return facing == into || link.key.equals("splitter") && into.getAxis() == right.getAxis()
            || link.key.equals("sorter") && into == right;
    }

    static boolean receives(BlockState state, Direction flow) {
        if (BeltSlope.rise(state)!=0) return BeltSlope.port(state,flow.getOpposite(),false);
        if (!(state.getBlock() instanceof LineBlock link) || link.wet) return false;
        Direction facing = state.getValue(FACE);
        if (facing == flow.getOpposite()) return false;
        Direction right = facing.getAxis().isHorizontal() ? facing.getClockWise() : Direction.EAST;
        if (link.meter) return facing == flow;
        if (link.key.equals("splitter")) return flow.getAxis() != right.getAxis();
        return !link.key.equals("sorter") || flow.getOpposite() != right;
    }

    static BlockState joints(BlockState state, Function<Direction,BlockState> at) {
        Direction out = state.getValue(FACE);
        if (out.getAxis().isVertical() || BeltSlope.rise(state)!=0) return state.setValue(LEFT,false).setValue(RIGHT,false)
            .setValue(BACK,false).setValue(FRONT,false);
        Direction left = out.getCounterClockWise(), right = out.getClockWise();
        return state.setValue(LEFT,feeds(at.apply(left),right))
            .setValue(RIGHT,feeds(at.apply(right),left))
            .setValue(BACK,feeds(at.apply(out.getOpposite()),out))
            .setValue(FRONT,receives(at.apply(out),out));
    }

    private static BlockState connected(BlockState state, Level world, BlockPos pos) {
        return joints(state, side -> {
            BlockPos neighbor = pos.relative(side);
            if (ClientChunks.loaded(world, neighbor)) return world.getBlockState(neighbor);
            // Preserve a baked connection until both chunks can be inspected again.
            Direction out = state.getValue(FACE);
            boolean known = state.getValue(side == out ? FRONT : side == out.getOpposite() ? BACK
                : side == out.getClockWise() ? RIGHT : LEFT);
            return known ? state.setValue(FACE, side == out ? out : side.getOpposite()) : Blocks.AIR.defaultBlockState();
        });
    }

    static void refresh(ServerLevel world, BlockPos pos, BlockState state) {
        if (!(state.getBlock() instanceof BeltBlock)) return;
        BlockState updated = connected(state, world, pos);
        // The transport operation waking this block must not cascade down an entire line.
        if (updated != state) world.setBlock(pos,updated,Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
    }

    static void wakeAcrossBorder(ServerLevel world, BlockPos pos) {
        if ((pos.getX() & 15) != 0 && (pos.getX() & 15) != 15 &&
            (pos.getZ() & 15) != 0 && (pos.getZ() & 15) != 15) return;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos q = pos.relative(d);
            if (((pos.getX() ^ q.getX()) | (pos.getZ() ^ q.getZ())) >> 4 == 0) continue;
            var chunk = world.getChunkSource().getChunkNow(q.getX() >> 4, q.getZ() >> 4);
            if (chunk == null) continue;
            var base=BeltSlope.root(q,chunk.getBlockState(q));
            if (chunk.getBlockEntity(base) instanceof LineEntity line && line.kind.basic) line.changedNeighbours();
        }
    }
}
