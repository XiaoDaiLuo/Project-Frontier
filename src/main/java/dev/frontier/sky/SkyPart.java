package dev.frontier.sky;

import dev.frontier.grid.ClaimAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.*;
import net.neoforged.neoforge.fluids.FluidStack;
import org.jetbrains.annotations.Nullable;

class SkyPart extends Block {
    final String key;
    SkyPart(String key,Properties properties){super(properties);this.key=key;}
    @Override protected void onRemove(BlockState state,Level w,BlockPos pos,BlockState next,boolean moved){
        if(w instanceof ServerLevel world&&!state.is(next.getBlock()))SkyCore.removed(world,pos);
        super.onRemove(state,w,pos,next,moved);
    }
    private BlockPos anchor(BlockPos p){
        return switch(key){
            case "sky_dock"->p;
            case "sky_grid"->p.west(2);
            case "sky_liquid"->p.offset(-2,0,2);
            case "sky_feed_a"->p.east(2);
            case "sky_feed_b"->p.offset(2,0,1);
            case "sky_feed_c"->p.offset(2,0,2);
            case "sky_light"->p.offset(0,-3,1);
            default->null;
        };
    }
    @Override protected ItemInteractionResult useItemOn(ItemStack held,BlockState state,Level w,BlockPos pos,Player p,InteractionHand hand,BlockHitResult hit){
        if(held.isEmpty())return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        if(hand!=InteractionHand.MAIN_HAND||p.isShiftKeyDown())return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        String id=BuiltInRegistries.ITEM.getKey(held.getItem()).toString();
        if(key.equals("sky_console")&&id.equals("frontier:flight_record")){
            if(p instanceof ServerPlayer actor&&w.getBlockEntity(pos) instanceof SkyCore core)core.start(actor);
            return ItemInteractionResult.sidedSuccess(w.isClientSide);
        }
        if(key.equals("sky_console"))return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        boolean bucket=key.equals("sky_liquid")&&held.is(Items.WATER_BUCKET);
        boolean panel=key.equals("sky_dock");
        int input=switch(key){case "sky_feed_a"->0;case "sky_feed_b"->1;case "sky_feed_c"->2;default->-1;};
        if(!bucket&&!panel&&input<0)return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        // Keep building tools, belt routing and block placement usable on every face.
        boolean seal=id.startsWith("frontier:seal_");
        if(!bucket&&!seal&&!SkySite.supply(id))return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        if(w.isClientSide)return ItemInteractionResult.SUCCESS;
        if(p instanceof ServerPlayer player){
            BlockPos base=anchor(pos);
            if(!w.hasChunkAt(base)||!(w.getBlockEntity(base) instanceof SkyDock d)||d.center()==null){
                notice(player,"§e这个港还没接好");return ItemInteractionResult.CONSUME;
            }
            var core=SkyCore.live(player.serverLevel(),d.center(),d.projectId());
            if(core==null||!core.allowed(player)||!ClaimAccess.canEdit(player,pos)||!d.accessible(player.serverLevel())){
                notice(player,"§e没法运行：已暂停、领地权限不够，或中控台区块没加载。");return ItemInteractionResult.CONSUME;
            }
            if(bucket){
                var fluid=new FluidStack(Fluids.WATER,1000);
                if(d.acceptFluid(fluid,true)==1000&&d.acceptFluid(fluid,false)==1000){
                    if(!p.isCreative())p.setItemInHand(hand,new ItemStack(Items.BUCKET));
                    notice(player,"§b已交付 1 桶水");
                }else notice(player,"§e这个港现在用不上一整桶水");
            }else if(seal&&panel){
                if(d.seal(p.isCreative()?held.copy():held)){
                    core.chime(d.sector());
                    notice(player,"§a"+SkyOrders.name(d.sector())+"港签约成功 · 三路物品从西侧接入");
                }else notice(player,"§e这个港已签过约，或纪念章不对。这里需要「"+SkyOrders.name(d.sector())+"」。");
            }else if(!d.sealed()){
                notice(player,"§e请先在正面的操作港交「"+SkyOrders.name(d.sector())+"」。");
            }else{
                int n=input<0||d.accepts(input,held)?d.deposit(p.isCreative()?held.copy():held):0;
                notice(player,n>0?"§a已投入 "+n+" 件，空手点这个港可看进度":"§e放不进去：种类或接口不对，或这一期已经够了。空手点港看清单。");
            }
        }
        return ItemInteractionResult.CONSUME;
    }
    static void notice(Player p,String s){p.displayClientMessage(Component.literal(s),true);}
    @Override protected InteractionResult useWithoutItem(BlockState state,Level w,BlockPos pos,Player p,BlockHitResult hit){
        var base=anchor(pos);
        if(base==null&&!key.equals("sky_console"))return InteractionResult.PASS;
        if(p instanceof ServerPlayer actor&&ClaimAccess.canEdit(actor,pos)){
            int index=-1;
            SkyCore core=null;
            if(base==null&&w.getBlockEntity(pos) instanceof SkyCore center)core=center;
            else if(base!=null&&w.hasChunkAt(base)&&w.getBlockEntity(base) instanceof SkyDock dock&&dock.center()!=null){
                core=SkyCore.live(actor.serverLevel(),dock.center(),dock.projectId());
                index=dock.sector();
            }
            if(core!=null&&core.allowed(actor))core.open(actor,index);
            else if(core!=null&&index<0)core.explainOwner(actor);
            else notice(p,"§e中控台区块没加载，或你不在工程队伍里。");
        }
        return InteractionResult.sidedSuccess(w.isClientSide);
    }

    static final class Machine extends SkyPart implements EntityBlock{
        Machine(String key,Properties p){super(key,p);}
        @Override public BlockState getStateForPlacement(BlockPlaceContext ctx){
            if(ctx.getPlayer()!=null&&!ClaimAccess.canEdit(ctx.getPlayer(),ctx.getClickedPos()))return null;
            if(key.equals("sky_console")&&!ctx.getLevel().getBlockState(ctx.getClickedPos().below()).isFaceSturdy(ctx.getLevel(),ctx.getClickedPos().below(),Direction.UP))return null;
            return defaultBlockState();
        }
        @Override public BlockEntity newBlockEntity(BlockPos p,BlockState s){
            return key.equals("sky_console")?new SkyCore(p,s):new SkyDock(p,s);
        }
        @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level w,BlockState state,BlockEntityType<T> type){
            return !w.isClientSide&&type==Sky.CORE.get()?(world,p,s,b)->((SkyCore)b).tick((ServerLevel)world):null;
        }
    }
    static final class Light extends SkyPart {
        static final BooleanProperty LIT=BlockStateProperties.LIT;
        private static final VoxelShape LENS=box(2,0,2,14,14,14);
        Light(String key,Properties p){super(key,p);registerDefaultState(stateDefinition.any().setValue(LIT,false));}
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b){b.add(LIT);}
        @Override protected VoxelShape getShape(BlockState s,BlockGetter level,BlockPos p,CollisionContext c){return LENS;}
    }
}
