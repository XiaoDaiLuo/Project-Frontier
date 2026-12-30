package dev.frontier.industry;

import dev.frontier.sky.ClientChunks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.*;

@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class SurveyMarker {
    private static SurveyMenu.Row pin;
    private static ResourceKey<Level> dimension;
    private static long until;
    static void mark(SurveyMenu.Row target){
        var level=Minecraft.getInstance().level;
        if(level==null)return;
        dimension=level.dimension();until=level.getGameTime()+1200;pin=target;
    }
    static void clear(){dimension=null;pin=null;}
    @SubscribeEvent public static void leave(ClientPlayerNetworkEvent.LoggingOut event){clear();}
    private static boolean visible(Minecraft m){
        if(pin==null)return false;
        if(m.level==null||m.player==null||dimension!=m.level.dimension()||until<=m.level.getGameTime()){
            clear();return false;
        }
        return m.screen==null&&!m.options.hideGui;
    }
    @SubscribeEvent public static void outline(RenderLevelStageEvent e){
        if(e.getStage()!=RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES)return;
        var mc=Minecraft.getInstance();
        if(!visible(mc)||!ClientChunks.loaded(mc.level,pin.pos()))return;
        var camera=e.getCamera().getPosition();
        if(!e.getFrustum().isVisible(new AABB(pin.pos()).inflate(.1)))return;
        var src=mc.renderBuffers().bufferSource();var type=RenderType.lines();
        LevelRenderer.renderLineBox(e.getPoseStack(),src.getBuffer(type),
            new AABB(pin.pos()).inflate(.035).move(-camera.x,-camera.y,-camera.z),1,.68f,.2f,1);
        src.endBatch(type);
    }
    @SubscribeEvent public static void hud(RenderGuiEvent.Post event){
        var mc=Minecraft.getInstance();
        if(!visible(mc))return;
        var g=event.getGuiGraphics();
        var dp=pin.pos().getCenter().subtract(mc.player.position());
        var angle=Mth.wrapDegrees(Math.toDegrees(Math.atan2(-dp.x,dp.z))-mc.player.getYRot());
        int rise=pin.pos().getY()-mc.player.blockPosition().getY();
        String heading=dp.horizontalDistance()<1.6?"近旁":Math.abs(angle)>155?"身后":angle<-15?"向左":angle>15?"向右":"前方";
        var name=BuiltInRegistries.BLOCK.byId(pin.block()).getName().getString();
        String text=name+"  ·  "+heading+" "+Math.round(dp.horizontalDistance())+" m"+(rise==0?"":rise>0?"  上 "+rise:"  下 "+(-rise));
        int width=mc.font.width(text)+16,x=(g.guiWidth()-width)/2,y=g.guiHeight()-(FieldPlan.visible()?115:84);
        dev.frontier.client.FrontierUi.hud(g,x,y,width,16);
        g.fill(x+2,y+3,x+4,y+13,0xffffb957);
        g.drawString(mc.font,text,x+8,y+4,0xffffecd1,false);
    }
}
