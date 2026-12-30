package dev.frontier.mixin;

import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Covers the initial GLFW window and subsequent title updates on world changes. */
@Mixin(Minecraft.class)
abstract class WindowTitle {
    @Inject(method = "createTitle", at = @At("HEAD"), cancellable = true, require = 1)
    private void frontier$title(CallbackInfoReturnable<String> result) {
        result.setReturnValue("Project Frontier 1.2.0-beta.1 | Minecraft 1.21.1");
    }
}
