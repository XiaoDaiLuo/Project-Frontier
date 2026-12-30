package dev.frontier.integration;

import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderFrameEvent;

/** DH 3.4/3.5 select its pass before Iris 1.8's BeforeRender callback.
 * Prime the split-pass flag on world entry for the bundled pack only.
 * Iris retains control on subsequent frames, including shader changes.
 */
@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class TerrainPass {
    private static boolean inWorld;
    private static boolean unavailable;
    private static int entryFrames;
    @SubscribeEvent public static void frame(RenderFrameEvent.Pre event){
        if(Minecraft.getInstance().level==null){inWorld=false;return;}
        if(inWorld&&entryFrames>0){
            validateFirstTexture();entryFrames--;
        }
        if(inWorld||unavailable)return;
        inWorld=true;
        if(!ModList.get().isLoaded("distanthorizons")||!ModList.get().isLoaded("iris"))return;
        try{Bridge.enter();}
        catch(LinkageError ex){
            unavailable=true;
            com.mojang.logging.LogUtils.getLogger().warn("No split-pass preflight for this Iris/DH version",ex);
        }
    }
    // Iris draws the sky before a world texture has been bound. Menus can leave
    // a deleted GL handle in slot zero. Clear only a demonstrably stale name.
    private static void validateFirstTexture(){
        int id=com.mojang.blaze3d.systems.RenderSystem.getShaderTexture(0);
        if(id!=0&&!org.lwjgl.opengl.GL11.glIsTexture(id)){
            com.mojang.blaze3d.systems.RenderSystem.setShaderTexture(0,0);
            com.mojang.logging.LogUtils.getLogger().debug("Cleared released loading-screen texture {}",id);
        }
    }
    private static final class Bridge {
        static void enter(){
            var proxy=com.seibel.distanthorizons.api.DhApi.Delayed.renderProxy;
            if(proxy==null)return;
            var iris=net.irisshaders.iris.api.v0.IrisApi.getInstance();
            if(iris==null||!iris.getConfig().areShadersEnabled())return;
            if(!"ComplementaryReimagined_r5.10.1.zip".equals(net.irisshaders.iris.Iris.getCurrentPackName()))return;
            validateFirstTexture();
            entryFrames=24;
            if(!proxy.getDeferTransparentRendering()){
                proxy.setDeferTransparentRendering(true);
                com.mojang.logging.LogUtils.getLogger().info("Primed separate LOD transparency on world entry");
            }
        }
    }
}
