package dev.frontier.integration;

import dev.frontier.grid.*;
import dev.frontier.dispatch.*;
import dev.frontier.field.*;
import dev.frontier.industry.*;
import dev.frontier.core.IndustryLedger;
import dev.frontier.remote.Shell;
import dev.frontier.research.TrialBench;
import dev.frontier.research.TrialBlock;
import dev.frontier.tech.Technology;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
        r.registerBlockDataProvider(Status.ONE,TrialBench.class);
        r.registerBlockDataProvider(Status.ONE,Shell.class);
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
        r.registerBlockComponent(Status.ONE,TrialBlock.class);
    }
    enum Status implements IServerDataProvider<BlockAccessor>,IBlockComponentProvider {
        ONE;
        @Override public ResourceLocation getUid(){return Industry.id("instrumentation");}
        @Override public void appendServerData(CompoundTag tag,BlockAccessor a){
            if(!(a.getLevel() instanceof ServerLevel level)||!(a.getPlayer() instanceof ServerPlayer player)
                ||player.serverLevel()!=level||!level.getServer().isSameThread())return;
            var pos=a.getPosition();
            if(!level.hasChunkAt(pos)||!pos.closerToCenterThan(player.position(),16)||!ClaimAccess.canEdit(player,pos))return;
            var claim=IndustryLedger.claim(level,pos);
            if(claim!=null&&(IndustryLedger.UNKNOWN_CLAIM.equals(claim)||!IndustryLedger.member(player,claim)))return;
            var be=a.getBlockEntity();
            if(be==null||be.isRemoved()||be.getLevel()!=level||!be.getBlockPos().equals(pos))return;
            if(be instanceof Technology.Device device&&device.binding()!=null){
                var binding=device.binding();
                if(!binding.canManageInventory(player)||binding.team()!=null&&!binding.territory())return;
            }
            // The real machine is absent while delegated. Never read a stale local
            // tank, inventory or operating state from the shell.
            Component c;
            if(be instanceof Shell)c=claim==null?null:Component.translatable("guide.frontier.remote");
            else if(!level.shouldTickBlocksAt(pos))c=Component.translatable("guide.frontier.idle");
            else c=switch(be){
                case PlantEntity plant->GuideStatus.plant(plant);
                case LineEntity line->GuideStatus.line(line);
                case DrillEntity drill->drill.status();
                case GridEntity grid->grid.status();
                case LaunchPad pad->pad.status();
                case DispatchBoard board->status(board);
                case TrialBench bench->Component.translatable(bench.getBlockState().getValue(TrialBlock.LIT)?
                    "guide.frontier.bench_active":"guide.frontier.bench");
                default->null;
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
