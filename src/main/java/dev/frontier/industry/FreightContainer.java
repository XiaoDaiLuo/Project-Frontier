package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import dev.frontier.sky.ClientChunks;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.*;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.event.level.BlockEvent;
import org.jetbrains.annotations.Nullable;

/** Four directions, twelve baked cells, one non-ticking inventory at the front corner. */
public final class FreightContainer extends Block implements EntityBlock {
    static final DirectionProperty FACE=BlockStateProperties.HORIZONTAL_FACING;
    static final IntegerProperty CELL=IntegerProperty.create("cell",0,11);
    private static final BlockPos[][] OFFSETS=new BlockPos[4][12];
    static {
        for(int turn=0;turn<4;turn++)for(int n=0;n<12;n++)
            OFFSETS[turn][n]=Mill.turn(n%2,n/6,n/2%3,turn);
    }

    FreightContainer(){
        super(Properties.of().strength(3.5f,12f).requiresCorrectToolForDrops().sound(SoundType.METAL)
            .noOcclusion().noLootTable().pushReaction(PushReaction.BLOCK)
            .isValidSpawn((s,l,p,t)->false));
        registerDefaultState(defaultBlockState().setValue(FACE,Direction.NORTH).setValue(CELL,0));
    }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b){b.add(FACE,CELL);}
    @Override @Nullable public BlockEntity newBlockEntity(BlockPos p,BlockState s){
        return s.getValue(CELL)==0?new FreightInventory(p,s):null;
    }
    @Override protected BlockState rotate(BlockState s,Rotation r){return s.setValue(FACE,r.rotate(s.getValue(FACE)));}
    @Override public BlockState getStateForPlacement(BlockPlaceContext context){
        return defaultBlockState().setValue(FACE,Mill.turn(context.getHorizontalDirection().getOpposite(),
            MillControls.turns(context.getPlayer(),"freight_container")));
    }
    public static BlockPos origin(BlockPos pos,BlockState state){
        return pos.subtract(OFFSETS[Mill.rotation(state.getValue(FACE))][state.getValue(CELL)]);
    }
    static BlockPos at(BlockPos base,BlockState state,int n){
        return base.offset(OFFSETS[Mill.rotation(state.getValue(FACE))][n]);
    }
    static boolean matches(BlockState test,BlockState s,int n){
        return test.is(s.getBlock())&&test.getValue(FACE)==s.getValue(FACE)&&test.getValue(CELL)==n;
    }
    public static boolean assembled(Level level,BlockPos base,BlockState state){
        for(int i=0;i<12;i++){
            var pos=at(base,state,i);
            if(!ClientChunks.loaded(level,pos)||!matches(level.getBlockState(pos),state,i))return false;
        }
        return true;
    }
    private static boolean allowed(Level level,BlockPos base,BlockPos pos,Player player){
        return ClaimAccess.canEdit(player,pos)&&(!(level instanceof ServerLevel server)||ClaimAccess.sameClaim(server,base,pos));
    }
    public static boolean permits(Player player,BlockPos base,BlockState state){
        for(int i=0;i<12;i++)if(!allowed(player.level(),base,at(base,state,i),player))return false;
        return true;
    }

    record Placement(Map<BlockPos,BlockState> states,Set<BlockPos> blocked){}
    static Placement layout(BlockPlaceContext ctx,BlockState state){
        var level=ctx.getLevel();
        var base=ctx.getClickedPos();
        var player=ctx.getPlayer();
        var collision=player==null?CollisionContext.empty():CollisionContext.of(player);
        var cells=new LinkedHashMap<BlockPos,BlockState>();
        var blocked=new LinkedHashSet<BlockPos>();
        for(int i=0;i<12;i++){
            BlockPos pos=at(base,state,i);
            var part=state.setValue(CELL,i);
            cells.put(pos,part);
            if(!allowed(level,base,pos,player)){blocked.add(pos);continue;}
            var old=level.getBlockState(pos);
            if(old.hasBlockEntity()||!old.canBeReplaced()||!old.getFluidState().isEmpty()
                    ||!level.isUnobstructed(part,pos,collision))blocked.add(pos);
        }
        return new Placement(cells,blocked);
    }
    static final class CrateItem extends BlockItem {
        CrateItem(Block b){super(b,new Item.Properties().stacksTo(16));}
        @Override public InteractionResult place(BlockPlaceContext context){
            if(context.getPlayer()==null)return InteractionResult.FAIL;
            return context.getLevel().isClientSide?InteractionResult.SUCCESS:super.place(context);
        }
        @Override protected boolean placeBlock(BlockPlaceContext ctx,BlockState state){
            var plan=layout(ctx,state);
            if(!plan.blocked.isEmpty()){
                ctx.getPlayer().displayClientMessage(Component.translatable("tip.frontier.freight_blocked",
                    plan.blocked.iterator().next().toShortString()),true);
                return false;
            }
            return MillItem.placeAll(ctx.getLevel(),plan.states);
        }
        @Override public void appendHoverText(ItemStack stack,Item.TooltipContext context,List<Component> tips,TooltipFlag flags){
            super.appendHoverText(stack,context,tips,flags);
            tips.add(Component.translatable("tip.frontier.freight_capacity"));
            tips.add(Component.translatable("tip.frontier.freight_handling"));
        }
    }
    @Override protected InteractionResult useWithoutItem(BlockState s,Level level,BlockPos pos,Player player,BlockHitResult hit){
        if(level instanceof ServerLevel server&&player instanceof ServerPlayer sp){
            var base=origin(pos,s);
            if(!permits(player,base,s)||!(server.getBlockEntity(base) instanceof FreightInventory inv)||!inv.usable(sp)){
                player.displayClientMessage(Component.translatable("tip.frontier.freight_unavailable"),true);
                return InteractionResult.FAIL;
            }
            sp.openMenu(inv);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }
    static void protect(BlockEvent.BreakEvent e){
        var s=e.getState();
        if(!(s.getBlock() instanceof FreightContainer)||!(e.getPlayer() instanceof ServerPlayer player))return;
        var base=origin(e.getPos(),s);
        if(!permits(player,base,s)){
            e.setCanceled(true);
            player.displayClientMessage(Component.translatable("tip.frontier.freight_unavailable"),true);
        }else if(!player.isShiftKeyDown()&&player.level().getBlockEntity(base) instanceof FreightInventory inv
                &&!inv.stock.isEmpty()){
            e.setCanceled(true);
            player.displayClientMessage(Component.translatable("tip.frontier.freight_unload"),true);
        }
    }
    @Override public boolean onDestroyedByPlayer(BlockState s,Level w,BlockPos pos,Player player,boolean harvest,FluidState fluid){
        if(w.isClientSide)return super.onDestroyedByPlayer(s,w,pos,player,harvest,fluid);
        var base=origin(pos,s);
        if(!permits(player,base,s))return false;
        boolean recover=harvest&&!player.isCreative()&&matches(w.getBlockState(base),s,0);
        boolean changed=super.onDestroyedByPlayer(s,w,pos,player,harvest,fluid);
        if(changed&&recover&&!matches(w.getBlockState(base),s,0))popResource(w,pos,new ItemStack(this));
        return changed;
    }
    @Override protected void onPlace(BlockState s,Level w,BlockPos p,BlockState old,boolean moving){
        super.onPlace(s,w,p,old,moving);
        if(!w.isClientSide)w.invalidateCapabilities(p);
    }
    private static final ThreadLocal<BlockPos> BREAKING=new ThreadLocal<>();
    @Override protected void onRemove(BlockState state,Level level,BlockPos pos,BlockState next,boolean moving){
        if(!next.is(this)&&level instanceof ServerLevel server&&!level.restoringBlockSnapshots){
            var base=origin(pos,state);
            server.invalidateCapabilities(pos);
            var previous=BREAKING.get();
            if(!base.equals(previous)){
                BREAKING.set(base);
                try{
                    if(server.hasChunkAt(base)&&server.getBlockEntity(base) instanceof FreightInventory inv
                            &&matches(inv.getBlockState(),state,0))inv.spill(pos);
                    for(int i=0;i<12;i++){
                        var at=at(base,state,i);
                        if(!pos.equals(at)&&server.hasChunkAt(at)&&matches(server.getBlockState(at),state,i))
                            server.removeBlock(at,false);
                    }
                }finally{
                    if(previous==null)BREAKING.remove();else BREAKING.set(previous);
                }
            }
        }
        super.onRemove(state,level,pos,next,moving);
    }
    @Override protected boolean hasAnalogOutputSignal(BlockState s){return true;}
    @Override protected int getAnalogOutputSignal(BlockState s,Level w,BlockPos pos){
        var base=origin(pos,s);
        return w instanceof ServerLevel world&&world.hasChunkAt(base)&&world.getBlockEntity(base) instanceof FreightInventory inv
            &&inv.ready(world)?inv.signal():0;
    }
}
