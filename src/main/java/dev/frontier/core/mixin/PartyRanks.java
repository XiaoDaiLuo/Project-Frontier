package dev.frontier.core.mixin;

import dev.frontier.core.FtbAccess;
import dev.ftb.mods.ftbteams.api.Team;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** FTB Teams 2101.1.12 mutates the rank map directly, including partial multi-player changes. */
@Pseudo
@Mixin(targets = "dev.ftb.mods.ftbteams.data.PartyTeam", remap = false)
abstract class PartyRanks implements FtbAccess.ObservedParty {
    @Inject(method = {"promote", "demote"}, require = 2, remap = false,
            at = @At(value = "INVOKE", target = "Ljava/util/Map;put(Ljava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;"))
    private void frontier$beforeRankChange(CallbackInfoReturnable<Integer> ci) {
        FtbAccess.revise((Team) (Object) this);
    }
}
