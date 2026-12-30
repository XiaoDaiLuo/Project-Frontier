package dev.frontier.field;

import dev.frontier.grid.ClaimAccess;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.EventHooks;
import net.neoforged.neoforge.event.entity.living.LivingEvent;
import net.neoforged.neoforge.event.tick.PlayerTickEvent;

/** Static block. Only the rider has transient input state, and unloaded shafts have no cost. */
final class LiftPadBlock extends Block {
    static final int RANGE = 96;
    private static final Map<ServerPlayer, Rider> RIDERS = new WeakHashMap<>();
    private static final class Rider {
        BlockPos jump;
        ResourceKey<Level> dimension;
        int until;
        boolean held;
    }

    LiftPadBlock(Properties props) { super(props); }

    static void install() {
        NeoForge.EVENT_BUS.addListener(LiftPadBlock::jumped);
        NeoForge.EVENT_BUS.addListener(LiftPadBlock::tickPlayer);
    }

    private static boolean mobile(ServerPlayer p) {
        return p.isAlive() && !(p instanceof FakePlayer) && !p.isSpectator() && !p.isPassenger() && !p.isVehicle()
            && !p.isSleeping() && !p.getAbilities().flying && !p.isFallFlying();
    }

    private static BlockPos under(ServerPlayer p) {
        BlockPos pad = BlockPos.containing(p.getX(), p.getY() - .06, p.getZ());
        LevelChunk chunk = p.serverLevel().getChunkSource().getChunkNow(pad.getX() >> 4, pad.getZ() >> 4);
        return chunk != null && chunk.getBlockState(pad).getBlock() instanceof LiftPadBlock ? pad : null;
    }

    static void jumped(LivingEvent.LivingJumpEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer p) || p.isShiftKeyDown() || !mobile(p)) return;
        BlockPos source = under(p);
        if (source == null) return;
        // The jump hook runs during movement packet handling. Finish the move on the next
        // player tick so that the incoming packet cannot overwrite the destination.
        Rider rider = RIDERS.computeIfAbsent(p, key -> new Rider());
        rider.jump = source;
        rider.dimension = p.level().dimension();
    }

    static void tickPlayer(PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer p)) return;
        Rider rider = RIDERS.get(p);
        boolean shift = p.isShiftKeyDown();
        if (rider == null && !shift) return;
        if (rider == null) { rider = new Rider(); RIDERS.put(p, rider); }
        boolean descend = shift && !rider.held && p.onGround();
        rider.held = shift;
        BlockPos origin = rider.jump;
        rider.jump = null;
        if (rider.until > p.tickCount || !mobile(p)) return;
        if (descend) {
            origin = under(p);
        } else if (origin == null || rider.dimension != p.level().dimension() || shift) {
            if (!shift) RIDERS.remove(p);
            return;
        }
        if (origin == null || Math.abs(p.getX() - origin.getX() - .5) > .75
            || Math.abs(p.getZ() - origin.getZ() - .5) > .75 || Math.abs(p.getY() - origin.getY() - 1) > 1.5) return;
        rider.until = p.tickCount + 12;
        ride(p, origin, descend ? -1 : 1);
    }

    private static BlockPos next(LevelChunk chunk, BlockPos origin, int step) {
        BlockPos.MutableBlockPos cursor = origin.mutable();
        for (int i = 1; i <= RANGE; ++i) {
            cursor.move(0, step, 0);
            if (chunk.isOutsideBuildHeight(cursor)) return null;
            if (chunk.getBlockState(cursor).getBlock() instanceof LiftPadBlock) return cursor.immutable();
        }
        return null;
    }

    static boolean ride(ServerPlayer player, BlockPos source, int step) {
        ServerLevel level = player.serverLevel();
        LevelChunk chunk = level.getChunkSource().getChunkNow(source.getX() >> 4, source.getZ() >> 4);
        if (chunk == null || !(chunk.getBlockState(source).getBlock() instanceof LiftPadBlock)
            || !ClaimAccess.canEdit(player, source)) return fail(player, "locked");
        BlockPos pad = next(chunk, source, step);
        if (pad == null) return fail(player, step > 0 ? "top" : "bottom");
        BlockPos feet = pad.above();
        if (!ClaimAccess.canEdit(player, pad) || !ClaimAccess.canEdit(player, feet)) return fail(player,"locked");
        if (Math.abs(pad.getY() - source.getY()) < 3 || level.isOutsideBuildHeight(feet.above())
                || !chunk.getBlockState(feet).isAir() || !chunk.getBlockState(feet.above()).isAir()) return fail(player,"blocked");
        // Check for a full standing body even when the incoming rider is crouching.
        Vec3 dest = Vec3.atBottomCenterOf(feet);
        double width = Math.max(.60, player.getBbWidth());
        double height = Math.max(1.80, player.getBbHeight());
        AABB body = new AABB(dest.x - width / 2, dest.y, dest.z - width / 2, dest.x + width / 2, dest.y + height, dest.z + width / 2);
        if (!level.getWorldBorder().isWithinBounds(body) || !level.noCollision(player, body)
            || !level.getEntitiesOfClass(LivingEntity.class, body, e -> e != player && e.isAlive() && !e.isSpectator()).isEmpty())
            return fail(player,"blocked");
        var move = EventHooks.onEntityTeleportCommand(player, dest.x, dest.y, dest.z);
        if (move.isCanceled() || move.getTargetX() != dest.x || move.getTargetY() != dest.y || move.getTargetZ() != dest.z)
            return fail(player,"locked");
        // Same X/Z in a loaded column. The connection's normal position acknowledgement
        // is sufficient; there are no permanent or post-teleport chunk tickets here.
        player.connection.teleport(dest.x, dest.y, dest.z, player.getYRot(), player.getXRot());
        player.setDeltaMovement(Vec3.ZERO);
        player.fallDistance = 0;
        player.setOnGround(true);
        level.playSound(null, source, SoundEvents.PISTON_CONTRACT, SoundSource.BLOCKS, .28f, 1.35f);
        level.playSound(null, pad, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS, .7f, step > 0 ? 1.35f : .85f);
        level.sendParticles(ParticleTypes.END_ROD, dest.x, dest.y + .1, dest.z, 8, .33, .04, .33, .02);
        player.displayClientMessage(Field.text(step > 0 ? "lift.raised" : "lift.lowered",
            Math.abs(pad.getY() - source.getY()), pad.getY()),true);
        return true;
    }

    private static boolean fail(ServerPlayer p, String key) {
        p.displayClientMessage(Field.text("lift." + key), true);
        return false;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState s, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (!player.getMainHandItem().isEmpty()) return InteractionResult.PASS;
        if (player instanceof ServerPlayer p && ClaimAccess.canEdit(p,pos)) {
            LevelChunk chunk = p.serverLevel().getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            if (chunk != null) {
                BlockPos up = next(chunk,pos,1), down = next(chunk,pos,-1);
                p.displayClientMessage(Field.text("lift.stations", pos.getY(), up == null ? "—" : up.getY(), down == null ? "—" : down.getY()), true);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tips, TooltipFlag flags) {
        tips.add(Field.text("lift.guide").copy().withStyle(ChatFormatting.AQUA));
        tips.add(Field.text("lift.help").copy().withStyle(ChatFormatting.GRAY));
    }
}
