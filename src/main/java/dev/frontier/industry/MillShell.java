package dev.frontier.industry;

import net.minecraft.core.*;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.*;
import net.minecraft.world.phys.*;
import net.minecraft.world.phys.shapes.*;

/** Ordinary chunk mesh. The only data on disk is the state, including cell id. */
public final class MillShell extends Block {
    private record Definition(IntegerProperty index,boolean wet){}
    // Block's constructor builds the state definition before assigning instance fields.
    private static final ThreadLocal<Definition> BUILDING=new ThreadLocal<>();
    static MillShell create(Mill.Design d) {
        BUILDING.set(new Definition(IntegerProperty.create("cell",0,d.cells.length-2),d.drill()));
        try{return new MillShell(d);}finally{BUILDING.remove();}
    }
    final Mill.Design design;
    private final IntegerProperty index;
    private MillShell(Mill.Design d) {
        super(Properties.of().strength(3f,8f).requiresCorrectToolForDrops().noOcclusion().noLootTable()
            .isViewBlocking((s,w,p)->false).isSuffocating((s,w,p)->false).isValidSpawn((s,w,p,t)->false)
            .sound(SoundType.METAL).pushReaction(PushReaction.BLOCK));
        design=d;
        index=BUILDING.get().index;
        var initial=defaultBlockState().setValue(Mill.FACE,Direction.NORTH).setValue(Mill.MIRRORED,false).setValue(index,0);
        registerDefaultState(d.drill()?initial.setValue(Mill.WET,false):initial);
    }
    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) {
        var def=BUILDING.get();
        b.add(def.index,Mill.FACE,Mill.MIRRORED);
        if(def.wet)b.add(Mill.WET);
    }
    Mill.Cell cell(BlockState s) {return design.cells[1+s.getValue(index)];}
    BlockState part(int number,Direction face) {return defaultBlockState().setValue(index,number).setValue(Mill.FACE,face);}
    @Override protected BlockState rotate(BlockState state,Rotation rotation) {
        return state.setValue(Mill.FACE,rotation.rotate(state.getValue(Mill.FACE)));
    }
    @Override protected BlockState mirror(BlockState state,Mirror mirror) {
        return Mill.mirror(state,mirror);
    }
    @Override protected VoxelShape getShape(BlockState s,BlockGetter w,BlockPos p,CollisionContext ctx) {
        return Mill.shape(s);
    }
    @Override protected FluidState getFluidState(BlockState s) {
        return s.hasProperty(Mill.WET) && s.getValue(Mill.WET)?Fluids.WATER.getSource(false):super.getFluidState(s);
    }
    @Override protected BlockState updateShape(BlockState s,Direction dir,BlockState side,LevelAccessor w,BlockPos p,BlockPos q) {
        if(s.hasProperty(Mill.WET)&&s.getValue(Mill.WET))w.scheduleTick(p,Fluids.WATER,Fluids.WATER.getTickDelay(w));
        return super.updateShape(s,dir,side,w,p,q);
    }
    @Override public ItemStack getCloneItemStack(BlockState state,HitResult hit,LevelReader l,BlockPos p,Player player) {
        return new ItemStack(design.block());
    }
    @Override public ItemStack getCloneItemStack(LevelReader world,BlockPos p,BlockState state) {
        return new ItemStack(design.block());
    }
    private BlockState controller(Level w,BlockPos origin,BlockState state) {
        if(!w.hasChunkAt(origin))return null;
        BlockState s=w.getBlockState(origin);
        return design.matches(s,design.core,Mill.facing(state),Mill.mirrored(state))?s:null;
    }
    @Override protected ItemInteractionResult useItemOn(ItemStack held,BlockState s,Level world,BlockPos p,
            Player player,InteractionHand hand,BlockHitResult hit) {
        BlockPos core=Mill.anchor(p,s);
        BlockState target=controller(world,core,s);
        if(target==null||!Mill.permits(player,p,s))return ItemInteractionResult.FAIL;
        return target.useItemOn(held,world,player,hand,hit.withPosition(core));
    }
    @Override protected InteractionResult useWithoutItem(BlockState s,Level w,BlockPos p,Player player,BlockHitResult hit) {
        BlockPos core=Mill.anchor(p,s);
        BlockState target=controller(w,core,s);
        if(target==null||!Mill.canInspect(player,p,s))return InteractionResult.FAIL;
        return target.useWithoutItem(w,player,hit.withPosition(core));
    }
    @Override protected void neighborChanged(BlockState s,Level w,BlockPos p,Block neighbor,BlockPos from,boolean moving) {
        if(!Mill.control(s)||w.isClientSide)return;
        var core=Mill.anchor(p,s);
        if(controller(w,core,s)!=null && w.getBlockEntity(core) instanceof MillUnit unit)
            unit.integrity().changedSignal();
    }
    @Override protected boolean hasAnalogOutputSignal(BlockState s){return Mill.control(s);}
    @Override protected int getAnalogOutputSignal(BlockState s,Level w,BlockPos p){
        if(!Mill.control(s))return 0;
        BlockPos core=Mill.anchor(p,s);
        var state=controller(w,core,s);
        if(state==null || w instanceof net.minecraft.server.level.ServerLevel level &&
            !dev.frontier.grid.ClaimAccess.sameClaim(level,core,p))return 0;
        return state.getAnalogOutputSignal(w,core);
    }
    @Override protected void onPlace(BlockState s,Level w,BlockPos p,BlockState old,boolean moving) {
        super.onPlace(s,w,p,old,moving);
        // Shells are ordinary blocks. A cached miss at a newly built port
        // must wake immediately even though no block entity is added here.
        if(!w.isClientSide && cell(s).role!=null)w.invalidateCapabilities(p);
    }
    private static void recheck(net.minecraft.server.level.ServerLevel world,BlockPos anchor) {
        var chunk=world.getChunkSource().getChunkNow(anchor.getX()>>4,anchor.getZ()>>4);
        if(chunk!=null && chunk.getBlockEntities().get(anchor) instanceof MillUnit unit)
            unit.integrity().changedShell();
    }
    @Override protected void onRemove(BlockState s,Level w,BlockPos p,BlockState next,boolean moving) {
        // Same-block state edits skip disassembly. Invalidate both possible
        // controllers without loading chunks or scanning a shell being built.
        if(w instanceof net.minecraft.server.level.ServerLevel server && next.is(this)
                && (cell(s)!=cell(next) || Mill.facing(s)!=Mill.facing(next) || Mill.mirrored(s)!=Mill.mirrored(next))){
            var oldAnchor=Mill.anchor(p,s);
            var newAnchor=Mill.anchor(p,next);
            recheck(server,oldAnchor);
            if(!newAnchor.equals(oldAnchor))recheck(server,newAnchor);
        }
        if(!w.isClientSide && cell(s).role!=null)w.invalidateCapabilities(p);
        Mill.disassemble(s,w,p,next);
        super.onRemove(s,w,p,next,moving);
    }
    @Override public boolean onDestroyedByPlayer(BlockState s,Level w,BlockPos pos,Player player,boolean harvest,FluidState fluid) {
        if(w.isClientSide)return super.onDestroyedByPlayer(s,w,pos,player,harvest,fluid);
        BlockPos origin=Mill.anchor(pos,s);
        boolean recover=harvest && !player.isCreative() && controller(w,origin,s)!=null;
        boolean changed=super.onDestroyedByPlayer(s,w,pos,player,harvest,fluid);
        if(changed && recover && controller(w,origin,s)==null)popResource(w,pos,new ItemStack(design.block()));
        return changed;
    }
}

