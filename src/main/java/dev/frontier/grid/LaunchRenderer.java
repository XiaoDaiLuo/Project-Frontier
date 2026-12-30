package dev.frontier.grid;

import dev.frontier.sky.ClientChunks;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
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
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderHighlightEvent;

/** The Outbound is an articulated voxel model. All hull panels, vanes, stage
 * lamps and exhaust share one vanilla cutout batch. One clock drives ship and FX. */
final class LaunchRenderer implements BlockEntityRenderer<LaunchPad> {
    private static final ResourceLocation SKIN = ResourceLocation.fromNamespaceAndPath(Grid.ID, "textures/entity/ark_skin.png");
    private static final int[] DIGITS = {63, 6, 91, 79, 102, 109, 125, 7, 127, 111};
    private static final int DECK = 0xffb44d, GIRDER = 0x56efcf, LAMP = 0xffee89,
        INVALID = 0xff7264, OK = 0x4eac99, CLEAR = 0x88b8c9;

    static void placement(RenderHighlightEvent.Block event) {
        var mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || mc.player.isSpectator() || mc.options.hideGui
                || !mc.player.getMainHandItem().is(Grid.PAD.get().asItem())) return;
        var hit = event.getTarget();
        BlockPos target = hit.getBlockPos();
        if (!mc.level.getBlockState(target).canBeReplaced()) target = target.relative(hit.getDirection());
        Vec3 offset = Vec3.atLowerCornerOf(target).subtract(event.getCamera().getPosition());
        PoseStack pose = event.getPoseStack();
        pose.pushPose();
        pose.translate(offset.x, offset.y, offset.z);
        VertexConsumer lines = event.getMultiBufferSource().getBuffer(RenderType.lines());
        blueprint(mc.level, target, pose, lines, true);
        pose.popPose();
    }

    private static void blueprint(Level world, BlockPos center, PoseStack pose, VertexConsumer out, boolean placing) {
        if (placing) {
            boolean valid = world.dimension().equals(Level.OVERWORLD) && !world.isOutsideBuildHeight(center.above(7))
                && ClientChunks.loaded(world,center) && world.getBlockState(center).canBeReplaced();
            outline(pose, out, new AABB(0, 0, 0, 1, 1, 1).inflate(.004), valid ? GIRDER : INVALID, .97f);
        }
        for (LaunchPlan.Cell cell : LaunchPlan.STRUCTURE) {
            BlockPos pos = cell.at(center);
            if (!ClientChunks.loaded(world,pos)) continue;
            var state = world.getBlockState(pos);
            boolean valid = cell.fits(state);
            int color = valid ? OK : !state.canBeReplaced() ? INVALID : switch (cell.type()) {
                case DECK -> DECK;
                case GIRDER -> GIRDER;
                case LAMP -> LAMP;
            };
            AABB shape = new AABB(cell.x(), cell.y(), cell.z(), cell.x()+1, cell.y()+1, cell.z()+1);
            if (!valid && cell.type() == LaunchPlan.Part.GIRDER && state.canBeReplaced()) shape = shape.deflate(.22, 0, .22);
            if (!valid && cell.type() == LaunchPlan.Part.LAMP && state.canBeReplaced()) shape = shape.deflate(.08);
            outline(pose, out, valid ? shape.inflate(.003) : shape.inflate(.009), color, valid ? .3f : .96f);
        }
        outline(pose, out, new AABB(-1, 1, -1, 2, 7, 2), CLEAR, .44f);
        LaunchPlan.Check plan = LaunchPlan.inspect(world, center, null);
        if (!plan.ready() && plan.where() != null) {
            BlockPos p = plan.where().subtract(center);
            outline(pose, out, new AABB(p).inflate(.065), INVALID, 1);
        }
    }

    private static void outline(PoseStack pose, VertexConsumer vertices, AABB box, int color, float a) {
        LevelRenderer.renderLineBox(pose, vertices, box,
            ((color >> 16) & 255) / 255f, ((color >> 8) & 255) / 255f, (color & 255) / 255f, a);
    }

    // An observer looking straight up must not lose the ship when its pad
    // leaves the section frustum. The renderer is dormant on inactive pads.
    @Override public boolean shouldRenderOffScreen(LaunchPad pad) { return true; }
    @Override public boolean shouldRender(LaunchPad pad, Vec3 camera) {
        return pad.getLevel() != null && pad.getBlockPos().distToCenterSqr(camera) < 128 * 128 &&
            (pad.phase != LaunchPad.IDLE || pad.previewUntil > pad.getLevel().getGameTime());
    }
    @Override public AABB getRenderBoundingBox(LaunchPad pad) {
        return new AABB(pad.getBlockPos()).inflate(12, 1, 12).expandTowards(0, 118, 0);
    }

    @Override public void render(LaunchPad pad, float partial, PoseStack poses, MultiBufferSource buffers, int light, int overlay) {
        Level level = pad.getLevel();
        if (level == null) return;
        if (pad.phase == LaunchPad.IDLE) {
            if (pad.previewUntil > level.getGameTime() && !Minecraft.getInstance().options.hideGui) {
                blueprint(level, pad.getBlockPos(), poses, buffers.getBuffer(RenderType.lines()), false);
            }
            return;
        }
        float age = Math.max(0, (level.getGameTime() - pad.start) + partial);
        boolean flight = pad.phase == LaunchPad.FLIGHT;
        if (flight && age >= LaunchPad.ASCENT) return;
        ship(poses, buffers.getBuffer(RenderType.entityCutoutNoCull(SKIN)), light, flight, age);
    }

    /** All poses are relative to the controller. The validation harness can run
     * this exact path through a recording VertexConsumer without a GL context. */
    static void ship(PoseStack poses, VertexConsumer vertices, int light, boolean flight, float age) {
        Mesh mesh = new Mesh(poses, vertices, light);
        float height = flight ? LaunchFx.height(age) : 0;
        int timer = flight ? 0 : Math.max(1, (int)Math.ceil((LaunchPad.WAIT - age) / 20));
        float release = flight ? 1 : smooth((age - 154) / 42);
        poses.pushPose();
        poses.translate(.5, 1.05, .5);
        if (flight) {
            burst(mesh, age - 32, -4, 5, -3, 4);
            burst(mesh, age - 51, 4, 7, 1, 6);
            burst(mesh, age - 75, -3, 13, 3, 13);
            burst(mesh, age - 93, 3, 21, -4, 9);
            burst(mesh, age - 119, -4, 46, 0, 14);
            burst(mesh, age - 134, 4, 64, 0, 4);
        }
        poses.scale(.0625f, .0625f, .0625f);
        if (!flight || age < 34) {
            for (int side = 0; side < 4; side++) {
                poses.pushPose();
                poses.mulPose(Axis.YP.rotationDegrees(90 * side));
                float out = release * 5.5f;
                mesh.box(3, 18, -.72f, 13, 23, 1.5f, 18);
                mesh.box(2, 12 + out, 1, 14, 22, 3, 17);
                mesh.box(7, 12 + out, 3, 14, 15 + out, 9, 17);
                mesh.box(release > .55 ? 4 : 6, 11.8f + out, 8, 13.8f, 15.2f + out, 10, 17.2f);
                poses.popPose();
            }
        }
        poses.translate(0, height * 16 + 1.4f, 0);
        if (flight) poses.mulPose(Axis.YP.rotationDegrees(58 * smooth((age - 22) / 130)));
        // Throat, nozzle, pressure shell and heat shielding.
        mesh.box(7,-6,0,-6,6,4,6);
        mesh.box(3,-5,4,-5,5,8,5);
        mesh.box(2,-6,5,-6,6,7,6);
        mesh.box(4,-4,-.3f,-4,4,.1f,4);
        mesh.box(7,-8,8,-8,8,16,8);
        mesh.box(3,-9,16,-9,9,19,9);
        mesh.box(0,-8,19,-8,8,49,8);
        mesh.box(2,-9,49,-9,9,52,9);
        mesh.box(0,-8,52,-8,8,60,8);
        mesh.box(3,-7,60,-7,7,63,7);
        mesh.box(11,-6,63,-6,6,70,6);
        mesh.box(0,-6,70,-6,6,74,6);
        mesh.box(0,-5,74,-5,5,78,5);
        mesh.box(2,-4,78,-4,4,81,4);
        mesh.box(0,-3,81,-3,3,84,3);
        mesh.box(3,-1,84,-1,1,89,1);
        mesh.box(((int)age / 6 & 1) == 0 ? 6 : 8,-1.4f,89,-1.4f,1.4f,91,1.4f);
        for (int side = 0; side < 4; side++) {
            poses.pushPose();
            poses.mulPose(Axis.YP.rotationDegrees(90 * side));
            flank(mesh, timer, flight ? smooth((age - 35) / 38) : 0, side);
            if (flight) {
                float length = Math.min(1.5f + height * 16, 21 + 2.6f * Mth.sin(age * .79f + side));
                flame(mesh, 0, -16, 2.7f, length);
            }
            poses.popPose();
        }
        if (flight) {
            float length = Math.min(1.5f + height * 16, 40 + 3 * Mth.sin(age * .77f));
            flame(mesh, 0, 0, 5, length);
        }
        poses.popPose();
    }

    private static void flank(Mesh m, int digit, float deployed, int side) {
        // A reinforced spine surrounds four drop tanks and the high cabin.
        m.box(0, -5, 19, -10, 5, 49, -8);
        m.box(3, -5, 52, -9, 5, 59, -8);
        m.box(4, -4, 64, -6.3f, 4, 68, -6);
        m.box(7, -1, 64, -6.5f, 1, 68, -6.3f);
        m.box(2, -5, 54, -9.3f, 5, 56, -9);
        m.box(7, -3.65f, 11, -13, 3.65f, 15.7f, -8);
        m.box(3, -2.6f, 25, -14, 2.6f, 29, -10);
        m.box(7, -3, 0, -19, 3, 3, -13);
        m.box(2, -3.5f, 3, -19.5f, 3.5f, 5, -12.5f);
        m.box(1, -4, 5, -20, 4, 14, -12);
        m.box(0, -4, 14, -20, 4, 24, -12);
        m.box(11, -4.3f, 15, -20.3f, 4.3f, 18, -11.7f);
        m.box(2, -4.3f, 24, -20.3f, 4.3f, 27, -11.7f);
        m.box(0, -3, 27, -19, 3, 31, -13);
        m.box(3, -2, 31, -18, 2, 33, -14);
        m.box(9, -1, 33, -17, 1, 34.5f, -15);
        m.box(3, -1.5f, 6, -23, 1.5f, 15, -20);
        m.box(6, -1, 6.5f, -23.2f, 1, 9, -23);
        if (digit > 0) {
            m.box(7,-6,38,-10.4f,6,48,-10);
            int ink = digit <= 3 ? 6 : 4;
            if (digit == 10) {
                number(m, 1, 3.5f, ink);
                number(m, 0, -1.7f, ink);
            } else number(m, digit, 0, ink);
        } else m.box(10, -5, 38, -10.25f, 5, 48, -10);
        if ((side & 1) != 0) {
            // The antenna wings stay tucked above the boosters until positive
            // clearance, then pivot as rigid segmented panels.
            m.poses.pushPose();
            m.poses.translate(0, 53, -11);
            m.poses.mulPose(Axis.XP.rotationDegrees(-88 * deployed));
            m.box(2, -2, 0, -1, 2, 4, 1);
            m.box(3, -5, 4, -1, 5, 23, 1);
            for (int i = 0; i < 3; i++) m.box(15, -4, 4.6f + 6*i, -1.12f, 4, 9.8f + 6*i, 1.12f);
            m.box(4, -4, 22.7f, -.5f, 4, 23.5f, .5f);
            m.poses.popPose();
        }
    }

    // Viewed from outside the hull, screen-right is model -X.
    private static void number(Mesh m, int n, float x, int color) {
        int bits = DIGITS[n];
        if ((bits & 1) != 0) m.box(color,x-1.7f,46,-10.68f,x+1.7f,47,-10.4f);
        if ((bits & 2) != 0) m.box(color,x-2.2f,43.5f,-10.7f,x-1.2f,46,-10.4f);
        if ((bits & 4) != 0) m.box(color,x-2.2f,40,-10.7f,x-1.2f,42.5f,-10.4f);
        if ((bits & 8) != 0) m.box(color,x-1.7f,39,-10.68f,x+1.7f,40,-10.4f);
        if ((bits & 16) != 0) m.box(color,x+1.2f,40,-10.7f,x+2.2f,42.5f,-10.4f);
        if ((bits & 32) != 0) m.box(color,x+1.2f,43.5f,-10.7f,x+2.2f,46,-10.4f);
        if ((bits & 64) != 0) m.box(color,x-1.7f,42.5f,-10.68f,x+1.7f,43.5f,-10.4f);
    }

    private static void flame(Mesh m, float x, float z, float r, float length) {
        m.box(12, x-r, -length*.31f, z-r, x+r, .15f, z+r);
        r *= .74f;
        m.box(13, x-r, -length*.63f, z-r, x+r, -length*.31f, z+r);
        r *= .68f;
        m.box(5, x-r, -length*.88f, z-r, x+r, -length*.63f, z+r);
        r *= .48f;
        m.box(4, x-r, -length, z-r, x+r, -length*.88f, z+r);
    }

    private static void burst(Mesh mesh, float t, float x, float y, float z, int color) {
        if (t < 0 || t >= 30) return;
        float u = t / 30;
        float radius = 4f * (1 - (1-u)*(1-u));
        float half = .125f * (1 - u*u);
        for (int i = 0; i < 29; i++) {
            float a = i * 2.3999632f;
            float h = 1 - (i+.5f) * 2f / 29;
            float b = Mth.sqrt(1 - h*h);
            float px = x + Mth.cos(a) * b * radius;
            float py = y + h * radius - u*u*1.5f;
            float pz = z + Mth.sin(a) * b * radius;
            mesh.box((i % 4) == 0 ? 12 : color, px-half,py-half,pz-half,px+half,py+half,pz+half);
        }
    }

    private static float smooth(float t) {
        t = Mth.clamp(t, 0, 1);
        return t*t*(3-2*t);
    }

    private static final class Mesh {
        final PoseStack poses;
        final VertexConsumer out;
        final int base;
        private float left, top, right, bottom;
        private int brightness;
        Mesh(PoseStack poses, VertexConsumer out, int light) {
            this.poses = poses;
            this.out = out;
            this.base = LightTexture.pack(Math.max(8, LightTexture.block(light)), Math.max(7, LightTexture.sky(light)));
        }

        void box(int tile, float x, float y, float z, float X, float Y, float Z) {
            left = ((tile % 4) * 16 + .5f) / 64;
            top = ((tile / 4) * 16 + .5f) / 64;
            right = left + 15 / 64f;
            bottom = top + 15 / 64f;
            brightness = tile == 4 || tile == 5 || tile == 6 || tile >= 12 && tile <= 14 ? LightTexture.FULL_BRIGHT : base;
            face(0,0,-1, x,y,z, x,Y,z, X,Y,z, X,y,z);
            face(0,0,1, X,y,Z, X,Y,Z, x,Y,Z, x,y,Z);
            face(1,0,0, X,y,z, X,Y,z, X,Y,Z, X,y,Z);
            face(-1,0,0, x,y,Z, x,Y,Z, x,Y,z, x,y,z);
            face(0,1,0, x,Y,z, x,Y,Z, X,Y,Z, X,Y,z);
            face(0,-1,0, x,y,Z, x,y,z, X,y,z, X,y,Z);
        }

        private void face(float nx, float ny, float nz, float x0, float y0, float z0, float x1, float y1, float z1,
                          float x2, float y2, float z2, float x3, float y3, float z3) {
            point(x0, y0, z0, right, bottom, nx, ny, nz);
            point(x1, y1, z1, right, top, nx, ny, nz);
            point(x2, y2, z2, left, top, nx, ny, nz);
            point(x3, y3, z3, left, bottom, nx, ny, nz);
        }

        private void point(float x, float y, float z, float u, float v, float nx, float ny, float nz) {
            PoseStack.Pose p = poses.last();
            out.addVertex(p, x, y, z).setColor(0xffffffff).setUv(u, v)
                .setOverlay(OverlayTexture.NO_OVERLAY).setLight(brightness).setNormal(p, nx, ny, nz);
        }
    }
}
