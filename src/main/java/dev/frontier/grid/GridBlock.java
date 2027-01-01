package dev.frontier.grid;

import dev.frontier.core.IndustryLedger;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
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
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

public class GridBlock extends Block implements EntityBlock {
    static final class Generator extends GridBlock {
        Generator(Grid.Kind kind){super(kind);registerDefaultState(defaultBlockState().setValue(dev.frontier.industry.Mill.ASSEMBLED,false).setValue(dev.frontier.industry.Mill.MIRRORED,false));}
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder) {
            super.createBlockStateDefinition(builder);
            builder.add(dev.frontier.industry.Mill.ASSEMBLED,dev.frontier.industry.Mill.MIRRORED);
        }
        @Override protected BlockState rotate(BlockState state,Rotation rotation) {
            return dev.frontier.industry.Mill.formed(state) ? state.setValue(FACING,rotation.rotate(state.getValue(FACING)))
                    : super.rotate(state,rotation);
        }
        @Override protected BlockState mirror(BlockState state,Mirror mirror) {
            return dev.frontier.industry.Mill.formed(state) ? dev.frontier.industry.Mill.mirror(state,mirror)
                    : super.mirror(state,mirror);
        }
    }
    static final DirectionProperty FACING = BlockStateProperties.FACING;
    static final BooleanProperty ACTIVE = BlockStateProperties.LIT;
    final Grid.Kind kind;
    private static final VoxelShape POST = box(1, 0, 1, 15, 16, 15);
    private static final VoxelShape PANEL = box(0, 0, 0, 16, 9, 16);
    private static final VoxelShape[] SOCKETS = {
        box(3, 3, 3, 13, 16, 13), box(3, 0, 3, 13, 13, 13),
        box(3, 3, 3, 13, 13, 16), box(3, 3, 0, 13, 13, 13),
        box(3, 3, 3, 16, 13, 13), box(0, 3, 3, 13, 13, 13)
    };

    GridBlock(Grid.Kind kind) {
        super(Properties.of().mapColor(MapColor.COLOR_CYAN).strength(kind.node() ? 1.4f : 2.8f, 6)
            .requiresCorrectToolForDrops().noOcclusion().sound(SoundType.COPPER)
            .pushReaction(PushReaction.BLOCK)
            .lightLevel(s -> s.getValue(ACTIVE) ? (kind == Grid.Kind.HEARTH ? 10 : 4) : 0));
        this.kind = kind;
        registerDefaultState(stateDefinition.any().setValue(FACING, Direction.NORTH).setValue(ACTIVE, false));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(FACING, ACTIVE);
    }

    @Override public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if(dev.frontier.industry.Mill.formed(state))return dev.frontier.industry.Mill.shape(state);
        return switch (kind) {
            case TAP, HV -> SOCKETS[state.getValue(FACING).ordinal()];
            case TOWER -> POST;
            case POLE -> box(4, 0, 4, 12, 16, 12);
            case SUN -> PANEL;
            default -> super.getShape(state, level, pos, ctx);
        };
    }

    @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        Level level = ctx.getLevel();
        Player player = ctx.getPlayer();
        BlockPos pos = ctx.getClickedPos();
        Direction facing = kind.terminal() ? ctx.getClickedFace() : ctx.getHorizontalDirection().getOpposite();
        if (kind.terminal() && player != null && !ClaimAccess.canEdit(player, pos.relative(facing.getOpposite()))) {
            return null;
        }
        if (kind.terminal() && level instanceof ServerLevel server && player instanceof ServerPlayer builder
            && (!Wiring.allowed(Wiring.land(server, pos), Wiring.team(builder))
                || !Wiring.allowed(Wiring.owner(server, pos.relative(facing.getOpposite())), Wiring.team(builder)))) {
            if (player != null) player.displayClientMessage(Component.translatable("grid.frontier.boundary")
                .withStyle(ChatFormatting.GOLD), true);
            return null;
        }
        if (kind.relay()) {
            CollisionContext check = player == null ? CollisionContext.empty() : CollisionContext.of(player);
            for (int i = 1; i < kind.height(); i++) {
                BlockPos p = pos.above(i);
                if (level.isOutsideBuildHeight(p) || (player != null && !ClaimAccess.canEdit(player, p))
                    || !level.getBlockState(p).canBeReplaced(ctx)
                    || !level.isUnobstructed(kind.column().at(i, facing), p, check)) return null;
            }
        }
        return defaultBlockState().setValue(FACING, facing);
    }

    @Override public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity placer, ItemStack stack) {
        if (placer instanceof ServerPlayer builder && level.getBlockEntity(pos) instanceof GridEntity device)
            IndustryLedger.stamp(device, builder);
        if (kind.relay()) {
            for (int i = 1; i < kind.height(); i++) {
                level.setBlock(pos.above(i), kind.column().at(i, state.getValue(FACING)), UPDATE_ALL);
            }
        } else if (kind.storage() && level.getBlockEntity(pos) instanceof PowerUnit unit) {
            unit.restoreCharge(stack);
        }
    }

    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
        return kind.node() ? new WireNode(pos, state) : new PowerUnit(pos, state);
    }

    @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide) return null;
        return (world, pos, current, entity) -> ((GridEntity) entity).tick((ServerLevel) world);
    }

    @Override protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState next, boolean moved) {
        dev.frontier.industry.Mill.disassemble(state,level,pos,next);
        if (kind.node() && level instanceof ServerLevel server && state.is(next.getBlock())
                && state.getValue(FACING) != next.getValue(FACING) && !level.restoringBlockSnapshots
                && Wiring.registered(server, pos)) Wiring.get(server).network.altered(pos);
        if (!state.is(next.getBlock()) && !level.restoringBlockSnapshots) {
            if (!level.isClientSide && level.getBlockEntity(pos) instanceof GridEntity be) be.dismantle();
            if (kind.relay()) {
                for (int i = 1; i < kind.height(); i++) {
                    BlockPos p = pos.above(i);
                    BlockState column = level.getBlockState(p);
                    if (column.is(kind.column()) && column.getValue(kind.column().part()) == i) {
                        level.removeBlock(p, false);
                    }
                }
            }
        }
        super.onRemove(state, level, pos, next, moved);
    }

    @Override protected boolean hasAnalogOutputSignal(BlockState state) { return !kind.node(); }

    @Override protected int getAnalogOutputSignal(BlockState state, Level level, BlockPos pos) {
        return level.getBlockEntity(pos) instanceof PowerUnit unit ? unit.chargeSignal() : 0;
    }

    @Override protected void neighborChanged(BlockState state, Level level, BlockPos pos, Block from, BlockPos neighborPos, boolean moved) {
        if (!kind.node() && !level.isClientSide && level.getBlockEntity(pos) instanceof PowerUnit unit) unit.checkSignal = true;
    }

    @Override protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level,
            BlockPos pos, Player player, InteractionHand hand, BlockHitResult hit) {
        // Dedicated tools and direct fuel input take priority. Sneak to build against a machine.
        if (kind.fueled() && !stack.isEmpty() && !(stack.getItem() instanceof BlockItem) && PowerUnit.fuelTicks(kind, stack) > 0
                && level.getBlockEntity(pos) instanceof PowerUnit unit) {
            if (!level.isClientSide && dev.frontier.industry.Mill.permits(player,pos,state)) unit.insertFuel(player, stack);
            return ItemInteractionResult.sidedSuccess(level.isClientSide);
        }
        return stack.is(Grid.SPOOL.get()) ? ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION
            : ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if(dev.frontier.industry.Mill.formed(state)&&!dev.frontier.industry.Mill.canInspect(player,pos,state))return InteractionResult.FAIL;
        return GridEntity.interact(level, pos, player);
    }

    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> lines, TooltipFlag flags) {
        lines.add(Component.translatable("grid.frontier.tip." + kind.id).withStyle(ChatFormatting.AQUA));
        if (kind.terminal()) lines.add(Component.translatable("grid.frontier.tip.tap").withStyle(ChatFormatting.GRAY));
        if (kind == Grid.Kind.WIND || kind.relay()) {
            lines.add(Component.translatable("grid.frontier.projection." + kind.id).withStyle(ChatFormatting.GRAY));
        }
        if (kind.storage()) {
            int charge = PowerUnit.itemCharge(stack);
            if (charge > 0) lines.add(Component.translatable("grid.frontier.stored", charge).withStyle(ChatFormatting.GREEN));
        }
    }
}
