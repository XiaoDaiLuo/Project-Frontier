package dev.frontier.tech;

import dev.frontier.core.IndustryLedger;
import dev.frontier.industry.Mill;
import dev.frontier.industry.PanelMenu;
import dev.frontier.industry.PlantBlock;
import dev.frontier.industry.PlantEntity;
import dev.frontier.remote.RemoteWorks;
import dev.frontier.remote.Shell;
import dev.frontier.tech.Roster.Observation;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** One session per open machine console. A remote operation can only forget a saved roster entry. */
public final class Commissioning {
    public record Reading(String product, String state, int watts, double batchesPerMinute, boolean running) {}

    private record Report(int window, CompoundTag data) implements CustomPacketPayload {
        static final Type<Report> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","commission_report"));
        static final StreamCodec<RegistryFriendlyByteBuf,Report> CODEC=StreamCodec.of(
                (b,m)->{b.writeInt(m.window);b.writeNbt(m.data);},b->new Report(b.readInt(),b.readNbt()));
        public Type<Report> type(){return ID;}
    }
    private record Forget(int window, UUID token, int row) implements CustomPacketPayload {
        static final Type<Forget> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","commission_remove"));
        static final StreamCodec<RegistryFriendlyByteBuf,Forget> CODEC=StreamCodec.of(
                (b,m)->{b.writeInt(m.window);b.writeUUID(m.token);b.writeByte(m.row);},
                b->new Forget(b.readInt(),b.readUUID(),b.readUnsignedByte()));
        public Type<Forget> type(){return ID;}
    }
    static void network(RegisterPayloadHandlersEvent event) {
        var reg=event.registrar("1");
        reg.playToClient(Report.ID,Report.CODEC,(m,ctx)->{
            if(m.data!=null && ctx.player().containerMenu instanceof PanelMenu panel && m.window==panel.containerId)
                panel.board.view=m.data;
        });
        reg.playToServer(Forget.ID,Forget.CODEC,(m,ctx)->{
            if(ctx.player() instanceof ServerPlayer p && p.containerMenu instanceof PanelMenu panel && m.window==panel.containerId)
                panel.forget(p,m.token,m.row);
        });
    }

    private CompoundTag view;
    private Roster snapshot;
    /** Client display data only. Never contains the underlying team index or inaccessible positions. */
    public CompoundTag view(){return view;}
    void clear(){view=null;}
    void forget(int window,int row){
        if(view!=null && view.hasUUID("Token"))
            PacketDistributor.sendToServer(new Forget(window,view.getUUID("Token"),row));
    }

    private static Observation inspect(ServerPlayer p,UUID team,String group,String dimension,CompoundTag entry) {
        if(!dimension.equals(entry.getString("Level")) || !entry.contains("At"))return Observation.UNKNOWN;
        var pos=BlockPos.of(entry.getLong("At"));
        var level=p.serverLevel();
        // Check the ledger before consulting a chunk. A sleeping or frozen shell is still a registration.
        if(RemoteWorks.managed(level,pos)){
            var value=RemoteWorks.reading(p,pos,group);
            return value==null?Observation.UNKNOWN:new Observation(false,true,value);
        }
        if(!level.shouldTickBlocksAt(pos) || !IndustryLedger.owns(level,pos,team))return Observation.UNKNOWN;
        var chunk=level.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4);
        if(chunk==null)return Observation.UNKNOWN;
        var state=chunk.getBlockState(pos);
        if(!Mill.permits(p,pos,state))return Observation.UNKNOWN;
        var be=chunk.getBlockEntities().get(pos);
        if(be instanceof Shell)return Observation.UNKNOWN;
        if(!(state.getBlock() instanceof PlantBlock block))return Observation.REPLACED;
        if(be instanceof PlantEntity other && other.binding().team()!=null && !IndustryLedger.same(team,other.binding().team()))
            return Observation.UNKNOWN;
        if(!group.equals(Technology.scale(block.key)))return Observation.REPLACED;
        if(!(be instanceof PlantEntity plant) || !plant.binding().canManageInventory(p)
                || !plant.binding().claimed() || !plant.binding().territory()
                || !plant.integrity().ready(level))return Observation.UNKNOWN;
        return new Observation(false,false,plant.reading());
    }

    /** Called only from a still-valid menu. No target address or team comes from the client. */
    public boolean use(ServerPlayer player, PlantEntity unit, boolean toggle, UUID token, int row) {
        var level=player.serverLevel();
        var server=level.getServer();
        var binding=unit.binding();
        String group=Technology.scale(unit.key);
        if(group.isEmpty()||!binding.claimed()||!binding.territory()||!binding.canManageInventory(player)
                ||RemoteWorks.managed(level,unit.getBlockPos())||!unit.integrity().ready(level))return false;
        int slots=0;
        for(int i=3;i>0;i--)if(IndustryLedger.unlocked(server,binding.team(),group+i)){slots=2<<i;break;}
        if(slots==0)return false;
        var team=IndustryLedger.holder(binding.team());
        boolean manager=IndustryLedger.manager(player,team);
        var index=IndustryLedger.global(server,"commissioning");
        String rosterKey=team+"/"+binding.epoch()+"/"+group;
        var entries=index.getCompound(rosterKey);
        String dimension=level.dimension().location().toString();
        String key=dimension+"/"+unit.getBlockPos().asLong();
        String message="";
        boolean success=true;
        if(token!=null){
            success=manager && snapshot!=null && snapshot.remove(entries,token,row);
            message=success?"已移出统计表，机器没有改动":"没有权限，或记录刚更新过，请刷新后重试";
        }
        // Reconcile before checking capacity, including when called directly from the add button.
        long now=level.getGameTime();
        snapshot=new Roster(entries,slots,now,e->inspect(player,team,group,dimension,e));
        if(toggle){
            if(!manager){success=false;message="要队伍管理员才能列入或移出";}
            else if(entries.contains(key)){snapshot.detach(key);message="本机已移出统计表，照常工作";}
            else if(unit.copyProcessKey().isEmpty()){success=false;message="请先在这台机器上固定工艺";}
            else if(snapshot.add(dimension,unit.getBlockPos().asLong(),now,unit.reading()))message="本机已列入统计";
            else{success=false;message="统计表满了，可以先移出旧机器";}
        }
        if(entries.isEmpty())index.remove(rosterKey);else index.put(rosterKey,entries);
        IndustryLedger.dirty(server);
        var report=snapshot.report(group,manager,now);
        report.putString("Message",message);
        report.putBoolean("Error",!success);
        PacketDistributor.sendToPlayer(player,new Report(player.containerMenu.containerId,report));
        return success;
    }
}
