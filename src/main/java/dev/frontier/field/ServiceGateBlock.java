package dev.frontier.field;

import dev.frontier.grid.ClaimAccess;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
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
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/** Retracting safety barrier. On signal loss an occupied threshold delays closing. */
final class ServiceGateBlock extends Block {
    static final BooleanProperty OPEN = BlockStateProperties.OPEN, POWERED = BlockStateProperties.POWERED;
    static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
    static final class Rail extends FenceBlock {
        Rail(Properties props) { super(props); }
        @Override public boolean connectsTo(BlockState state, boolean sturdy, Direction side) {
            if (state.getBlock() instanceof ServiceGateBlock) return side.getAxis()!=state.getValue(FACING).getAxis();
            return super.connectsTo(state,sturdy,side);
        }
    }
    private static final VoxelShape X = box(0,0,6,16,16,10), Z = box(6,0,0,10,16,16);
    private static final VoxelShape WALL_X = box(0,0,6,16,24,10), WALL_Z = box(6,0,0,10,24,16);
    private static final VoxelShape JAMBS_X = Shapes.or(box(0,0,5,3,16,11),box(13,0,5,16,16,11));
    private static final VoxelShape JAMBS_Z = Shapes.or(box(5,0,0,11,16,3),box(5,0,13,11,16,16));
    ServiceGateBlock(Properties props) {
        super(props);
        registerDefaultState(defaultBlockState().setValue(FACING,Direction.NORTH).setValue(OPEN,false).setValue(POWERED,false));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) { b.add(FACING,OPEN,POWERED); }
    @Override protected BlockState rotate(BlockState s, Rotation r) { return s.setValue(FACING, r.rotate(s.getValue(FACING))); }
    @Override protected BlockState mirror(BlockState s, Mirror m) { return s.setValue(FACING, m.mirror(s.getValue(FACING))); }
    private static boolean acrossX(BlockState s) { return s.getValue(FACING).getAxis()==Direction.Axis.Z; }
    @Override protected VoxelShape getShape(BlockState s, BlockGetter g, BlockPos p, CollisionContext c) {
        if (s.getValue(OPEN)) return acrossX(s) ? JAMBS_X : JAMBS_Z;
        return acrossX(s) ? X : Z;
    }
    @Override protected VoxelShape getCollisionShape(BlockState s, BlockGetter g, BlockPos p, CollisionContext c) {
        return s.getValue(OPEN) ? Shapes.empty() : acrossX(s) ? WALL_X : WALL_Z;
    }
    @Override protected boolean isPathfindable(BlockState s, PathComputationType type) { return s.getValue(OPEN) && type!=PathComputationType.WATER; }

    @Override
    public BlockState getStateForPlacement(BlockPlaceContext c) {
        boolean powered = c.getLevel().hasNeighborSignal(c.getClickedPos());
        return defaultBlockState().setValue(FACING,c.getHorizontalDirection()).setValue(OPEN,powered).setValue(POWERED,powered);
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState s, Level level, BlockPos p, Player player, BlockHitResult hit) {
        if (!player.getMainHandItem().isEmpty()) return InteractionResult.PASS;
        if (!level.isClientSide) {
            if (!ClaimAccess.canEdit(player,p)) return InteractionResult.FAIL;
            if (s.getValue(POWERED)) player.displayClientMessage(Field.text("gate.power"),true);
            else if (!change(s,level,p,!s.getValue(OPEN),false)) player.displayClientMessage(Field.text("gate.wait"),true);
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    private boolean change(BlockState s, Level level, BlockPos p, boolean open, boolean powered) {
        if (!open) {
            AABB body=(acrossX(s)?WALL_X:WALL_Z).bounds().move(p);
            if (!level.getEntitiesOfClass(LivingEntity.class,body,e->e.isAlive() && !e.isSpectator()).isEmpty()) return false;
        }
        level.setBlock(p,s.setValue(OPEN,open).setValue(POWERED,powered),Block.UPDATE_ALL);
        if (open != s.getValue(OPEN)) level.playSound(null,p,open?SoundEvents.IRON_DOOR_OPEN:SoundEvents.IRON_DOOR_CLOSE,
            SoundSource.BLOCKS,.45F,1.12F);
        return true;
    }

    private void signal(BlockState state,Level level,BlockPos p) {
        if (level.isClientSide) return;
        boolean active=level.hasNeighborSignal(p);
        if (active!=state.getValue(POWERED) && !change(state,level,p,active,active)) level.scheduleTick(p,this,10);
    }

    @Override protected void neighborChanged(BlockState s, Level l, BlockPos p, Block b, BlockPos from, boolean moving) { signal(s,l,p); }
    @Override protected void tick(BlockState s, ServerLevel l, BlockPos p, RandomSource random) { signal(s,l,p); }

    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tips, TooltipFlag flags) {
        tips.add(Field.text("gate.guide").copy().withStyle(ChatFormatting.GRAY));
    }
}
