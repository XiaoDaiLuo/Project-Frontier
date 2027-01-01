package dev.frontier.mixin;

import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.storage.PrimaryLevelData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Dedicated servers only. Existing saves use parse() and the private constructor.
 * Integrated servers take the player's rules from the world creation form. */
@Mixin(PrimaryLevelData.class)
abstract class NewServerWorldRules {
    @Shadow public abstract GameRules getGameRules();

    @Inject(method = "<init>(Lnet/minecraft/world/level/LevelSettings;"
            + "Lnet/minecraft/world/level/levelgen/WorldOptions;"
            + "Lnet/minecraft/world/level/storage/PrimaryLevelData$SpecialWorldProperty;"
            + "Lcom/mojang/serialization/Lifecycle;)V", at = @At("RETURN"), require = 1)
    private void frontier$newServerWorldRules(CallbackInfo ci) {
        getGameRules().getRule(GameRules.RULE_KEEPINVENTORY).set(true, null);
    }
}
