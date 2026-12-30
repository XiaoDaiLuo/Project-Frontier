package dev.frontier.mixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Flush a pending hotbar change using vanilla's own slot cache before
 * asking the server to accept a setting for the newly selected machine. */
@Mixin(MultiPlayerGameMode.class)
public interface PlacementSlot {
    @Invoker("ensureHasSentCarriedItem")
    void frontier$syncSlot();
}
