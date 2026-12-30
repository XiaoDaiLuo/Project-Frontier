package dev.frontier.remote.mixin;

import dev.frontier.remote.RemoteWorks;
import dev.frontier.remote.Shell;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Reject mutations before native drops/onRemove and neighbour callbacks.
 * Chunk unload uses clearAllBlockEntities, never inferred to be a demolition. */
@Mixin(LevelChunk.class)
abstract class GuardedChunk {
    @Inject(method="setBlockState", at=@At("HEAD"), cancellable=true)
    private void frontier$protect(BlockPos pos, BlockState state, boolean moving,
                                  CallbackInfoReturnable<BlockState> ci) {
        LevelChunk chunk = (LevelChunk)(Object)this;
        if (chunk.getLevel() instanceof ServerLevel level && RemoteWorks.blocked(level, pos, state, chunk))
            ci.setReturnValue(null);
    }

    @Inject(method="updateBlockEntityTicker", at=@At("HEAD"), cancellable=true)
    private void frontier$shell(BlockEntity entity, CallbackInfo ci) {
        // Some native blocks assume their ticker receives a concrete class.
        if (entity instanceof Shell) ci.cancel();
    }

    // addAndRegisterBlockEntity calls setBlockEntity and then schedules a ticker
    // unconditionally. Veto the outer call too, before it queues onLoad.
    @Inject(method={"setBlockEntity","addAndRegisterBlockEntity"}, at=@At("HEAD"), cancellable=true)
    private void frontier$replace(BlockEntity entity, CallbackInfo ci) {
        LevelChunk chunk = (LevelChunk)(Object)this;
        if (chunk.getLevel() instanceof ServerLevel level &&
                RemoteWorks.rejectEntity(level, entity, chunk)) {
            entity.setRemoved();
            ci.cancel();
        }
    }

    // IMMEDIATE and pending-NBT lookups otherwise return the local instance
    // even when registration was refused, bypassing the authoritative map.
    @Inject(method="getBlockEntity(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/chunk/LevelChunk$EntityCreationType;)Lnet/minecraft/world/level/block/entity/BlockEntity;",
            at=@At("RETURN"), cancellable=true)
    private void frontier$hideRejected(BlockPos pos, LevelChunk.EntityCreationType creation,
                                        CallbackInfoReturnable<BlockEntity> ci) {
        BlockEntity result = ci.getReturnValue();
        if (result != null && result.isRemoved() && ((LevelChunk)(Object)this).getLevel() instanceof ServerLevel level
                && RemoteWorks.managed(level,pos)) ci.setReturnValue(null);
    }

    @Inject(method="removeBlockEntity", at=@At("HEAD"), cancellable=true)
    private void frontier$remove(BlockPos pos, CallbackInfo ci) {
        LevelChunk chunk = (LevelChunk)(Object)this;
        if (chunk.getLevel() instanceof ServerLevel level && RemoteWorks.protectEntity(level,pos))
            ci.cancel();
    }
}
