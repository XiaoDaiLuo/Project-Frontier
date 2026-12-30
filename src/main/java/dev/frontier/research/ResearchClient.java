package dev.frontier.research;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.network.PacketDistributor;

public final class ResearchClient {
    private ResearchClient(){}
    static void install(IEventBus bus){
        bus.addListener(ResearchClient::screens);
        bus.addListener((net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event)->{
            if(net.neoforged.fml.ModList.get().isLoaded("ftblibrary"))event.enqueueWork(()->Sidebar.exclude());
        });
    }
    private static final class Sidebar {
        static void exclude(){
            dev.ftb.mods.ftblibrary.api.client.FTBLibraryClientApi.get()
                    .addSidebarScreenBlacklist(ResearchScreen.class.getName());
        }
    }
    private static void screens(RegisterMenuScreensEvent event){event.register(Research.MENU.get(),ResearchScreen::new);}
    /** Server supplies the team view. This request can never attach to an arbitrary position. */
    public static void open(String code){
        var node=ResearchRules.find(code);
        int index=node==null?-1:ResearchRules.ALL.indexOf(node);
        PacketDistributor.sendToServer(new ResearchMenu.Input(-1,0,0,BenchActions.Command.OPEN.ordinal(),index,0,0,0,0));
    }
}
