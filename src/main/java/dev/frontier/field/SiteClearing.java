package dev.frontier.field;

import dev.frontier.grid.ClaimAccess;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.common.util.TriState;
import net.neoforged.neoforge.event.entity.player.PlayerInteractEvent;

/** Explicit brush clearing, never an automatic bulldozer. Only the four vanilla
 * grass/fern blocks qualify. Every root goes through the real player break event. */
final class SiteClearing {
    private SiteClearing() {}

    private static boolean brush(BlockState state) {
        return state.is(Blocks.SHORT_GRASS) || state.is(Blocks.TALL_GRASS)
            || state.is(Blocks.FERN) || state.is(Blocks.LARGE_FERN);
    }

    static void use(PlayerInteractEvent.RightClickBlock event) {
        var player = event.getEntity();
        var tool = event.getItemStack();
        if (event.getHand() != InteractionHand.MAIN_HAND || !tool.is(ItemTags.HOES)
                || !player.isShiftKeyDown() || player instanceof FakePlayer || player.isSpectator()
                || !player.mayBuild() || event.getUseBlock() == TriState.FALSE || event.getUseItem() == TriState.FALSE)
            return;
        var level = event.getLevel();
        var hit = event.getPos();
        var target = level.getBlockState(hit);
        if (!brush(target)) return; // Bare soil keeps normal tilling, even when crouched.
        event.setCancellationResult(InteractionResult.sidedSuccess(level.isClientSide));
        event.setCanceled(true);
        if (!(player instanceof ServerPlayer sp) || !ClaimAccess.canEdit(sp, hit)
                || sp.getCooldowns().isOnCooldown(tool.getItem())) return;
        var center = target.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
            && target.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER ? hit.below() : hit;
        int count = 0;
        for (var cursor : BlockPos.betweenClosed(center.offset(-2,-1,-2), center.offset(2,1,2))) {
            if (tool.isEmpty() || sp.getMainHandItem() != tool) break;
            var pos = cursor.immutable();
            if (!level.hasChunkAt(pos)) continue;
            var state = level.getBlockState(pos);
            if (!brush(state) || !ClaimAccess.canEdit(sp, pos)) continue;
            if (state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF)
                    && (state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER
                        || !ClaimAccess.canEdit(sp, pos.above()))) continue;
            if (sp.gameMode.destroyBlock(pos)) count++;
        }
        if (count > 0) {
            if (!tool.isEmpty()) sp.getCooldowns().addCooldown(tool.getItem(), 6);
            sp.displayClientMessage(Component.translatable("field.frontier.cleared", count), true);
        }
    }
}
