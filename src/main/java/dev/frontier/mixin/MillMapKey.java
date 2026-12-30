package dev.frontier.mixin;

import dev.frontier.industry.MillPreview;
import net.minecraft.client.KeyMapping;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** FTB Chunks 2101.1.25 handles open-map directly on key down. Leave its
 * options, other bindings, screen shortcuts and all other listeners alone. */
@Pseudo
@Mixin(targets="dev.ftb.mods.ftbchunks.client.FTBChunksClient",remap=false)
abstract class MillMapKey {
    @Inject(method="doesKeybindMatch(Lnet/minecraft/client/KeyMapping;III)Z",
            at=@At("RETURN"),cancellable=true,remap=false,require=1)
    private static void frontier$map(KeyMapping mapping,int key,int scan,int mods,CallbackInfoReturnable<Boolean> result) {
        if(result.getReturnValueZ() && "key.ftbchunks.map".equals(mapping.getName())
                && MillPreview.usesMapKey(mapping,key,scan))result.setReturnValue(false);
    }
}
