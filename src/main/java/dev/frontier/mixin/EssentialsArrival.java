package dev.frontier.mixin;

import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * FTB Essentials 2101.1.10 can finish a warm-up or accept a request after the
 * listener's movement origin has already been sampled. A local client can then
 * acknowledge the arrival and move again in that same tick. Use the position
 * actually accepted by ServerPlayer as the new starting point for that tick.
 * This hook runs only after FTB has called the vanilla teleport operation.
 */
@Pseudo
@Mixin(targets="dev.ftb.mods.ftbessentials.util.TeleportPos", remap=false)
abstract class EssentialsArrival {
    @Inject(method="actuallyTeleport(Lnet/minecraft/server/level/ServerPlayer;)Ldev/ftb/mods/ftbessentials/api/TeleportResult;",
        at=@At(value="INVOKE", target="Lnet/minecraft/server/level/ServerPlayer;teleportTo(Lnet/minecraft/server/level/ServerLevel;DDDFF)V",
               shift=At.Shift.AFTER, remap=false), require=0, remap=false)
    private void frontier$afterFtbArrival(ServerPlayer player, CallbackInfoReturnable<?> result) {
        if (player.connection != null) {
            player.connection.resetPosition();
            com.mojang.logging.LogUtils.getLogger().debug("Frontier synchronized FTB arrival");
        }
    }
}

