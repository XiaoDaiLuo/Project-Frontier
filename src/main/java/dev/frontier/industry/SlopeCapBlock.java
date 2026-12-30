package dev.frontier.industry;

import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;

/** High-end footprint. The entire visible model is baked on the low cell. */
final class SlopeCapBlock extends Block {
    static final DirectionProperty FACE=BlockStateProperties.HORIZONTAL_FACING;
    SlopeCapBlock() {
        super(Properties.of().strength(1.4f,5f).sound(SoundType.COPPER).noOcclusion().noLootTable().pushReaction(PushReaction.BLOCK));
        registerDefaultState(defaultBlockState().setValue(FACE,Direction.NORTH).setValue(BeltSlope.SLOPE,BeltSlope.Grade.UP));
    }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder) {
        builder.add(FACE,BeltSlope.SLOPE);
    }
    @Override protected RenderShape getRenderShape(BlockState state) { return RenderShape.INVISIBLE; }
    @Override protected VoxelShape getShape(BlockState s,BlockGetter w,BlockPos p,CollisionContext ctx) { return BeltSlope.shape(s); }
    @Override protected BlockState rotate(BlockState s,Rotation r) { return s.setValue(FACE,r.rotate(s.getValue(FACE))); }
    @Override protected BlockState mirror(BlockState s,Mirror m) { return rotate(s,m.getRotation(s.getValue(FACE))); }
    @Override public ItemStack getCloneItemStack(BlockState s,net.minecraft.world.phys.HitResult target,LevelReader level,BlockPos pos,Player player) {
        var lower=level.getBlockState(pos.below());
        return BeltSlope.paired(lower,s) ? new ItemStack(lower.getBlock()) : ItemStack.EMPTY;
    }
    @Override protected void onPlace(BlockState s,Level level,BlockPos pos,BlockState old,boolean moving) {
        super.onPlace(s,level,pos,old,moving);
        if (!level.isClientSide) level.invalidateCapabilities(pos);
    }
    @Override protected void neighborChanged(BlockState state,Level w,BlockPos pos,Block b,BlockPos from,boolean moving) {
        if (!w.isClientSide) {
            var line=BeltSlope.owner(w,pos,state);
            if (line!=null) line.changedNeighbours();
        }
    }
    @Override protected void onRemove(BlockState s,Level w,BlockPos pos,BlockState to,boolean moving) {
        if (!w.isClientSide && !w.restoringBlockSnapshots) {
            w.invalidateCapabilities(pos);
            if (!to.is(this) && BeltSlope.paired(w.getBlockState(pos.below()),s)) w.removeBlock(pos.below(),false);
        }
        super.onRemove(s,w,pos,to,moving);
    }
    @Override public boolean onDestroyedByPlayer(BlockState s,Level w,BlockPos pos,Player p,boolean harvest,FluidState fluid) {
        if (w.isClientSide || !BeltSlope.paired(w.getBlockState(pos.below()),s))
            return super.onDestroyedByPlayer(s,w,pos,p,harvest,fluid);
        return SlopeRecovery.remove(w,pos,s,p,harvest);
    }
    @Override protected void onExplosionHit(BlockState s,Level w,BlockPos p,Explosion e,BiConsumer<ItemStack,BlockPos> drops) {
        if (!SlopeRecovery.occupied(w,p.below())) super.onExplosionHit(s,w,p,e,drops);
    }
    @Override protected ItemInteractionResult useItemOn(ItemStack stack,BlockState s,Level w,BlockPos pos,Player p,InteractionHand hand,BlockHitResult hit) {
        var base=pos.below();
        var lower=w.getBlockState(base);
        return BeltSlope.paired(lower,s) ? ((BeltBlock)lower.getBlock()).useItemOn(stack,lower,w,base,p,hand,hit)
            : ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }
    @Override protected InteractionResult useWithoutItem(BlockState s,Level w,BlockPos pos,Player p,BlockHitResult hit) {
        var base=pos.below();
        var lower=w.getBlockState(base);
        return BeltSlope.paired(lower,s) ? ((BeltBlock)lower.getBlock()).useWithoutItem(lower,w,base,p,hit) : InteractionResult.PASS;
    }
}
