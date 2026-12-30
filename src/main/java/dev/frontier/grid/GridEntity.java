package dev.frontier.grid;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;

public abstract class GridEntity extends BlockEntity implements MenuProvider {
    final Grid.Kind kind;
    final int phase;
    private long marked = Long.MIN_VALUE;

    GridEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
        super(type, pos, state);
        kind = ((GridBlock) state.getBlock()).kind;
        phase = Math.floorMod(Long.hashCode(net.minecraft.util.Mth.getSeed(pos)), 2400);
    }

    abstract void tick(ServerLevel level);
    abstract void dismantle();
    abstract int reading(int channel);

    /** Read-only telemetry. Uses the circuit's last accounting without loading any neighbours. */
    public int meterCode() { return (kind.node() ? 32 : 40) + reading(GridMenu.STATUS); }
    public int meterValue() { return reading(kind.node() ? GridMenu.FLOW : kind.storage() ? GridMenu.SENT : GridMenu.PRODUCED); }
    public int meterExtra() { return reading(kind.node() ? GridMenu.LIMIT : GridMenu.ENERGY); }

    /** One short, translated line requested only by the HUD for the aimed block. */
    public Component status() {
        int state = reading(GridMenu.STATUS);
        if (kind.node()) {
            if (state == 6) return Component.translatable("grid.frontier.wire.claim").withStyle(ChatFormatting.GOLD);
            var title = Component.translatable("grid.frontier.line_status." + state);
            if (kind.terminal()) return title.append(" · ").append(Component.translatable(
                "grid.frontier.role." + reading(GridMenu.FUNCTION))).withStyle(ChatFormatting.AQUA);
            return title.append(" · " + reading(GridMenu.FLOW) + " / " + reading(GridMenu.LIMIT) + " FE/t")
                .withStyle(ChatFormatting.AQUA);
        }
        var title = Component.translatable("grid.frontier.status." + state);
        if (kind.storage()) return title.append(" · +" + reading(GridMenu.RECEIVED) + " / −" + reading(GridMenu.SENT)
            + " FE/t").withStyle(ChatFormatting.AQUA);
        return title.append(" · " + reading(GridMenu.PRODUCED) + " FE/t")
            .withStyle(state == 0 ? ChatFormatting.AQUA : ChatFormatting.GOLD);
    }

    // A changing buffer must be persisted, but comparator notifications only matter
    // on crossing a charge threshold. Do not trigger neighbor updates per FE transfer.
    final void energyChanged() {
        if (level != null && !level.isClientSide && marked != level.getGameTime()) {
            marked = level.getGameTime();
            level.blockEntityChanged(worldPosition);
        }
    }

    static InteractionResult interact(Level world, BlockPos pos, Player player) {
        if (!world.isClientSide && player instanceof ServerPlayer serverPlayer
            && world.getBlockEntity(pos) instanceof GridEntity unit) {
            if (player.isShiftKeyDown() && unit instanceof WireNode tap && unit.kind.terminal()) {
                if (tap.canModify(player)) tap.cycle(player);
            } else if (!unit.kind.fueled() || ClaimAccess.canEdit(player, pos)) {
                serverPlayer.openMenu(unit, buf -> buf.writeEnum(unit.kind));
            }
        }
        return InteractionResult.sidedSuccess(world.isClientSide);
    }

    @Override public boolean onlyOpCanSetNbt() { return true; }

    @Override public Component getDisplayName() { return getBlockState().getBlock().getName(); }

    @Override public GridMenu createMenu(int id, Inventory inventory, Player player) {
        return GridMenu.server(id, inventory, this);
    }
}
