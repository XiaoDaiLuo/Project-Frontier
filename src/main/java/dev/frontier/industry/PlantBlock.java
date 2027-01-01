package dev.frontier.industry;

import dev.frontier.core.IndustryLedger;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerPlayer;
import dev.frontier.tech.Technology;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;

public final class PlantBlock extends Block implements EntityBlock {
    static final DirectionProperty FACE=BlockStateProperties.HORIZONTAL_FACING;
    static final BooleanProperty LIT=BlockStateProperties.LIT;
    public final String key;

    PlantBlock(String key){
        super(Properties.of().strength(3.0f,8.0f).requiresCorrectToolForDrops().noOcclusion().sound(SoundType.METAL)
            .lightLevel(s->s.getValue(LIT)?7:0).pushReaction(PushReaction.BLOCK));
        this.key=key;
        registerDefaultState(defaultBlockState().setValue(FACE,Direction.NORTH).setValue(LIT,false).setValue(Mill.ASSEMBLED,false).setValue(Mill.MIRRORED,false));
    }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b){b.add(FACE,LIT,Mill.ASSEMBLED,Mill.MIRRORED);}
    @Override public BlockState getStateForPlacement(BlockPlaceContext c){return defaultBlockState().setValue(FACE,c.getHorizontalDirection().getOpposite());}
    @Override protected BlockState rotate(BlockState s,Rotation r){return s.setValue(FACE,r.rotate(s.getValue(FACE)));}
    @Override protected BlockState mirror(BlockState s,Mirror m){return Mill.formed(s)?Mill.mirror(s,m):rotate(s,m.getRotation(s.getValue(FACE)));}
    @Override protected net.minecraft.world.phys.shapes.VoxelShape getShape(BlockState s,net.minecraft.world.level.BlockGetter w,BlockPos p,net.minecraft.world.phys.shapes.CollisionContext c){
        return Mill.formed(s)?Mill.shape(s):super.getShape(s,w,p,c);
    }
    @Override public BlockEntity newBlockEntity(BlockPos p, BlockState s){return new PlantEntity(p,s);}
    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> t){
        return level.isClientSide||t!=Industry.PLANT.get()?null:(w,p,s,b)->((PlantEntity)b).tick();
    }
    @Override protected ItemInteractionResult useItemOn(ItemStack held,BlockState s,Level w,BlockPos p,Player player,InteractionHand hand,BlockHitResult hit){
        if(w.getBlockEntity(p) instanceof PlantEntity be&&Mill.permits(player,p,s)){
            if(player instanceof ServerPlayer sp && (held.is(Industry.item("process_card"))||held.is(Items.WATER_BUCKET))
                    &&!be.binding().contact(sp)){
                sp.displayClientMessage(Technology.reason("binding"),true);
                return ItemInteractionResult.FAIL;
            }
            if(held.is(Industry.item("process_card"))){
                if(!w.isClientSide)be.card(player,held);
                return ItemInteractionResult.sidedSuccess(w.isClientSide);
            }
            if(held.is(Items.WATER_BUCKET)){
                if(!w.isClientSide)be.bucket(player,hand);
                return ItemInteractionResult.sidedSuccess(w.isClientSide);
            }
        }
        return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }
    @Override protected InteractionResult useWithoutItem(BlockState s, Level w, BlockPos p,Player player,BlockHitResult hit){
        if(player instanceof ServerPlayer sp && w.getBlockEntity(p) instanceof PlantEntity be&&Mill.canInspect(sp,p,s)){
            if(!be.binding().contact(sp)&&!IndustryLedger.maintenance(sp,p)){
                sp.displayClientMessage(Technology.reason("binding"),true);
                return InteractionResult.FAIL;
            }
            String problem=be.problem();
            if(!problem.isEmpty())sp.displayClientMessage(Technology.reason(problem),true);
            sp.openMenu(be,buf->{buf.writeBlockPos(p);buf.writeUtf(be.key,32);});
        }
        return InteractionResult.sidedSuccess(w.isClientSide);
    }
    @Override protected void onRemove(BlockState s, Level w, BlockPos p,BlockState next,boolean moving){
        Mill.disassemble(s,w,p,next);
        if(!s.is(next.getBlock()) && !w.restoringBlockSnapshots && !w.isClientSide && w.getBlockEntity(p) instanceof PlantEntity be) be.spill();
        super.onRemove(s,w,p,next,moving);
    }
    @Override protected boolean hasAnalogOutputSignal(BlockState state){return true;}
    @Override protected int getAnalogOutputSignal(BlockState state,Level world,BlockPos pos){
        return world.getBlockEntity(pos) instanceof PlantEntity plant ? plant.signal() : 0;
    }
}
