package dev.frontier.remote.mixin;

import dev.frontier.remote.ShutdownBudget;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.Slice;

/**
 * 21.1.268: an unload callback can requeue itself while a generation reference
 * remains. The next closing pass pumps that work, but an always-true supplier
 * can trap the server in the current pass. Leave the hasWork loop, ticking flag,
 * waitUntilNextTick and final save/flush completely under vanilla's control.
 */
@Mixin(MinecraftServer.class)
abstract class ShutdownYield {
    @ModifyArg(method = "stopServer()V", index = 0,
            slice = @Slice(
                    from = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerChunkCache;removeTicketsOnClosing()V"),
                    to = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;waitUntilNextTick()V")),
            at = @At(value = "INVOKE", ordinal = 0,
                    target = "Lnet/minecraft/server/level/ServerChunkCache;tick(Ljava/util/function/BooleanSupplier;Z)V"),
            require = 0, expect = 1)
    private BooleanSupplier frontier$yieldOnShutdown(BooleanSupplier original) {
        return ShutdownBudget.closingPass(original);
    }
}
