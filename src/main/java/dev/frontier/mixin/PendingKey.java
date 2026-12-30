package dev.frontier.mixin;

import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Inspect a queued hotbar selection without consuming another binding's click. */
@Mixin(KeyMapping.class)
public interface PendingKey {
    @Accessor("clickCount")
    int frontier$pendingClicks();
}
