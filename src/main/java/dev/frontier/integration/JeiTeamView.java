package dev.frontier.integration;

import dev.frontier.research.StudyState;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;

/** One explicit opt-in per open recipe book. No link to JEI classes or cached team data here. */
@EventBusSubscriber(modid="frontier", value=Dist.CLIENT)
public final class JeiTeamView {
    private static Screen owner;
    private JeiTeamView() {}

    @SubscribeEvent public static void close(ScreenEvent.Closing event) {
        if (event.getScreen()==owner) reset();
    }
    @SubscribeEvent public static void leave(ClientPlayerNetworkEvent.LoggingOut event) { reset(); }
    static void reset() { owner=null; }
    static void toggle() {
        var mc=Minecraft.getInstance();
        if (mc.screen==owner || mc.player==null || mc.level==null || mc.getConnection()==null) reset();
        else {
            owner=mc.screen;
            StudyState.request();
        }
    }

    record View(boolean selected, boolean ready, Set<String> grants, Map<String,Integer> paid) {}
    private static final View BASE=new View(false,false,Set.of(),Map.of());
    private static final View WAIT=new View(true,false,Set.of(),Map.of());
    static View current() {
        if (owner==null || owner!=Minecraft.getInstance().screen) return BASE;
        StudyState.request(); // Rate-limited by StudyState. Only queried while viewing a relevant card.
        return StudyState.ready() ? new View(true,true,StudyState.unlocks(),StudyState.paid()) : WAIT;
    }
}
