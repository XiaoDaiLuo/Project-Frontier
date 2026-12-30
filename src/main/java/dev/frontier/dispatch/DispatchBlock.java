package dev.frontier.dispatch;

import dev.frontier.grid.ClaimAccess;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

public final class DispatchBlock extends Block implements EntityBlock {
    public static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    public static final BooleanProperty LIT = BlockStateProperties.LIT;
    private static final VoxelShape BODY = box(1, 0, 1, 15, 16, 15);

    DispatchBlock() {
        super(Properties.of().strength(2.8f, 1200f).sound(SoundType.COPPER).noOcclusion()
            .requiresCorrectToolForDrops().pushReaction(PushReaction.BLOCK)
            .lightLevel(s -> s.getValue(LIT) ? 8 : 0));
        registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH).setValue(LIT, false));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, LIT);
    }

    @Override protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return BODY;
    }

    @Override protected BlockState rotate(BlockState state, Rotation rot) {
        return state.setValue(FACING, rot.rotate(state.getValue(FACING)));
    }

    @Override protected BlockState mirror(BlockState state, Mirror mirror) {
        return rotate(state, mirror.getRotation(state.getValue(FACING)));
    }

    @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        if (ctx.getLevel() instanceof ServerLevel world) {
            var player = ctx.getPlayer();
            if (player != null && !ClaimAccess.canEdit(player, ctx.getClickedPos())) return null;
            var ticket = DispatchArchive.ticket(ctx.getItemInHand());
            if (ticket != null && (player == null || !DispatchArchive.get(world).contains(ticket))) {
                if (player != null) player.displayClientMessage(
                    Component.literal("§e本存档中没有这份封存记录，或它已经恢复。"), true);
                return null;
            }
        }
        return defaultBlockState().setValue(FACING, ctx.getHorizontalDirection().getOpposite());
    }

    @Override public void setPlacedBy(Level level, BlockPos pos, BlockState state,
            @Nullable LivingEntity placer, ItemStack stack) {
        if (level instanceof ServerLevel && level.getBlockEntity(pos) instanceof DispatchBoard board) {
            board.placed(DispatchArchive.ticket(stack));
        }
    }

    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return new DispatchBoard(pos, state);
    }

    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
            Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide || type != Dispatch.TYPE.get()) return null;
        return (world, pos, current, entity) -> ((DispatchBoard) entity).tick((ServerLevel) world);
    }

    @Override protected void neighborChanged(BlockState state, Level world, BlockPos pos,
            Block block, BlockPos from, boolean moving) {
        if (world instanceof ServerLevel && world.getBlockEntity(pos) instanceof DispatchBoard board)
            board.signalDirty = true;
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level world, BlockPos pos,
            Player player, BlockHitResult hit) {
        if (!player.getMainHandItem().isEmpty()) return InteractionResult.PASS;
        if (player instanceof ServerPlayer sender && world.getBlockEntity(pos) instanceof DispatchBoard board
                && board.canUse(player)) {
            sender.openMenu(board, buf -> buf.writeBlockPos(pos));
        }
        return InteractionResult.sidedSuccess(world.isClientSide);
    }

    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext context,
            List<Component> lines, TooltipFlag flag) {
        if (DispatchArchive.ticket(stack) != null)
            lines.add(Component.literal("§6已封存 · 在原存档放置一次，恢复进度与纪录。"));
        lines.add(Component.literal("§b空手右击选择合同。确认后六面收货，每轮 30 秒。"));
        lines.add(Component.literal("§7红石暂停计时和收货。用镐拆下可封存进度。"));
    }
}
