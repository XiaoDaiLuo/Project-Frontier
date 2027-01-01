package dev.frontier.grid;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

/** Solid, light-mapped cable mesh, drawn through the ordinary entity pipeline.
 * No global render-state changes, handwriting into a framebuffer or line-width
 * assumptions. The exact same geometry is used for the live placement preview. */
final class WireRenderer implements BlockEntityRenderer<WireNode> {
    private static final ResourceLocation LEAD = ResourceLocation.fromNamespaceAndPath(Grid.ID, "textures/entity/grid_lead.png");
    private static final int VALID = 0xff52ffd4, INVALID = 0xffff6440, HOVER = 0xffffbc68;

    @Override public int getViewDistance() { return 120; }

    @Override public boolean shouldRenderOffScreen(WireNode node) {
        // A span may cross the frustum even if neither endpoint section does.
        // A short lead wholly within its own section uses ordinary chunk culling.
        return node.kind.relay() || node.spansSections;
    }

    @Override public AABB getRenderBoundingBox(WireNode node) {
        if (node.leadBounds != null) return node.leadBounds;
        AABB box = new AABB(node.getBlockPos());
        for (BlockPos pos : node.links) box = box.minmax(new AABB(pos));
        node.leadBounds = box.expandTowards(0, 3, 0).expandTowards(0, -2.5, 0);
        return node.leadBounds;
    }

    @Override public void render(WireNode node, float partial, PoseStack poses, MultiBufferSource buffers, int light, int overlay) {
        Level level = node.getLevel();
        if (level == null || node.links.isEmpty()) return;
        Minecraft client = Minecraft.getInstance();
        Vec3 camera = client.gameRenderer.getMainCamera().getPosition();
        Vec3 origin = Vec3.atLowerCornerOf(node.getBlockPos());
        Vec3 start = node.anchor().subtract(origin);
        VertexConsumer out = null;
        for (BlockPos linked : node.links) {
            WireNode target = WireNode.nodeAt(level, linked);
            if (target == null || !target.links.contains(node.getBlockPos())) continue;
            // Select the nearer end, avoiding double geometry and popping when
            // the start chunk is behind the camera or near the view distance.
            double near = node.getBlockPos().distToCenterSqr(camera);
            double far = linked.distToCenterSqr(camera);
            if (near > far || near == far && node.getBlockPos().compareTo(linked) >= 0) continue;
            if (out == null) out = buffers.getBuffer(RenderType.entityCutoutNoCull(LEAD));
            Vec3 end = target.anchor().subtract(origin);
            boolean trunks = node.kind == Grid.Kind.TOWER && target.kind == Grid.Kind.TOWER;
            boolean thick = node.kind != Grid.Kind.TAP && target.kind != Grid.Kind.TAP;
            int distant = LevelRenderer.getLightColor(level, linked);
            int color = node.mode == WireNode.ISOLATE || target.mode == WireNode.ISOLATE ? 0xff945445
                : thick ? 0xff536774 : 0xff48505a;
            if (trunks) {
                for (int sign = -1; sign <= 1; sign += 2) {
                    Vec3 a = start.relative(node.facing.getClockWise(), sign * .365).add(0, -.245, 0);
                    int orientation = node.facing == target.facing.getOpposite() ? -sign : sign;
                    Vec3 b = end.relative(target.facing.getClockWise(), orientation * .365).add(0, -.245, 0);
                    span(out, poses.last(), a, b, .048f, 2.2, color, light, distant, near > 2500);
                }
            } else {
                span(out, poses.last(), start, end, thick ? .052f : .036f,
                    node.kind.terminal() && target.kind.terminal() ? .2 : 1.1, color, light, distant, near > 2500);
            }
        }

    }

    /** Draw just the user's current selection once. This remains visible when the
     * origin is behind the camera, without polling every terminal for held items. */
    static void preview(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) return;
        Minecraft client = Minecraft.getInstance();
        Level level = client.level;
        if (level == null || client.player == null || client.player.isSpectator() || client.options.hideGui) return;
        BlockPos selected = Spool.selected(client.player.getMainHandItem(), level);
        if (selected == null) selected = Spool.selected(client.player.getOffhandItem(), level);
        if (selected == null) return;
        WireNode node = WireNode.nodeAt(level, selected);
        if (node == null || selected.distToCenterSqr(event.getCamera().getPosition()) > 120 * 120) return;
        Vec3 origin = Vec3.atLowerCornerOf(selected);
        Vec3 start = node.anchor().subtract(origin);
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        Vec3 end = client.player.getEyePosition(partial).add(0, -.43, 0).subtract(origin);
        int tint = end.distanceTo(start) > node.kind.range() + 1 ? INVALID : HOVER;
        if (client.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = PylonColumn.root(hit.getBlockPos(), level.getBlockState(hit.getBlockPos()));
            WireNode target = WireNode.nodeAt(level, pos);
            if (target != null && target != node) {
                end = target.anchor().subtract(origin);
                boolean cut = client.player.isShiftKeyDown();
                // Automatic long-distance routing no longer locks the endpoints.
                // Show the physical and material checks here. The server checks ownership.
                boolean valid = cut
                    ? node.links.contains(pos) && target.links.contains(selected) : !node.links.contains(pos)
                    && !target.links.contains(selected)
                    && WireNode.within(node, target) && node.links.size() < node.kind.maxLinks()
                    && target.links.size() < target.kind.maxLinks()
                    && (client.player.isCreative() || WireBook.available(client.player, WireBook.source(client.player)) > 0);
                tint = !valid ? INVALID : cut ? HOVER : VALID;
            }
        }
        Vec3 offset = origin.subtract(event.getCamera().getPosition());
        PoseStack poses = event.getPoseStack();
        poses.pushPose();
        poses.translate(offset.x, offset.y, offset.z);
        VertexConsumer out = client.renderBuffers().bufferSource().getBuffer(RenderType.entityCutoutNoCull(LEAD));
        span(out, poses.last(), start, end, .029f, .2, tint, LightTexture.FULL_BRIGHT, LightTexture.FULL_BRIGHT, false);
        poses.popPose();
    }

    static void span(VertexConsumer out, PoseStack.Pose pose, Vec3 a, Vec3 b, float radius,
            double maxSag, int color, int lightA, int lightB, boolean reduced) {
        Vec3 delta = b.subtract(a);
        double length = delta.length();
        if (length < .01) return;
        double horizontal = delta.horizontalDistance();
        Vec3 side = horizontal < .01 ? new Vec3(1, 0, 0) : new Vec3(-delta.z / horizontal, 0, delta.x / horizontal);
        Vec3 up = side.cross(delta).normalize();
        int pieces = Mth.clamp((int)(horizontal * (reduced ? .23 : .60)), 2, reduced ? 8 : 20);
        float sag = (float)Math.min(maxSag, horizontal * .035);
        float x0 = (float)a.x, y0 = (float)a.y, z0 = (float)a.z;
        int l0 = lightA;
        for (int k = 1; k <= pieces; k++) {
            float t = (float)k / pieces;
            float x1 = (float)(a.x + delta.x * t);
            float y1 = (float)(a.y + delta.y * t) - sag * 4 * t * (1 - t);
            float z1 = (float)(a.z + delta.z * t);
            int l1 = LightTexture.pack(Math.round(Mth.lerp(t, LightTexture.block(lightA), LightTexture.block(lightB))),
                Math.round(Mth.lerp(t, LightTexture.sky(lightA), LightTexture.sky(lightB))));
            for (int j = 0; j < 4; j++) {
                // The four faces use symmetric cross sections, including for vertical links.
                Vec3 axis = (j & 1) == 0 ? up : side;
                Vec3 flank = (j & 1) == 0 ? side : up;
                float sign = j < 2 ? 1 : -1;
                float nx = (float)axis.x * sign, ny = (float)axis.y * sign, nz = (float)axis.z * sign;
                float winding = (j & 1) == 0 ? -sign : sign;
                float sx = (float)flank.x * winding, sy = (float)flank.y * winding, sz = (float)flank.z * winding;
                float ax = (nx + sx) * radius, ay = (ny + sy) * radius, az = (nz + sz) * radius;
                float bx = (nx - sx) * radius, by = (ny - sy) * radius, bz = (nz - sz) * radius;
                vertex(out, pose, x0+ax, y0+ay, z0+az, 0, 0, color, l0, nx, ny, nz);
                vertex(out, pose, x0+bx, y0+by, z0+bz, 1, 0, color, l0, nx, ny, nz);
                vertex(out, pose, x1+bx, y1+by, z1+bz, 1, 1, color, l1, nx, ny, nz);
                vertex(out, pose, x1+ax, y1+ay, z1+az, 0, 1, color, l1, nx, ny, nz);
            }
            x0 = x1;
            y0 = y1;
            z0 = z1;
            l0 = l1;
        }
    }

    private static void vertex(VertexConsumer out, PoseStack.Pose pose, float x, float y, float z, float u, float v,
                               int color, int light, float nx, float ny, float nz) {
        out.addVertex(pose, x, y, z).setColor(color).setUv(u, v)
            .setOverlay(OverlayTexture.NO_OVERLAY).setLight(light).setNormal(pose, nx, ny, nz);
    }
}
