package dev.frontier.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.seibel.distanthorizons.core.level.ClientLevelModule;
import net.neoforged.fml.ModList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/**
 * DH 3.5.0 starts its update queue while constructing the data provider,
 * before either client level assigns its final clientside module. A false
 * readiness check lets the queue retry next pass, before taking any work.
 */
@Pseudo
@Mixin(targets={
        "com.seibel.distanthorizons.core.level.DhClientServerLevel",
        "com.seibel.distanthorizons.core.level.DhClientLevel"
}, remap=false)
abstract class LodClientReadiness {
    @WrapOperation(method="isRendering()Z", require=0, remap=false,
            at=@At(value="INVOKE", target="Lcom/seibel/distanthorizons/core/level/ClientLevelModule;isRendering()Z"))
    private boolean frontier$checkLodReadiness(ClientLevelModule module, Operation<Boolean> isRendering) {
        if (module == null) {
            var dh = ModList.get().getModContainerById("distanthorizons");
            if (dh.isPresent() && "3.5.0".equals(dh.get().getModInfo().getVersion().toString())) return false;
        }
        return isRendering.call(module);
    }
}
