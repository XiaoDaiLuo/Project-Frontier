package dev.frontier.research;

import dev.frontier.grid.ClaimAccess;
import net.minecraft.core.*;
import net.minecraft.server.level.*;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;

public final class TrialBlock extends Block implements EntityBlock {
    public static final DirectionProperty FACE=BlockStateProperties.HORIZONTAL_FACING;
    public static final BooleanProperty LIT=BlockStateProperties.LIT;
    TrialBlock(){
        super(Properties.of().strength(2.5F,1200F).sound(SoundType.COPPER).pushReaction(PushReaction.BLOCK)
                .noOcclusion().lightLevel(s->s.getValue(LIT)?6:0));
        registerDefaultState(defaultBlockState().setValue(FACE,Direction.SOUTH).setValue(LIT,false));
    }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b){b.add(FACE,LIT);}
    @Override public BlockState getStateForPlacement(BlockPlaceContext c){
        if(c.getLevel() instanceof ServerLevel && !ClaimAccess.canEdit(c.getPlayer(),c.getClickedPos()))return null;
        return defaultBlockState().setValue(FACE,c.getHorizontalDirection().getOpposite());
    }
    @Override protected BlockState rotate(BlockState s,Rotation r){return s.setValue(FACE,r.rotate(s.getValue(FACE)));}
    @Override protected BlockState mirror(BlockState s,Mirror r){return rotate(s,r.getRotation(s.getValue(FACE)));}
    @Override public BlockEntity newBlockEntity(BlockPos p,BlockState s){return new TrialBench(p,s);}
    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level,BlockState state,BlockEntityType<T> type){
        if(level.isClientSide||type!=Research.TYPE.get())return null;
        return (l,p,s,b)->((TrialBench)b).tick((ServerLevel)l);
    }
    @Override protected InteractionResult useWithoutItem(BlockState s,Level l,BlockPos pos,Player p,BlockHitResult hit){
        if(p instanceof ServerPlayer sp && l.getBlockEntity(pos) instanceof TrialBench b) b.open(sp);
        return InteractionResult.sidedSuccess(l.isClientSide);
    }
}
