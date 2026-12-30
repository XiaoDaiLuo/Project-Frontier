package dev.frontier.sky;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderHighlightEvent;

/** A lightweight fit preview in the normal block highlight pass. The server
 * alone checks the grant, team, claims and placement events. */
@EventBusSubscriber(modid = "frontier", value = Dist.CLIENT)
public final class ReceiverPreview {
    private ReceiverPreview() {}

    private static final AABB[] BOUNDS = outlines();

    private static AABB[] outlines() {
        var result = new AABB[27];
        for (int id : ReceiverBlock.USED) {
            var offset = ReceiverBlock.at(BlockPos.ZERO, id);
            for (var b : ReceiverShape.BOXES[id]) {
                AABB box = new AABB(b[0]/16, b[1]/16, b[2]/16, b[3]/16, b[4]/16, b[5]/16).move(offset);
                result[id] = result[id] == null ? box : result[id].minmax(box);
            }
            result[id] = result[id].deflate(.009);
        }
        return result;
    }

    @SubscribeEvent public static void draw(RenderHighlightEvent.Block event) {
        var mc = Minecraft.getInstance();
        var world = mc.level;
        var player = mc.player;
        if (world == null || player == null || player.isSpectator() || mc.options.hideGui) return;
        var hand = player.getMainHandItem().is(SkyReceiver.KIT.get()) ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        var held = player.getItemInHand(hand);
        if (!held.is(SkyReceiver.KIT.get()) || event.getTarget().getDirection() != Direction.UP) return;
        BlockPos base = new BlockPlaceContext(player, hand, held, event.getTarget()).getClickedPos();
        BlockPos core = base.south();
        var support = base.below();
        boolean foundation = world.hasChunkAt(support) && world.getBlockState(support).isFaceSturdy(world, support, Direction.UP);
        var entities = world.getEntities((Entity)null, new AABB(base).inflate(1, 0, 1).expandTowards(0, 2, 0),
            e -> e.blocksBuilding && e.isAlive() && !e.isSpectator());
        var poses = event.getPoseStack();
        var out = event.getMultiBufferSource().getBuffer(RenderType.lines());
        Vec3 here = Vec3.atLowerCornerOf(core).subtract(event.getCamera().getPosition());
        poses.pushPose();
        poses.translate(here.x, here.y, here.z);
        for (int id : ReceiverBlock.USED) {
            var p = ReceiverBlock.at(core, id);
            boolean ok = foundation && !world.isOutsideBuildHeight(p) && world.hasChunkAt(p)
                && world.getWorldBorder().isWithinBounds(p) && world.isEmptyBlock(p);
            if (ok && !entities.isEmpty()) {
                AABB cube = new AABB(p);
                for (var entity : entities) if (entity.getBoundingBox().intersects(cube)) { ok = false; break; }
            }
            if (!ok) LevelRenderer.renderLineBox(poses, out, BOUNDS[id], 1f, .26f, .2f, .96f);
            else if (id == ReceiverBlock.ROOT)
                LevelRenderer.renderLineBox(poses, out, BOUNDS[id], 1f, .68f, .28f, 1f);
            else LevelRenderer.renderLineBox(poses, out, BOUNDS[id], .35f, .9f, .77f, .83f);
        }
        poses.popPose();
    }
}
