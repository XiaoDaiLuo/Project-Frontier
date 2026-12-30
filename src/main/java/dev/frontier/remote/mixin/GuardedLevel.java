package dev.frontier.remote.mixin;

import dev.frontier.remote.RemoteWorks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** destroyBlock emits drops before it tries to write the replacement block.
 * A write veto alone would still give the caller the original block's loot. */
@Mixin(Level.class)
abstract class GuardedLevel {
    @Inject(method="destroyBlock(Lnet/minecraft/core/BlockPos;ZLnet/minecraft/world/entity/Entity;I)Z",
            at=@At("HEAD"), cancellable=true)
    private void frontier$beforeDrops(BlockPos pos, boolean drops, Entity cause, int depth,
                                      CallbackInfoReturnable<Boolean> result) {
        if ((Object)this instanceof ServerLevel level && RemoteWorks.protectDrops(level,pos))
            result.setReturnValue(false);
    }
}
