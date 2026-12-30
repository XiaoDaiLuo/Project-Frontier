package dev.frontier.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.frontier.client.GameWindow;
import java.util.function.LongSupplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** The fallback handoff creates the one game window on the main render thread. */
@Mixin(targets="net.neoforged.neoforge.client.loading.NoVizFallback", remap=false)
abstract class WindowHandoff {
    @ModifyReturnValue(method="windowHandoff", at=@At("RETURN"), require=1)
    private static LongSupplier frontier$selectContext(LongSupplier create) {
        return () -> GameWindow.open(create);
    }
}

