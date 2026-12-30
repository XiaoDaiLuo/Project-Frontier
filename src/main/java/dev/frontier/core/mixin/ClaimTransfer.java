package dev.frontier.core.mixin;

import dev.frontier.core.FtbAccess;
import dev.ftb.mods.ftbchunks.api.ClaimedChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** transferClaims swaps the owner in place without changing the timestamp or firing a claim event. */
@Pseudo
@Mixin(targets = "dev.ftb.mods.ftbchunks.data.ClaimedChunkImpl", remap = false)
abstract class ClaimTransfer implements FtbAccess.ObservedClaim {
    @Inject(method = "setTeamData", at = @At("HEAD"), remap = false)
    private void frontier$beforeTransfer(CallbackInfo ci) {
        FtbAccess.changing((ClaimedChunk) (Object) this);
    }
}
