package dev.frontier.remote.mixin;

import dev.frontier.remote.RemoteWorks;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Vanilla returns a filled bucket even if removing the block failed. */
@Mixin(LiquidBlock.class)
abstract class GuardedLiquid {
    @Inject(method="pickupBlock", at=@At("HEAD"), cancellable=true)
    private void frontier$well(Player player, LevelAccessor level, BlockPos pos, BlockState state,
                               CallbackInfoReturnable<ItemStack> result) {
        if (level instanceof ServerLevel world && RemoteWorks.managed(world,pos)) result.setReturnValue(ItemStack.EMPTY);
    }
}
