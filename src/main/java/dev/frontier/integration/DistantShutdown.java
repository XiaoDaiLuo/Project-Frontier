package dev.frontier.integration;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;

/** DH closes its world during ServerStoppingEvent, before vanilla disconnects players.
 * Stop new reads first. Vanilla can still save, send the shutdown notice and disconnect.
 */
@EventBusSubscriber(modid="frontier",value=Dist.DEDICATED_SERVER)
public final class DistantShutdown {
    private DistantShutdown(){}

    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public static void stopping(ServerStoppingEvent event){
        var server=event.getServer();
        if(!server.isDedicatedServer()||!ModList.get().isLoaded("distanthorizons"))return;
        var players=server.getPlayerList();
        if(players==null)return;
        for(var player:players.getPlayers()){
            if(player==null||player instanceof FakePlayer||player.hasDisconnected()||player.connection==null)continue;
            var connection=player.connection.getConnection();
            if(connection!=null&&connection.isConnected()&&!connection.isMemoryConnection())connection.setReadOnly();
        }
    }
}
