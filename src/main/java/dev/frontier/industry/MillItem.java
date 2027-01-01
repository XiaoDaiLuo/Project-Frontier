package dev.frontier.industry;

import java.util.*;
import net.minecraft.advancements.CriteriaTriggers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gameevent.GameEvent;

/** All mutations belong to one NeoForge snapshot transaction and one item use. */
public final class MillItem extends BlockItem {
    public MillItem(Block block){super(block,new Item.Properties());}
    @Override public net.minecraft.world.item.component.ItemAttributeModifiers getDefaultAttributeModifiers(ItemStack stack) {
        // Give players room to frame a seven-block-wide machine. This affects
        // block targeting only, never combat reach or the cost of placement.
        return super.getDefaultAttributeModifiers(stack).withModifierAdded(
            net.minecraft.world.entity.ai.attributes.Attributes.BLOCK_INTERACTION_RANGE,
            new net.minecraft.world.entity.ai.attributes.AttributeModifier(Industry.id("workshop_reach"),5,
                net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADD_VALUE),
            net.minecraft.world.entity.EquipmentSlotGroup.MAINHAND).withTooltip(false);
    }
    public String key(){return BuiltInRegistries.BLOCK.getKey(getBlock()).getPath();}
    @Override public InteractionResult place(BlockPlaceContext ctx) {
        Player player=ctx.getPlayer();
        if(player==null||!player.mayBuild()||player.isSpectator())return InteractionResult.FAIL;
        var stack=ctx.getItemInHand();
        if(stack.isEmpty()||!stack.is(this))return InteractionResult.FAIL;
        Level w=ctx.getLevel();
        if(w.isClientSide)return InteractionResult.SUCCESS;
        var plan=MillPlan.resolve(ctx,key());
        if(!plan.clear()) {
            player.displayClientMessage(Component.literal("§c放不下 · "+plan.message()+"  §7共 "+plan.errors.size()+" 处问题"),true);
            return InteractionResult.FAIL;
        }
        if(!placeAll(w,plan.states))return InteractionResult.FAIL;
        BlockPos anchor=plan.origin;
        var state=w.getBlockState(anchor);
        if(player instanceof ServerPlayer sp)CriteriaTriggers.PLACED_BLOCK.trigger(sp,anchor,stack);
        var sound=state.getSoundType(w,anchor,player);
        w.playSound(null,anchor,sound.getPlaceSound(),SoundSource.BLOCKS,(sound.getVolume()+1)/2,sound.getPitch()*.82f);
        w.gameEvent(GameEvent.BLOCK_PLACE,anchor,GameEvent.Context.of(player,state));
        stack.consume(1,player);
        return InteractionResult.CONSUME;
    }
    static boolean placeAll(Level level,Map<BlockPos,BlockState> states) {
        int before=level.capturedBlockSnapshots.size();
        var undo=new LinkedHashMap<BlockPos,BlockState>();
        for(var row:states.entrySet()) {
            var pos=row.getKey();
            undo.put(pos,level.getBlockState(pos));
            if(level.setBlock(pos,row.getValue(),Block.UPDATE_ALL))continue;
            // Rare write failure, e.g. a world hook vetoing the last cell.
            boolean wasRestoring=level.restoringBlockSnapshots, wasCapturing=level.captureBlockSnapshots;
            level.restoringBlockSnapshots=true;
            level.captureBlockSnapshots=false;
            try {
                for(var previous:undo.reversed().entrySet()) {
                    level.setBlock(previous.getKey(),previous.getValue(),Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE);
                }
                while(level.capturedBlockSnapshots.size()>before)level.capturedBlockSnapshots.removeLast();
            }finally{
                level.captureBlockSnapshots=wasCapturing;
                level.restoringBlockSnapshots=wasRestoring;
            }
            return false;
        }
        return true;
    }
}

