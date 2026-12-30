package dev.frontier.remote.mixin;

import dev.frontier.remote.RetiringInventory;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.neoforge.items.IItemHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The single-crate same-chunk InvWrapper otherwise ignores retirement. */
@Mixin(targets="dev.frontier.industry.IndustrialCrate$Storage", remap=false)
abstract class GuardedCrate {
    @Inject(method="items", at=@At("RETURN"), cancellable=true)
    private void frontier$wrap(Direction side, CallbackInfoReturnable<IItemHandler> result) {
        if (result.getReturnValue() != null)
            result.setReturnValue(new RetiringInventory((BlockEntity)(Object)this,result.getReturnValue()));
    }
}
