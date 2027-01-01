package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import net.minecraft.core.*;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.*;

public class LineBlock extends Block implements EntityBlock {
    public static final DirectionProperty FACE=BlockStateProperties.FACING;
    public final String key;
    final boolean wet,depot,tank,pump,basic,meter,manifold;
    final int speed, batch;
    private static final VoxelShape FLAT=box(0,0,0,16,7,16), FULL=box(.5,0,.5,15.5,16,15.5),
        VERTICAL=box(1,0,1,15,16,15);
    LineBlock(String name){
        super(Properties.of().strength(1.4f,5f).sound(SoundType.COPPER).noOcclusion().pushReaction(PushReaction.BLOCK));
        key=name;depot=name.equals("depot");tank=name.equals("tank");pump=name.equals("pump");
        meter=name.equals("meter");manifold=name.equals("manifold");
        wet=pump||tank||manifold||name.equals("pipe");basic=name.endsWith("belt");
        speed=switch(key){case "belt"->8;case "fast_belt"->5;case "express_belt"->3;case "depot"->20;default->4;};
        batch=switch(key){case "belt"->2;case "fast_belt"->8;case "depot"->32;case "meter"->64;default->16;};
        registerDefaultState(defaultBlockState().setValue(FACE,Direction.NORTH));
    }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b){b.add(FACE);}
    @Override public BlockState getStateForPlacement(BlockPlaceContext c){
        Direction face=basic ? c.getHorizontalDirection() : c.getNearestLookingDirection();
        if (basic && c.getPlayer()!=null) {
            Direction fixed=MillControls.belt(c.getPlayer());
            if (fixed!=null) return defaultBlockState().setValue(FACE,fixed);
        }
        if(pump&&face==Direction.DOWN)face=c.getHorizontalDirection();
        if((basic||key.equals("pipe"))&&c.getPlayer()!=null) {
            // Sneak bypasses the panel. The clicked hatch still owns the first segment.
            // Sneak on a support (e.g. the floor) keeps manual pipe direction.
            boolean manual=!basic&&c.getPlayer().isSecondaryUseActive();
            Direction aligned=null;
            boolean ambiguous=false;
            for(Direction side:Direction.Plane.HORIZONTAL){
                boolean attached=side.getOpposite()==c.getClickedFace();
                if(manual&&!attached)continue;
                BlockPos p=c.getClickedPos().relative(side);
                if(!BeltSlope.loaded(c.getLevel(),p))continue;
                var port=Mill.port(p,c.getLevel().getBlockState(p));
                if(port==null||port.face()!=side.getOpposite()||!port.role().startsWith(wet?"fluid_":"item_"))continue;
                var target=port.role().endsWith("in")?side:port.face();
                if(attached)return defaultBlockState().setValue(FACE,target);
                if(aligned!=null&&aligned!=target)ambiguous=true;
                aligned=target;
            }
            if(!ambiguous&&aligned!=null)face=aligned;
        }
        return defaultBlockState().setValue(FACE,face);
    }
    @Override protected BlockState rotate(BlockState s,Rotation r){return s.setValue(FACE,r.rotate(s.getValue(FACE)));}
    @Override protected BlockState mirror(BlockState s,Mirror m){return rotate(s,m.getRotation(s.getValue(FACE)));}
    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state){return new LineEntity(pos,state);}
    @Override protected VoxelShape getShape(BlockState s,BlockGetter w,BlockPos p,CollisionContext ctx){
        if(BeltSlope.rise(s)!=0)return BeltSlope.shape(s);
        var axis=s.getValue(FACE).getAxis();
        if(depot||pump||tank||manifold)return FULL;
        if(meter&&axis.isHorizontal())return box(0,0,0,16,13,16);
        return axis.isVertical()?VERTICAL:FLAT;
    }
    @Override protected void neighborChanged(BlockState s,Level w,BlockPos p,Block b,BlockPos from,boolean piston){
        if(!w.isClientSide&&w.getBlockEntity(p) instanceof LineEntity line)line.changedNeighbours();
    }
    @Override protected void onRemove(BlockState s,Level w,BlockPos p,BlockState to,boolean moving){
        if(!w.isClientSide&&w.getBlockEntity(p) instanceof LineEntity line){
            if(!to.is(this)){
                if(BeltSlope.rise(s)==0&&!w.restoringBlockSnapshots)line.spill();
            }else if(s.getValue(FACE)!=to.getValue(FACE)||BeltSlope.rise(s)!=BeltSlope.rise(to)){
                line.reorient();
                w.invalidateCapabilities(p);
            }
        }
        super.onRemove(s,w,p,to,moving);
    }
    @Override protected ItemInteractionResult useItemOn(ItemStack held,BlockState s,Level w,BlockPos p,Player player,InteractionHand hand,BlockHitResult hit){
        if(held.isEmpty())return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        boolean wrench=held.is(Industry.item("wrench"));
        if(!wrench&&!((depot&&held.is(Industry.item("dispatch_chip")))||((meter||key.equals("sorter"))&&!player.isShiftKeyDown()&&!(held.getItem() instanceof BlockItem bi&&bi.getBlock() instanceof LineBlock))||
            (tank&&(held.is(Items.WATER_BUCKET)||held.is(Items.BUCKET)))))return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        if(!w.isClientSide&&ClaimAccess.canEdit(player,p)&&w.getBlockEntity(p) instanceof LineEntity line){
            if(wrench){
                if(BeltSlope.rise(s)!=0){
                    SlopePlacement.turn(w,p,s,player,hit.getDirection(),line);
                    return ItemInteractionResult.sidedSuccess(false);
                }
                Direction face=player.isShiftKeyDown()?s.getValue(FACE).getOpposite():hit.getDirection();
                if(pump&&face==Direction.DOWN){
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("§e取水泵从底部抽水，出水管请接侧面或顶部。"),true);
                    return ItemInteractionResult.sidedSuccess(false);
                }
                w.setBlock(p,s.setValue(FACE,face),3);
                line.changedNeighbours();
                player.displayClientMessage(line.status(),true);
            }else line.configure(held,player,hand);
        }
        return ItemInteractionResult.sidedSuccess(w.isClientSide);
    }
    @Override protected InteractionResult useWithoutItem(BlockState s,Level w,BlockPos p,Player player,BlockHitResult hit){
        if(!player.getMainHandItem().isEmpty())return InteractionResult.PASS;
        if(!w.isClientSide&&w.getBlockEntity(p) instanceof LineEntity line){
            if(player.isShiftKeyDown()&&ClaimAccess.canEdit(player,p)
                    &&(BeltSlope.rise(s)==0||BeltSlope.editable(player,p)))line.reset(player);
            else if((meter||key.equals("sorter"))&&ClaimAccess.canEdit(player,p)
                    &&(player.getOffhandItem().is(Industry.item("wrench"))||
                       player.getOffhandItem().getItem() instanceof BlockItem alt&&alt.getBlock() instanceof LineBlock))
                line.configure(player.getOffhandItem(),player,InteractionHand.OFF_HAND);
            else player.displayClientMessage(line.status(),true);
        }
        return InteractionResult.sidedSuccess(w.isClientSide);
    }
    @Override protected boolean hasAnalogOutputSignal(BlockState s){return true;}
    @Override protected int getAnalogOutputSignal(BlockState s,Level w,BlockPos p){
        return w.getBlockEntity(p) instanceof LineEntity line?line.signal():0;
    }
}
