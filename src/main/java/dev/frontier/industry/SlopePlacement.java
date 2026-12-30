package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import java.util.LinkedHashMap;
import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.event.entity.player.UseItemOnBlockEvent;

/** Hand placement has one item source: the actual main hand. Tools use their own transactions. */
final class SlopePlacement {
    private SlopePlacement() {}
    record Plan(BlockPos root,BlockState state,boolean clear) {}

    private static boolean open(Level level,BlockPos pos) {
        if (!BeltSlope.loaded(level,pos)) return false;
        var state=level.getBlockState(pos);
        return !state.hasBlockEntity() && (state.isAir() || state.canBeReplaced()
            && (state.getFluidState().isEmpty() || state.getFluidState().is(net.minecraft.tags.FluidTags.WATER)));
    }
    private static boolean fits(Player p,BlockPos root,BlockState state) {
        Level level=p.level();
        if (!BeltSlope.surrounded(level,root) || !BeltSlope.editable(p,root)) return false;
        var ctx=CollisionContext.of(p);
        return level.isUnobstructed(state,root,ctx) && level.isUnobstructed(BeltSlope.cap(state),root.above(),ctx);
    }
    private static boolean socket(Player p,BlockPos root,BlockState state,boolean input) {
        var cell=input ? BeltSlope.input(root,state) : BeltSlope.output(root,state);
        var dir=state.getValue(LineBlock.FACE);
        var side=input ? dir.getOpposite() : dir;
        var pos=cell.relative(side);
        var level=p.level();
        if (!BeltSlope.loaded(level,pos)) return false;
        var other=level.getBlockState(pos);
        if (!Mill.formed(other) && !(other.getBlock() instanceof LineBlock) && !BeltSlope.isCap(other) && !other.hasBlockEntity()) return true;
        if (!ClaimAccess.canEdit(p,pos) || level instanceof ServerLevel server && !ClaimAccess.sameClaim(server,pos,cell)) return false;
        if (Mill.formed(other)) {
            var port=Mill.port(pos,other);
            if (port==null || port.face()!=side.getOpposite() || !port.role().equals(input?"item_out":"item_in")
                    || !Mill.permits(p,pos,other)) return false;
            var base=Mill.anchor(pos,other);
            return BeltSlope.loaded(level,base) && (!(level instanceof ServerLevel w) || ClaimAccess.sameClaim(w,pos,base))
                && Mill.sameAssembly(other,level.getBlockState(base)) && Mill.complete(level,base,level.getBlockState(base));
        }
        if (other.getBlock() instanceof FreightContainer) {
            var base=FreightContainer.origin(pos,other);
            return FreightContainer.assembled(level,base,other) && FreightContainer.permits(p,base,other);
        }
        var mate=ClaimAccess.remoteChestHalf(pos,other);
        if (mate!=null) {
            if (!BeltSlope.loaded(level,mate) || !ClaimAccess.canEdit(p,mate)
                    || level instanceof ServerLevel w && !ClaimAccess.sameClaim(w,pos,mate)) return false;
            var far=level.getBlockState(mate);
            return far.is(other.getBlock()) && pos.equals(ClaimAccess.remoteChestHalf(mate,far));
        }
        if (BeltSlope.rise(other)!=0) {
            var base=BeltSlope.root(pos,other);
            return BeltSlope.editable(p,base) && BeltSlope.paired(level.getBlockState(base),level.getBlockState(base.above()))
                && BeltSlope.port(other,side.getOpposite(),input);
        }
        if (other.getBlock() instanceof LineBlock line) {
            if (line.wet) return false;
            return input ? BeltBlock.feeds(other,dir) : BeltBlock.receives(other,dir);
        }
        return true;
    }
    private static boolean allowed(Player p,BlockPos root,BlockState state) {
        return fits(p,root,state) && p.mayUseItemAt(root,Direction.UP,p.getMainHandItem())
            && p.mayUseItemAt(root.above(),Direction.UP,p.getMainHandItem())
            && socket(p,root,state,true) && socket(p,root,state,false);
    }
    static Plan plan(BlockPlaceContext ctx,BeltBlock belt,int grade) {
        var p=ctx.getPlayer();
        var clicked=ctx.getClickedPos();
        var side=ctx.getClickedFace();
        var flat=belt.getStateForPlacement(ctx);
        var face=flat.getValue(LineBlock.FACE);
        if (face.getAxis().isVertical()) face=ctx.getHorizontalDirection();
        // A horizontal click on a port defines the connection height. On an ordinary
        // support, the clicked position is always the low cell.
        var support=clicked.relative(side.getOpposite());
        var world=ctx.getLevel();
        BlockPos root=clicked;
        boolean aligned=true;
        if (side.getAxis().isHorizontal() && BeltSlope.loaded(world,support)) {
            var attached=world.getBlockState(support);
            if (attached.hasBlockEntity() || Mill.formed(attached) || BeltSlope.isCap(attached)) {
                if (MillControls.belt(p)==null && attached.getBlock() instanceof LineBlock) {
                    if (BeltBlock.feeds(attached,side)) face=side;
                    else if (BeltBlock.receives(attached,side.getOpposite())) face=side.getOpposite();
                }
                aligned=face.getAxis()==side.getAxis();
                if (side==(grade>0?face.getOpposite():face)) root=clicked.below();
            }
        }
        var state=BeltSlope.withRise(belt.defaultBlockState().setValue(LineBlock.FACE,face),grade);
        return new Plan(root,state,aligned && p!=null && BeltSlope.loaded(world,clicked) && ctx.canPlace()
            && allowed(p,root,state) && open(world,root) && open(world,root.above()));
    }
    static void place(UseItemOnBlockEvent event) {
        if (event.getUsePhase()!=UseItemOnBlockEvent.UsePhase.ITEM_AFTER_BLOCK || event.getHand()!=InteractionHand.MAIN_HAND
                || !(event.getItemStack().getItem() instanceof BlockItem item) || !(item.getBlock() instanceof BeltBlock belt)) return;
        int grade=MillControls.slope(event.getPlayer());
        if (grade==0) return;
        event.cancelWithResult(ItemInteractionResult.FAIL);
        if (event.getLevel().isClientSide) {
            event.cancelWithResult(ItemInteractionResult.SUCCESS);
            return;
        }
        if (!(event.getPlayer() instanceof ServerPlayer p) || !p.isAlive() || !p.getMainHandItem().is(item)) return;
        var level=p.serverLevel();
        var ctx=new BlockPlaceContext(event.getUseOnContext());
        var plan=plan(ctx,belt,grade);
        var stack=p.getMainHandItem();
        var original=stack.copy();
        boolean creative=p.hasInfiniteMaterials();
        var writes=new LinkedHashMap<BlockPos,BlockState>();
        writes.put(plan.root,plan.state);
        writes.put(plan.root.above(),BeltSlope.cap(plan.state));
        if (!plan.clear || !SlopeTransaction.place(p,writes,ctx.getClickedFace(),pos->open(level,pos),()->{
            if (!p.isAlive() || p.hasInfiniteMaterials()!=creative || !allowed(p,plan.root,plan.state) || p.getMainHandItem()!=stack
                    || !ItemStack.matches(stack,original) || grade!=MillControls.slope(p)) return false;
            stack.consume(1,p);
            return true;
        },()->{if (ItemStack.matches(stack,original)) stack.consume(1,p);})) {
            p.displayClientMessage(Component.translatable("frontier.slope.blocked"),true);
            return;
        }
        event.cancelWithResult(ItemInteractionResult.CONSUME);
        p.awardStat(Stats.ITEM_USED.get(item));
        CriteriaTriggers.PLACED_BLOCK.trigger(p,plan.root,original);
        var sound=plan.state.getSoundType(level,plan.root,p);
        level.playSound(null,plan.root,sound.getPlaceSound(),SoundSource.BLOCKS,(sound.getVolume()+1)/2,sound.getPitch()*.8f);
        level.gameEvent(GameEvent.BLOCK_PLACE,plan.root,GameEvent.Context.of(p,plan.state));
    }

    static void turn(Level world,BlockPos root,BlockState before,Player p,Direction hit,LineEntity line) {
        var face=before.getValue(LineBlock.FACE);
        Direction next=p.isShiftKeyDown()?face.getOpposite():hit;
        if (next.getAxis().isVertical()) {
            p.displayClientMessage(Component.translatable("frontier.slope.turn"),true);
            return;
        }
        int grade=BeltSlope.rise(before);
        var after=BeltSlope.withRise(before.setValue(LineBlock.FACE,next),next==face.getOpposite()?-grade:grade);
        var high=root.above();
        if (after==before || !BeltSlope.paired(before,world.getBlockState(high)) || !fits(p,root,after)
                || SlopeTransaction.pending(world,root) || world.captureBlockSnapshots || world.restoringBlockSnapshots) return;
        int flags=Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE;
        if (!world.setBlock(root,after,flags)) return;
        if (!world.setBlock(high,BeltSlope.cap(after),flags)) {
            world.setBlock(root,before,flags);
            return;
        }
        world.updateNeighborsAt(root,before.getBlock());
        world.updateNeighborsAt(high,world.getBlockState(high).getBlock());
        line.reorient();
        p.displayClientMessage(line.status(),true);
    }
}
