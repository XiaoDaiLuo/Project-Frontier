package dev.frontier.grid;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.RegisterMenuScreensEvent;
import net.neoforged.neoforge.common.NeoForge;

final class GridClient {
    private GridClient() {}

    static void install(IEventBus bus) {
        bus.addListener(GridClient::renderers);
        bus.addListener(GridClient::screens);
        NeoForge.EVENT_BUS.addListener(LaunchRenderer::placement);
        NeoForge.EVENT_BUS.addListener(GridProjection::render);
        NeoForge.EVENT_BUS.addListener(GridProjection::pole);
        NeoForge.EVENT_BUS.addListener(WireRenderer::preview);
    }

    static void refreshSection(WireNode node) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level != node.getLevel() || node.isRemoved()) return;
        var pos = node.getBlockPos();
        mc.levelRenderer.setSectionDirty(pos.getX() >> 4, pos.getY() >> 4, pos.getZ() >> 4);
    }

    private static void renderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(Grid.NODES.get(), ctx -> new WireRenderer());
        event.registerBlockEntityRenderer(Grid.UNITS.get(), ctx -> new Rotor());
        event.registerBlockEntityRenderer(Grid.PAD_ENTITY.get(), ctx -> new LaunchRenderer());
    }

    private static void screens(RegisterMenuScreensEvent event) {
        event.register(Grid.PANEL.get(), GridScreen::new);
    }

    // The machine chassis is baked into the chunk. Only the visible rotor is animated.
    private static final class Rotor extends dev.frontier.industry.MillRenderer<PowerUnit> {
        private static final ResourceLocation BLADES = Grid.id("textures/entity/grid_rotor.png");
        @Override public boolean shouldRender(PowerUnit unit, Vec3 eye) {
            return super.shouldRender(unit,eye) || unit.kind == Grid.Kind.WIND && Vec3.atCenterOf(unit.getBlockPos()).closerThan(eye, 48);
        }
        @Override public void render(PowerUnit unit, float partial, PoseStack poses, MultiBufferSource buffers, int light, int overlay) {
            if(dev.frontier.industry.Mill.formed(unit.getBlockState())) {super.render(unit,partial,poses,buffers,light,overlay);return;}
            if (unit.kind != Grid.Kind.WIND || unit.getLevel() == null) return;
            var state = unit.getBlockState();
            float time = (unit.getLevel().getGameTime() % 60 + partial);
            float angle = (state.getValue(GridBlock.ACTIVE) ? time * 6 : 0) + unit.phase % 90;
            VertexConsumer out = buffers.getBuffer(RenderType.entityCutoutNoCull(BLADES));
            poses.pushPose();
            poses.translate(.5, .5, .5);
            poses.mulPose(Axis.YP.rotationDegrees(180 - state.getValue(GridBlock.FACING).toYRot()));
            poses.translate(0, 0, -.409);
            poses.mulPose(Axis.ZP.rotationDegrees(angle));
            PoseStack.Pose pose = poses.last();
            point(out, pose, -.395f, -.395f, 1, 1, light);
            point(out, pose, -.395f,  .395f, 1, 0, light);
            point(out, pose,  .395f,  .395f, 0, 0, light);
            point(out, pose,  .395f, -.395f, 0, 1, light);
            poses.popPose();
        }
        private static void point(VertexConsumer out, PoseStack.Pose pose, float x, float y, float u, float v, int light) {
            out.addVertex(pose, x, y, 0).setColor(0xffffffff).setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, 0, 0, -1);
        }
    }
}
