package dev.frontier.industry;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.sky.ClientChunks;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BarrelBlock;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;

import static dev.frontier.industry.LinePreviewFlow.*;

/** One immutable sample for the world pass and the HUD. No block entity or inventory probes. */
record LinePreview(BlockHitResult hit, BlockPos pos, BlockState state, LinePreviewFlow flow,
                   boolean clear, boolean sneak, Conflict conflict, int passiveInputs) {
    private static final Direction[] SIDES = Direction.values();
    private static final BooleanProperty[] PIPE_INPUTS = {
        BlockStateProperties.DOWN, BlockStateProperties.UP, BlockStateProperties.NORTH,
        BlockStateProperties.SOUTH, BlockStateProperties.WEST, BlockStateProperties.EAST
    };
    private static final String PREFIX = "frontier.line_preview.";

    static LinePreview pick(Minecraft mc) {
        var player = mc.player;
        var level = mc.level;
        if (player == null || level == null || player.isSpectator() || mc.screen != null || mc.options.hideGui
            || !(mc.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) return null;
        var held = player.getMainHandItem();
        if (!(held.getItem() instanceof BlockItem item) || !(item.getBlock() instanceof LineBlock line)) return null;
        var flow = LinePreviewFlow.of(line.key);
        if (flow == null || !ClientChunks.loaded(level, hit.getBlockPos())) return null;
        var ctx = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, held, hit);
        BlockPos pos = ctx.getClickedPos();
        if (!ClientChunks.loaded(level, pos)) return null;
        // PipeBlock also resolves the six baked joint flags here. Never rebuild the model from yaw.
        BlockState placed = line.getStateForPlacement(ctx);
        if (placed == null) return null;
        boolean clear = ctx.canPlace() && ClaimAccess.canEdit(player, pos)
            && placed.canSurvive(level, pos) && level.isUnobstructed(placed, pos, CollisionContext.of(player));
        var properties = held.get(DataComponents.BLOCK_STATE);
        if (properties != null) placed = properties.apply(placed);
        BlockState target = level.getBlockState(hit.getBlockPos());
        boolean attached = !pos.equals(hit.getBlockPos());
        boolean sneak = attached && !player.isSecondaryUseActive() && takesClick(target);
        Direction front = placed.getValue(LineBlock.FACE);
        Conflict conflict = !attached ? Conflict.NONE : connection(hit, target, flow, front, line.wet);
        int inputs = incoming(level, pos, placed, flow, front);
        return new LinePreview(hit, pos, placed, flow, clear, sneak, conflict, inputs);
    }

    private static boolean takesClick(BlockState target) {
        var block = target.getBlock();
        return Mill.formed(target) || block instanceof PlantBlock || block instanceof FreightContainer
            || block instanceof ChestBlock || block instanceof BarrelBlock
            || block instanceof dev.frontier.grid.GridBlock || block instanceof dev.frontier.dispatch.DispatchBlock;
    }

    private static Port adjacentPort(BlockState state, Direction side) {
        if (BeltSlope.rise(state)!=0) return BeltSlope.port(state,side,true) ? Port.FRONT
            : BeltSlope.port(state,side,false) ? Port.PULL : Port.CLOSED;
        if (!(state.getBlock() instanceof LineBlock block)) return Port.CLOSED;
        Direction front = state.getValue(LineBlock.FACE);
        var type = LinePreviewFlow.of(block.key);
        if (type != null) return type.port(front, side);
        if (side == front) return Port.FRONT;
        return block.pump ? Port.CLOSED : Port.PASSIVE;
    }

    /** Only warn for an intentional contact. Parallel neighbours on the floor do not conflict. */
    private static Conflict connection(BlockHitResult hit, BlockState target, LinePreviewFlow flow,
                                       Direction front, boolean wet) {
        Direction side = hit.getDirection();
        if (Mill.formed(target)) {
            var socket = Mill.port(hit.getBlockPos(), target);
            String role = socket != null && socket.face() == side ? socket.role() : null;
            return flow.socket(front, side.getOpposite(), role);
        }
        if (target.getBlock() instanceof LineBlock || BeltSlope.isCap(target)) {
            if ((target.getBlock() instanceof LineBlock neighbor && neighbor.wet) != wet) return Conflict.MEDIUM;
            return mates(flow.port(front, side.getOpposite()), adjacentPort(target, side))
                ? Conflict.NONE : Conflict.FACING;
        }
        if (target.getBlock() instanceof ChestBlock || target.getBlock() instanceof BarrelBlock
            || target.getBlock() instanceof FreightContainer) {
            if (wet) return Conflict.MEDIUM;
            Port contact = flow.port(front, side.getOpposite());
            if (!contact.sends() && contact != Port.PULL) return Conflict.FACING;
        }
        return Conflict.NONE;
    }

    /** A side can receive a push without being an active intake. Only draw those arrows when
     * fed. For a pipe use its exact baked sockets, including the rear fallback on a new pipe. */
    private static int incoming(Level level, BlockPos pos, BlockState placed, LinePreviewFlow flow, Direction front) {
        int mask = 0;
        for (Direction side : SIDES) {
            if (flow == PIPE) {
                if (placed.getValue(PIPE_INPUTS[side.ordinal()])) mask |= 1 << side.ordinal();
            } else if (flow.port(front, side) == Port.PASSIVE) {
                BlockPos at = pos.relative(side);
                if (!ClientChunks.loaded(level, at)) continue;
                var neighbor = level.getBlockState(at);
                if ((neighbor.getBlock() instanceof LineBlock link && !link.wet || BeltSlope.isCap(neighbor))
                    && adjacentPort(neighbor, side.getOpposite()).sends()) mask |= 1 << side.ordinal();
            }
        }
        return mask;
    }

    Direction front() { return state.getValue(LineBlock.FACE); }

    int tint() {
        return !clear ? 0xff6c5d : sneak || conflict != Conflict.NONE ? 0xffc478 : 0x52e6cf;
    }

    private static String text(String key, Object... args) {
        return Component.translatable(PREFIX + key, args).getString();
    }

    private static String direction(Direction d) { return text("dir." + d.getSerializedName()); }

    String title() {
        return text("title", state.getBlock().getName(), direction(front()));
    }

    String route() {
        Direction front = front(), right = right(front);
        return text("flow." + flow.key, direction(front.getOpposite()), direction(front),
            direction(right), direction(right.getOpposite()));
    }

    String status() {
        String issue = switch (conflict) {
            case MEDIUM -> "medium";
            case FACING -> "facing";
            case SOCKET -> "socket";
            default -> null;
        };
        if (!clear) return issue == null ? text("blocked") : text("blocked_issue", text(issue));
        if (issue != null) return sneak ? text("sneak_issue", text(issue)) : text(issue);
        if (sneak) return text("sneak");
        return text(flow == PIPE ? "pipe" : "look");
    }

    void draw(RenderLevelStageEvent event) {
        MillPreview.drawPreview(event, pos, front(), Map.of(pos, state), clear ? Set.of() : Set.of(pos), tint());
        var source = Minecraft.getInstance().renderBuffers().bufferSource();
        var type = RenderType.lines();
        var lines = source.getBuffer(type);
        var stack = event.getPoseStack();
        Vec3 eye = event.getCamera().getPosition();
        stack.pushPose();
        stack.translate(pos.getX() - eye.x, pos.getY() - eye.y, pos.getZ() - eye.z);
        Direction front = front();
        boolean vertical = front.getAxis().isVertical();
        // Above the real model for horizontal junctions. On the viewer's side for a vertical one.
        double top = switch (flow) {
            case METER -> .85;
            case MANIFOLD -> .91;
            case PIPE -> .79;
            default -> .48;
        };
        Vec3 center = vertical ? new Vec3(.5, .5, eye.z < pos.getZ() + .5 ? -.025 : 1.025)
                               : new Vec3(.5, top, .5);
        for (Direction side : SIDES) {
            Port port = flow.port(front, side);
            if (!flow.show(port, side, passiveInputs)) continue;
            int ink = switch (port) {
                case FRONT -> 0xfff4ffff;
                case BRANCH, FILTERED -> 0xffffbf54;
                default -> 0xff48e5de;
            };
            Vec3 base = side.getAxis().isVertical() && !vertical ? new Vec3(.5, .5, .5) : center;
            arrow(stack.last(), lines, base, side, port.sends(), ink);
        }
        stack.popPose();
        source.endBatch(type);
    }

    /** Two orthogonal arrowheads keep the sign readable when a face is viewed edge-on. */
    private static void arrow(PoseStack.Pose pose, VertexConsumer out, Vec3 center,
                              Direction side, boolean output, int color) {
        Vec3 base = center.relative(side, output ? .12 : .47);
        Vec3 tip = center.relative(side, output ? .47 : .12);
        Vec3 neck = tip.relative(side, output ? -.115 : .115);
        stroke(pose, out, base, tip, color);
        for (Direction wing : SIDES) {
            if (wing.getAxis() != side.getAxis()) stroke(pose, out, tip, neck.relative(wing, .075), color);
        }
    }

    private static void stroke(PoseStack.Pose pose, VertexConsumer out, Vec3 a, Vec3 b, int color) {
        Vec3 normal = b.subtract(a).normalize();
        float x = (float)normal.x, y = (float)normal.y, z = (float)normal.z;
        out.addVertex(pose, (float)a.x, (float)a.y, (float)a.z).setColor(color).setNormal(pose, x, y, z);
        out.addVertex(pose, (float)b.x, (float)b.y, (float)b.z).setColor(color).setNormal(pose, x, y, z);
    }
}
