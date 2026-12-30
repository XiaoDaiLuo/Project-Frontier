package dev.frontier.grid;

import dev.frontier.industry.MillPreview;
import dev.frontier.sky.ClientChunks;
import java.util.HashMap;
import java.util.HashSet;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.client.event.RenderHighlightEvent;

/** Placement-only previews in the world's shape buffer. Neither a HUD layer nor
 * a temporary block. No client data is trusted for the actual placement. */
final class GridProjection {
    private static final int OK = 0xff5ae0c3, NO = 0xffff7264, WAKE = 0xfff1a252;
    private record Wind(int world, long tick, BlockPos center, boolean sky, List<BlockPos> rotors) {}
    private static Wind last;
    private GridProjection() {}

    static void pole(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
        var mc = Minecraft.getInstance();
        var player = mc.player;
        if (mc.level == null || player == null || player.isSpectator() || mc.screen != null || mc.options.hideGui
                || !(player.getMainHandItem().getItem() instanceof BlockItem item) || item.getBlock() != Grid.Kind.POLE.block()
                || !(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return;
        var click = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, player.getMainHandItem(), hit);
        var collision = CollisionContext.of(player);
        var p = click.getClickedPos();
        var face = click.getHorizontalDirection().getOpposite();
        var parts = new HashMap<BlockPos,BlockState>();
        var errors = new HashSet<BlockPos>();
        for (int i = 0; i < Grid.Kind.POLE.height(); i++) {
            var pos = p.above(i);
            var state = i == 0 ? item.getBlock().defaultBlockState().setValue(GridBlock.FACING, face)
                : Grid.Kind.POLE.column().at(i, face);
            parts.put(pos, state);
            if (!free(player, click, collision, pos, state)) errors.add(pos);
        }
        MillPreview.drawPreview(event, p, face, parts, errors, OK);
    }

    static void render(RenderHighlightEvent.Block event) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (mc.level == null || player == null || player.isSpectator() || mc.options.hideGui) return;
        var held = player.getMainHandItem();
        if (!(held.getItem() instanceof BlockItem item) || !(item.getBlock() instanceof GridBlock block)
                || !block.kind.relay() && block.kind != Grid.Kind.WIND) return;
        BlockPlaceContext click = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, held, event.getTarget());
        var p = click.getClickedPos();
        PoseStack poses = event.getPoseStack();
        var lines = event.getMultiBufferSource().getBuffer(RenderType.lines());
        Vec3 offset = Vec3.atLowerCornerOf(p).subtract(event.getCamera().getPosition());
        poses.pushPose();
        poses.translate(offset.x, offset.y, offset.z);
        Direction facing = click.getHorizontalDirection().getOpposite();
        BlockState base = block.defaultBlockState().setValue(GridBlock.FACING, facing);
        CollisionContext collision = CollisionContext.of(player);
        if (block.kind.relay()) {
            for (int i = 0; i < block.kind.height(); i++) {
                BlockState part = i == 0 ? base : block.kind.column().at(i, facing);
                BlockPos pos = p.above(i);
                boolean fits = free(player, click, collision, pos, part);
                AABB shape = fits ? part.getShape(mc.level, pos, collision).bounds() : new AABB(0, 0, 0, 1, 1, 1);
                int tint = fits ? OK : NO;
                shape = shape.move(0, i, 0).inflate(.004);
                box(poses, lines, shape, tint);
                if ((block.kind == Grid.Kind.TOWER && (i == 1 || i == 2)) || !fits) brace(poses.last(), lines, shape, tint);
            }
            boolean acrossX = facing.getAxis() == Direction.Axis.Z;
            if (block.kind == Grid.Kind.POLE) {
                box(poses, lines, new AABB(.43, 2.65, .43, .57, 2.85, .57), WAKE);
            } else for (int side = -1; side <= 1; side += 2) {
                double x = .5 + (acrossX ? .365 * side : 0), z = .5 + (acrossX ? 0 : .365 * side);
                box(poses, lines, new AABB(x-.07, 3.66, z-.07, x+.07, 3.82, z+.07), WAKE);
            }
        } else {
            boolean fits = free(player, click, collision, p, base);
            Wind local = sample(mc.level, p);
            int tint = !fits || !local.sky ? NO : local.rotors.isEmpty() ? OK : WAKE;
            box(poses, lines, new AABB(0, 0, 0, 1, 1, 1).inflate(.004), tint);
            ring(poses.last(), lines, tint);
            if (!local.sky) {
                line(poses.last(), lines, .5f, 1, .5f, .5f, 2.25f, .5f, NO);
                box(poses, lines, new AABB(.28, 2.21, .28, .72, 2.29, .72), NO);
            }
            for (BlockPos other : local.rotors) {
                BlockPos d = other.subtract(p);
                box(poses, lines, new AABB(d).inflate(.012), WAKE);
                line(poses.last(), lines, .5f, .5f, .5f, d.getX()+.5f, .5f, d.getZ()+.5f, WAKE);
            }
        }
        poses.popPose();
    }

    private static boolean free(Player player, BlockPlaceContext click, CollisionContext context, BlockPos pos, BlockState state) {
        Level level = player.level();
        return ClaimAccess.canEdit(player, pos) && level.getBlockState(pos).canBeReplaced(click)
            && level.isUnobstructed(state, pos, context);
    }

    /** Match the generator's same-layer distance test. Keep only positions,
     * never a client level reference, and resample a stationary preview at 4 Hz. */
    private static Wind sample(Level world, BlockPos center) {
        int id = System.identityHashCode(world);
        long now = world.getGameTime();
        if (last != null && last.world == id && last.center.equals(center) && now >= last.tick && now - last.tick < 5) return last;
        boolean sky = world.dimensionType().hasSkyLight() && world.canSeeSky(center.above());
        List<BlockPos> hits = new ArrayList<>();
        BlockPos.MutableBlockPos test = new BlockPos.MutableBlockPos();
        for (int z = -4; z <= 4; z++) for (int x = -4; x <= 4; x++) {
            if (x == 0 && z == 0 || !inside(x, z)) continue;
            test.setWithOffset(center, x, 0, z);
            if (ClientChunks.loaded(world,test) && world.getBlockState(test).is(Grid.Kind.WIND.block())) hits.add(test.immutable());
        }
        return last = new Wind(id, now, center.immutable(), sky, hits);
    }

    static boolean inside(int x, int z) { return x*x + z*z < 25; }

    /** Stair-step perimeter of the 69 disallowed centers, exactly on voxel boundaries. */
    static void ring(PoseStack.Pose pose, VertexConsumer out, int color) {
        int tint = color & 0xffffff | 0x9d000000;
        float h = .045f;
        for (int z = -4; z <= 4; z++) for (int x = -4; x <= 4; x++) {
            if (!inside(x, z)) continue;
            if (!inside(x-1, z)) line(pose, out, x,h,z, x,h,z+1, tint);
            if (!inside(x+1, z)) line(pose, out, x+1,h,z, x+1,h,z+1, tint);
            if (!inside(x, z-1)) line(pose, out, x,h,z, x+1,h,z, tint);
            if (!inside(x, z+1)) line(pose, out, x,h,z+1, x+1,h,z+1, tint);
        }
        for (int i = 0; i < 4; i++) {
            float x = .5f + (i == 0 ? -5 : i == 1 ? 5 : 0), z = .5f + (i == 2 ? -5 : i == 3 ? 5 : 0);
            line(pose, out, x-.24f,h,z, x+.24f,h,z, OK);
            line(pose, out, x,h,z-.24f, x,h,z+.24f, OK);
        }
    }

    static void brace(PoseStack.Pose pose, VertexConsumer out, AABB b, int color) {
        int tint = color & 0xffffff | 0xa0000000;
        float x = (float)b.minX, y = (float)b.minY, z = (float)b.minZ;
        float X = (float)b.maxX, Y = (float)b.maxY, Z = (float)b.maxZ;
        line(pose, out, x,y,z, X,Y,z, tint);
        line(pose, out, X,y,z, x,Y,z, tint);
        line(pose, out, x,y,Z, X,Y,Z, tint);
        line(pose, out, X,y,Z, x,Y,Z, tint);
        line(pose, out, x,y,z, x,Y,Z, tint);
        line(pose, out, x,y,Z, x,Y,z, tint);
        line(pose, out, X,y,z, X,Y,Z, tint);
        line(pose, out, X,y,Z, X,Y,z, tint);
    }

    private static void line(PoseStack.Pose pose, VertexConsumer out, float x, float y, float z,
                             float X, float Y, float Z, int color) {
        float dx = X-x, dy = Y-y, dz = Z-z;
        float scale = (float)(1 / Math.sqrt(dx*dx + dy*dy + dz*dz));
        out.addVertex(pose,x,y,z).setColor(color).setNormal(pose,dx*scale,dy*scale,dz*scale);
        out.addVertex(pose,X,Y,Z).setColor(color).setNormal(pose,dx*scale,dy*scale,dz*scale);
    }

    private static void box(PoseStack poses, VertexConsumer out, AABB b, int color) {
        LevelRenderer.renderLineBox(poses, out, b, ((color>>>16)&255)/255f, ((color>>>8)&255)/255f, (color&255)/255f, .97f);
    }
}
