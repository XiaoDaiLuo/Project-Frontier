package dev.frontier.sky;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.blockentity.BeaconRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;

/** Three inclined, concentric paths. No server entities and no per-tick animation packets. */
@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class SkyRenderer implements BlockEntityRenderer<SkyCore> {
    private static final ModelResourceLocation SAIL = ModelResourceLocation.standalone(ResourceLocation.parse("frontier:block/sky_sail"));
    static final int[] RADIUS={15,26,38}, ALTITUDE={65,72,79}, PERIOD={800,-1200,1800}, TILT={20,-19,23};
    @SubscribeEvent public static void models(ModelEvent.RegisterAdditional e) { e.register(SAIL); }
    @SubscribeEvent public static void renderers(EntityRenderersEvent.RegisterRenderers e) {
        e.registerBlockEntityRenderer(Sky.CORE.get(),ctx -> new SkyRenderer());
    }
    @SubscribeEvent public static void menus(RegisterMenuScreensEvent e) { e.register(Sky.MENU.get(),SkyScreen::new); }
    @Override public int getViewDistance() { return 240; }
    @Override public boolean shouldRenderOffScreen(SkyCore c) { return true; }
    @Override public boolean shouldRender(SkyCore c,Vec3 eye) {
        return c.getLevel()!=null && c.tier()>=4 && (c.lit() || c.rounds()>0)
            && getRenderBoundingBox(c).distanceToSqr(eye)<224*224;
    }
    @Override public AABB getRenderBoundingBox(SkyCore c) {
        return new AABB(c.getBlockPos()).inflate(42,0,42).expandTowards(0,98,0);
    }
    private static float fraction(double v) { return (float)(v-Math.floor(v)); }
    private static float ease(float t) { return t*t*(3-2*t); }

    @Override public void render(SkyCore c,float partial,PoseStack poses,MultiBufferSource buffers,int packed,int overlay) {
        var w=c.getLevel();
        if (w==null) return;
        long now=w.getGameTime();
        double time=now+(double)partial;
        int count=c.rounds();
        float age=c.lastLaunch()<0?999:(float)(time-c.lastLaunch());
        if (c.lit()) {
            float pulse=.045f*Mth.sin(fraction(time/65)*Mth.TWO_PI);
            BeaconRenderer.renderBeaconBeam(poses,buffers,BeaconRenderer.BEAM_LOCATION,partial,1,now,1,43,
                c.tier()==5 ? 0xffffba50 : 0xff58e8c3,.17f+pulse,.52f+pulse*2);
            if (age>=0 && age<100 && count>0) {
                float decay=1-ease(age/100);
                BeaconRenderer.renderBeaconBeam(poses,buffers,BeaconRenderer.BEAM_LOCATION,partial,1,now,57,
                    6+Math.min(16,(int)(age*.5f)),0xffa7fcff,.14f*decay,.70f*decay);
            }
        }
        var mc=Minecraft.getInstance();
        var model=mc.getModelManager().getModel(SAIL);
        var renderer=mc.getBlockRenderer().getModelRenderer();
        var atlas=buffers.getBuffer(Sheets.cutoutBlockSheet());
        var state=c.getBlockState();
        poses.pushPose();
        poses.translate(.5,0,.5);
        // Rotating lamps point upward along the open 7-wide beam shaft.
        if (c.lit()) {
            var skin=Sky.block(c.tier()==5 ? "sky_sun":"sky_flux").defaultBlockState();
            var lamp=mc.getBlockRenderer().getBlockModel(skin);
            for (int i=0;i<15;i++) {
                float step=fraction(time/172+i/15.0);
                float size=(.20f+.28f*Mth.sin(step*Mth.PI));
                poses.pushPose();
                poses.mulPose(Axis.YP.rotationDegrees(720*step+120*(i%3)));
                poses.translate(1.45,2+step*41,0);
                poses.mulPose(Axis.XP.rotationDegrees(45));
                poses.scale(size,size*1.5f,size);
                poses.translate(-.5,-.5,-.5);
                renderer.renderModel(poses.last(),atlas,skin,lamp,1,1,1,LightTexture.FULL_BRIGHT,OverlayTexture.NO_OVERLAY);
                poses.popPose();
            }
        }
        if (c.lit()) {
            // Only a completed eight-sail orbit lights up. The beacons follow
            // the same inclined plane and angular speed as their collectors.
            // Reuse the ordinary cutout batch for Iris and the vanilla renderer.
            int unlocked=count/8;
            if (count%8==0 && age>=0 && age<128) --unlocked;
            for (int n=0;n<unlocked;n++) {
                var lens=Sky.block(n==0 ? "sky_beacon" : n==1 ? "sky_flux":"sky_sun").defaultBlockState();
                var lamp=mc.getBlockRenderer().getBlockModel(lens);
                float phase=fraction(time/PERIOD[n])*360;
                int segments=3+n;
                float length=RADIUS[n]*.37f/segments;
                poses.pushPose();
                poses.translate(0,ALTITUDE[n],0);
                poses.mulPose(Axis.YP.rotationDegrees(n*61));
                poses.mulPose(Axis.ZP.rotationDegrees(TILT[n]));
                poses.mulPose(Axis.YP.rotationDegrees(phase));
                for(int slot=0;slot<8;slot++)for(int j=0;j<segments;j++){
                    float along=(j+.5f)/segments;
                    float angle=slot*45+8+along*29;
                    float fade=n==1?along:1-along;
                    float arc=.22f+.17f*fade;
                    poses.pushPose();
                    poses.mulPose(Axis.YP.rotationDegrees(angle));
                    poses.translate(0,0,RADIUS[n]);
                    poses.scale(length*(.58f+.24f*fade),arc,arc);
                    poses.translate(-.5,-.5,-.5);
                    renderer.renderModel(poses.last(),atlas,lens,lamp,
                        n==1?.70f:n==0?.80f:1f,n==2?.91f:1f,n==2?.74f:1f,LightTexture.FULL_BRIGHT,OverlayTexture.NO_OVERLAY);
                    poses.popPose();
                }
                poses.popPose();
            }
        }
        for (int i=0;i<count;i++) {
            int ring=i/8;
            float t=i+1==count ? Mth.clamp(age/128f,0,1):1;
            float ascent=ease(Math.min(t*2.4f,1));
            float spread=ease(Mth.clamp((t-.21f)/.79f,0,1));
            float angle=fraction(time/PERIOD[ring]+i/8.0)*360;
            float tilt=TILT[ring]*spread;
            float unfold=ease(Math.min(1,t*1.8f));
            poses.pushPose();
            poses.translate(0,57.8+(ALTITUDE[ring]-57.8)*ascent,0);
            poses.mulPose(Axis.YP.rotationDegrees(ring*61));
            poses.mulPose(Axis.ZP.rotationDegrees(tilt));
            poses.mulPose(Axis.YP.rotationDegrees(angle-72*(1-spread)));
            poses.translate(0,0,RADIUS[ring]*spread);
            poses.mulPose(Axis.XP.rotationDegrees(-38+ring*6+10*Mth.cos(fraction(time/720+i/8.0)*Mth.TWO_PI)));
            poses.mulPose(Axis.ZP.rotationDegrees(72*(1-unfold)));
            float size=1.4f+ring*.35f+unfold*.86f+spread*(.25f+ring*.14f);
            poses.scale(size*(.2f+.8f*unfold),size,size);
            poses.translate(-.5,-.5,-.5);
            renderer.renderModel(poses.last(),atlas,state,model,1,1,1,LightTexture.pack(13,15),OverlayTexture.NO_OVERLAY);
            poses.popPose();
        }
        poses.popPose();
    }
}
