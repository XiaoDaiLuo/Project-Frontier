package dev.frontier.field;

import dev.frontier.industry.Mill;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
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
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

public final class DrillBlock extends Block implements EntityBlock {
    public static final BooleanProperty LIT = BlockStateProperties.LIT;
    private static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    private static final VoxelShape BODY = Shapes.or(box(0,0,0,16,3,16), box(1,3,1,15,14,15), box(3,14,3,13,16,13));
    public final boolean turbo;

    DrillBlock(boolean turbo, Properties props) {
        super(props);
        this.turbo = turbo;
        registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH).setValue(LIT, false).setValue(Mill.ASSEMBLED,false).setValue(Mill.MIRRORED,false).setValue(BlockStateProperties.WATERLOGGED,false));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> b) { b.add(FACING, LIT, Mill.ASSEMBLED, Mill.MIRRORED, BlockStateProperties.WATERLOGGED); }
    @Override public BlockState getStateForPlacement(BlockPlaceContext c) { return defaultBlockState().setValue(FACING, c.getHorizontalDirection().getOpposite()); }
    @Override protected BlockState rotate(BlockState s, Rotation r) { return s.setValue(FACING, r.rotate(s.getValue(FACING))); }
    @Override protected BlockState mirror(BlockState s, Mirror m) { return Mill.formed(s) ? Mill.mirror(s,m) : s.setValue(FACING, m.mirror(s.getValue(FACING))); }
    @Override protected VoxelShape getShape(BlockState s, BlockGetter b, BlockPos p, CollisionContext c) { return Mill.formed(s)?Mill.shape(s):BODY; }
    @Override protected net.minecraft.world.level.material.FluidState getFluidState(BlockState s) {
        return s.getValue(BlockStateProperties.WATERLOGGED)?net.minecraft.world.level.material.Fluids.WATER.getSource(false):super.getFluidState(s);
    }
    @Override public BlockEntity newBlockEntity(BlockPos p, BlockState state) { return new DrillEntity(p, state); }

    @Override
    public <T extends BlockEntity> BlockEntityTicker<T> getTicker(Level level, BlockState state, BlockEntityType<T> type) {
        if (level.isClientSide || type != Field.DRILL_ENTITY.get()) return null;
        return (l, p, s, entity) -> ((DrillEntity)entity).tick(l, p, s);
    }

    @Override
    protected void onRemove(BlockState state, Level level, BlockPos pos, BlockState next, boolean moving) {
        Mill.disassemble(state,level,pos,next);
        if (!state.is(next.getBlock()) && !level.restoringBlockSnapshots && !level.isClientSide && level.getBlockEntity(pos) instanceof DrillEntity drill) {
            ItemStack stack = drill.emptyOnRemoval();
            if (!stack.isEmpty()) popResource(level, pos, stack);
        }
        super.onRemove(state, level, pos, next, moving);
    }

    @Override
    protected void neighborChanged(BlockState state, Level level, BlockPos p, Block neighbor, BlockPos from, boolean moving) {
        if (!level.isClientSide && level.getBlockEntity(p) instanceof DrillEntity drill) drill.signalDirty = true;
    }

    @Override protected boolean hasAnalogOutputSignal(BlockState s) { return true; }
    @Override protected int getAnalogOutputSignal(BlockState s, Level level, BlockPos p) {
        return level.getBlockEntity(p) instanceof DrillEntity drill ? drill.comparator() : 0;
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack held, BlockState state, Level level, BlockPos pos,
                                              Player player, InteractionHand hand, BlockHitResult hit) {
        if (!turbo && player.isShiftKeyDown() && held.is(dev.frontier.industry.Industry.item("process_card"))) {
            if (player instanceof net.minecraft.server.level.ServerPlayer sp && level.getBlockEntity(pos) instanceof DrillEntity drill
                    && Mill.permits(player, pos, state)) drill.tune(sp);
            return ItemInteractionResult.sidedSuccess(level.isClientSide);
        }
        return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (!level.isClientSide && level.getBlockEntity(pos) instanceof DrillEntity drill) {
            if (!Mill.permits(player,pos,state)) return InteractionResult.FAIL;
            drill.interact(player);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    public void animateTick(BlockState state, Level level, BlockPos pos, RandomSource r) {
        if (state.getValue(LIT) && r.nextInt(4) == 0) {
            level.addParticle(ParticleTypes.ELECTRIC_SPARK, pos.getX() + .5, pos.getY() + .14, pos.getZ() + .5,
                (r.nextDouble() - .5) * .3, .06, (r.nextDouble() - .5) * .3);
        }
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tips, TooltipFlag flag) {
        tips.add(Field.text("drill.hint", turbo ? 160 : 24).copy().withStyle(ChatFormatting.AQUA));
        if (turbo) tips.add(Field.text("drill.turbo").copy().withStyle(ChatFormatting.LIGHT_PURPLE));
        else tips.add(Component.translatable("tech.frontier.drill").withStyle(ChatFormatting.GREEN));
        tips.add(Field.text("drill.use").copy().withStyle(ChatFormatting.GRAY));
    }
}
