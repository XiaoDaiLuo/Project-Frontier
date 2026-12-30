package dev.frontier.questnav;

import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

/** Keep the optional FTB client classes out of common and server class loading. */
@EventBusSubscriber(modid="frontier", value=Dist.CLIENT)
public final class QuestNavigation {
    private QuestNavigation() {}

    @SubscribeEvent public static void setup(FMLClientSetupEvent event) {
        var mods = ModList.get();
        if (mods.isLoaded("ftbquests") && mods.isLoaded("ftblibrary"))
            event.enqueueWork(ResearchLink::install);
    }
}
