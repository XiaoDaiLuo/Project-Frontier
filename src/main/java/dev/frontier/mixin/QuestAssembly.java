package dev.frontier.mixin;

import dev.frontier.industry.Mill;
import dev.frontier.industry.MillShell;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** Keep the original FTB interaction target and let FTB handle team progress,
 * prerequisites, repeatability and rewards. No synthetic click or double use. */
@Pseudo
@Mixin(targets="dev.ftb.mods.ftbquests.FTBQuestsEventHandler",remap=false)
abstract class QuestAssembly {
    @ModifyVariable(method="playerInteractBlock", at=@At("HEAD"), ordinal=0, argsOnly=true, remap=false)
    private BlockPos frontier$controller(BlockPos point,Player player,InteractionHand hand,BlockPos hit,Direction face) {
        var level=player.level();
        if(!level.hasChunkAt(point))return point;
        var state=level.getBlockState(point);
        if(!(state.getBlock() instanceof MillShell)||!Mill.permits(player,point,state))return point;
        var origin=Mill.anchor(point,state);
        var core=level.getBlockState(origin);
        return Mill.formed(core) && Mill.key(core).equals(Mill.key(state)) && Mill.facing(core)==Mill.facing(state)?origin:point;
    }
}

