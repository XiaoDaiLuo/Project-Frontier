package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import java.util.Locale;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/**
 * Mirrors a team's finished studies into hidden vanilla advancements, so the quest book can
 * tick its research entries. The industry ledger stays the only source of truth: a player who
 * changes team loses the marks the new team has not earned.
 */
final class StudyAwards {
    private static final int PERIOD=40;
    private StudyAwards(){}
    static void init(){NeoForge.EVENT_BUS.addListener(StudyAwards::tick);}
    private static void tick(PlayerTickEvent.Post event){
        if(!(event.getEntity() instanceof ServerPlayer p)||(p.tickCount+p.getId())%PERIOD!=0)return;
        var team=IndustryLedger.team(p);
        if(team==null)return;
        for(var node:ResearchRules.ALL){
            var mark=p.server.getAdvancements().get(ResourceLocation.fromNamespaceAndPath("frontier",
                    "study/"+node.code().toLowerCase(Locale.ROOT)));
            if(mark==null)continue;
            boolean earned=IndustryLedger.unlocked(p.server,team,node.code());
            if(earned==p.getAdvancements().getOrStartProgress(mark).isDone())continue;
            if(earned)p.getAdvancements().award(mark,"done");
            else p.getAdvancements().revoke(mark,"done");
        }
    }
}
