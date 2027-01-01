package dev.frontier.core.mixin;

import dev.frontier.core.FtbAccess;
import dev.ftb.mods.ftbchunks.api.ClaimedChunk;
import dev.ftb.mods.ftbchunks.api.ClaimedChunkManager;
import dev.ftb.mods.ftblibrary.math.ChunkDimPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Pseudo
@Mixin(targets = "dev.ftb.mods.ftbchunks.data.ClaimedChunkManagerImpl", remap = false)
abstract class ClaimRegistry implements FtbAccess.ObservedManager {
    @Inject(method = "unregisterClaim", at = @At("HEAD"), remap = false)
    private void frontier$beforeRemoval(ChunkDimPos pos, CallbackInfo ci) {
        FtbAccess.changing(((ClaimedChunkManager) (Object) this).getChunk(pos));
    }

    @Inject(method = "registerClaim", at = @At("HEAD"), remap = false)
    private void frontier$beforeReplacement(ChunkDimPos pos, ClaimedChunk next, CallbackInfo ci) {
        // A fresh claim also invalidates same-tick wilderness lookups. This never revokes a binding.
        var old = ((ClaimedChunkManager) (Object) this).getChunk(pos);
        if (old != next) FtbAccess.changing(old != null ? old : next);
    }
}
