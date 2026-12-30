package dev.frontier.mixin;

import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.Difficulty;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldCreationUiState.class)
abstract class NewWorldDifficulty {
    @Shadow private Difficulty difficulty;

    // Recreating a world restores its saved difficulty after construction. Reopening a tab reuses this state.
    @Inject(method = "<init>", at = @At("RETURN"), require = 1)
    private void frontier$defaultDifficulty(CallbackInfo ci) {
        this.difficulty = Difficulty.PEACEFUL;
    }
}
