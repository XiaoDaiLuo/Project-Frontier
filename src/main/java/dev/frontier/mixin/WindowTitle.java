package dev.frontier.mixin;

import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.neoforged.fml.loading.LoadingModList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Covers the initial GLFW window and subsequent title updates on world changes. */
@Mixin(Minecraft.class)
abstract class WindowTitle {
    @Inject(method = "createTitle", at = @At("HEAD"), cancellable = true, require = 1)
    private void frontier$title(CallbackInfoReturnable<String> result) {
        // The first window is created before ClientModLoader.begin populates ModList.
        for (var mod : LoadingModList.get().getMods()) {
            if ("frontier".equals(mod.getModId())) {
                result.setReturnValue("Project Frontier " + mod.getVersion()
                        + " | Minecraft " + SharedConstants.getCurrentVersion().getName());
                return;
            }
        }
    }
}
