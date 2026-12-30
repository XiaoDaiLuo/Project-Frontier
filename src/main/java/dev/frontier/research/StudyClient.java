package dev.frontier.research;

import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;

/** Single local player, single outstanding request. Private to the client distribution. */
@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class StudyClient {
    private StudyClient(){}
    private static LocalPlayer player;
    private static UUID team;
    private static StudyState.Values snapshot;
    private static long pending;
    private static int requested,received;
    private static void clear(){
        snapshot=null;pending=0;player=null;team=null;
    }
    @SubscribeEvent public static void leave(ClientPlayerNetworkEvent.LoggingOut event){clear();}
    @SubscribeEvent public static void join(ClientPlayerNetworkEvent.LoggingIn event){clear();}
    @SubscribeEvent public static void tick(ClientTickEvent.Post event){if(player!=null)current();}
    private static UUID self(){
        try{
            var api=dev.ftb.mods.ftbteams.api.FTBTeamsAPI.api();
            if(!api.isClientManagerLoaded())return null;
            var manager=api.getClientManager();
            return manager.isValid()?manager.selfTeam().getId():null;
        }catch(RuntimeException|LinkageError notReady){return null;}
    }
    private static LocalPlayer viewer(){
        var mc=Minecraft.getInstance();
        if(mc.getConnection()==null||mc.level==null)return null;
        var p=mc.player;
        return p!=null&&p.isAlive()&&!p.isSpectator()&&!p.isRemoved()?p:null;
    }
    private static boolean valid(LocalPlayer p){
        return p!=null&&p==player&&team!=null&&team.equals(self());
    }
    static StudyState.Values current(){
        var mc=Minecraft.getInstance();
        if(mc==null||!mc.isSameThread()||player==null)return null;
        var p=viewer();
        if(!valid(p)){clear();return null;}
        if(p.tickCount-received>=StudyState.TTL)snapshot=null;
        if(p.tickCount-requested>=StudyState.TTL)clear();
        return snapshot;
    }
    static void request(){
        var mc=Minecraft.getInstance();
        if(mc==null||!mc.isSameThread())return;
        var p=viewer();
        if(p==null){clear();return;}
        if(valid(p)){
            int interval=pending!=0?40:20;
            if(p.tickCount-requested<interval)return;
        }else clear();
        UUID current=self();
        if(current==null)return;
        player=p;team=current;
        pending=ThreadLocalRandom.current().nextLong(1,Long.MAX_VALUE);requested=p.tickCount;
        PacketDistributor.sendToServer(new StudyState.Query(pending));
    }
    static void receive(long ticket,UUID owner,byte[] body){
        if(ticket==0){clear();return;}
        if(ticket!=pending)return;
        var p=viewer();
        if(!valid(p)||!team.equals(owner)||p.tickCount-requested>=StudyState.TTL){clear();return;}
        pending=0;received=p.tickCount;snapshot=StudyState.Bill.decode(body);
    }
}
