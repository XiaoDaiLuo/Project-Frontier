package dev.frontier.integration;

import dev.frontier.grid.*;
import dev.frontier.dispatch.*;
import dev.frontier.field.*;
import dev.frontier.industry.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import snownee.jade.api.*;
import snownee.jade.api.config.IPluginConfig;

/** Server data is requested only for the block a player is looking at. */
@WailaPlugin
public final class FrontierJade implements IWailaPlugin {
    @Override public void register(IWailaCommonRegistration r){
        r.registerBlockDataProvider(Status.ONE,PlantEntity.class);
        r.registerBlockDataProvider(Status.ONE,LineEntity.class);
        r.registerBlockDataProvider(Status.ONE,DrillEntity.class);
        r.registerBlockDataProvider(Status.ONE,GridEntity.class);
        r.registerBlockDataProvider(Status.ONE,LaunchPad.class);
        r.registerBlockDataProvider(Status.ONE,DispatchBoard.class);
    }
    @Override public void registerClient(IWailaClientRegistration r){
        // Point Jade's existing block entity lookup at the controller. A shell
        // never creates a second inventory or a second stream of server data.
        r.addRayTraceCallback((hit,original,current)->{
            if(!(current instanceof BlockAccessor a) || !(a.getBlock() instanceof MillShell))return current;
            var p=Mill.anchor(a.getHitResult().getBlockPos(),a.getBlockState());
            var level=a.getLevel();
            if(!level.hasChunkAt(p))return current;
            var s=level.getBlockState(p);
            if(!Mill.formed(s)||s.getBlock() instanceof MillShell||!Mill.key(s).equals(Mill.key(a.getBlockState()))
                ||Mill.facing(s)!=Mill.facing(a.getBlockState()))return current;
            return r.blockAccessor().from(a).hit(a.getHitResult().withPosition(p)).blockState(s)
                .blockEntity(()->level.getBlockEntity(p)).build();
        });
        r.registerBlockComponent(Status.ONE,PlantBlock.class);
        r.registerBlockComponent(Status.ONE,LineBlock.class);
        r.registerBlockComponent(Status.ONE,DrillBlock.class);
        r.registerBlockComponent(Status.ONE,GridBlock.class);
        r.registerBlockComponent(Status.ONE,LaunchControl.class);
        r.registerBlockComponent(Status.ONE,DispatchBlock.class);
    }
    enum Status implements IServerDataProvider<BlockAccessor>,IBlockComponentProvider {
        ONE;
        @Override public ResourceLocation getUid(){return Industry.id("instrumentation");}
        @Override public void appendServerData(CompoundTag tag,BlockAccessor a){
            Component c=switch(a.getBlockEntity()){
                case PlantEntity plant->plant.status();
                case LineEntity line->line.status();
                case DrillEntity drill->drill.status();
                case GridEntity grid->grid.status();
                case LaunchPad pad->pad.status();
                case DispatchBoard board->ClaimAccess.canEdit(a.getPlayer(),board.getBlockPos())?status(board):null;
                case null,default->null;
            };
            if(c!=null)tag.putString("frontierStatus",Component.Serializer.toJson(c,a.getLevel().registryAccess()));
        }
        private Component status(DispatchBoard board){
            if(board.contract()<0)return Component.literal("§7右击查看可接合同");
            Charter c=Charter.ALL.get(board.contract());
            String label=switch(board.phase()){
                case 2->"§e手动暂停";
                case 3->"§e检查红石和邻区";
                case 4->"§b可领奖";
                default->board.ticks()>Charter.PERIOD?"§6等待补交":"§a收货中";
            };
            return Component.literal(c.title()+"  "+board.rounds()+"/"+c.rounds()+"  "+label);
        }
        @Override public void appendTooltip(ITooltip tips,BlockAccessor a,IPluginConfig cfg){
            var n=a.getServerData();if(!n.contains("frontierStatus"))return;
            var value=Component.Serializer.fromJson(n.getString("frontierStatus"),a.getLevel().registryAccess());
            if(value!=null)tips.add(value);
        }
    }
}
