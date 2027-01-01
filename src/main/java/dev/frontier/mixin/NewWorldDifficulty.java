package dev.frontier.mixin;

import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameRules;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldCreationUiState.class)
abstract class NewWorldDifficulty {
    @Shadow private Difficulty difficulty;
    @Shadow private GameRules gameRules;

    // A fresh form gets defaults once. Recreate then copies the source world's
    // difficulty and rules. Reopening a tab keeps the player's choices.
    @Inject(method = "<init>", at = @At("RETURN"), require = 1)
    private void frontier$worldDefaults(CallbackInfo ci) {
        this.difficulty = Difficulty.PEACEFUL;
        this.gameRules.getRule(GameRules.RULE_KEEPINVENTORY).set(true, null);
    }
}
