package dev.frontier.haul;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.industry.Industry;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.*;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.*;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.*;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.*;

abstract class Station extends Block implements EntityBlock {
    static final DirectionProperty FACE = BlockStateProperties.HORIZONTAL_FACING;
    static final EnumProperty<Kind> PORT = EnumProperty.create("port",Kind.class);
    private static final VoxelShape PLINTH = box(0,0,0,16,11,16);
    private static final VoxelShape CAB = Shapes.or(PLINTH,box(1,11,1,15,16,15));
    private static final VoxelShape TRAY = Shapes.or(PLINTH,box(1,11,1,15,14,15));
    private static final VoxelShape SOCKET = Shapes.or(PLINTH,box(1,11,1,15,12,15),box(4,12,0,12,15,16));
    private static final VoxelShape SOCKET_X = Shapes.or(PLINTH,box(1,11,1,15,12,15),box(0,12,4,16,15,12));
    enum Kind implements StringRepresentable {
        DRY, TANK, POWER;
        public String getSerializedName() { return name().toLowerCase(Locale.ROOT); }
        Item insert() { return Industry.item(this==TANK ? "valve" : "haul_cell"); }
    }
    static final class Head extends Station {
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) {
            b.add(FACE);
        }
    }
    static final class Bay extends Station {
        Bay() { registerDefaultState(defaultBlockState().setValue(PORT,Kind.DRY)); }
        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> b) {
            b.add(FACE,PORT);
        }
    }

    Station() {
        super(Properties.of().strength(2.5f,1200f).sound(SoundType.COPPER).noOcclusion().requiresCorrectToolForDrops()
                .pushReaction(PushReaction.BLOCK));
        registerDefaultState(defaultBlockState().setValue(FACE,Direction.NORTH));
    }
    @Override protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        if (this instanceof Head) return CAB;
        if (state.getValue(PORT)==Kind.DRY) return TRAY;
        return state.getValue(FACE).getAxis()==Direction.Axis.X ? SOCKET_X : SOCKET;
    }
    @Override public BlockState getStateForPlacement(BlockPlaceContext ctx) {
        Direction face = ctx.getHorizontalDirection();
        if (this instanceof Bay) {
            Direction aligned = null;
            for (Direction d : Direction.Plane.HORIZONTAL) {
                BlockPos center = ctx.getClickedPos().relative(d,2);
                if (dev.frontier.sky.ClientChunks.loaded(ctx.getLevel(),center) && ctx.getLevel().getBlockState(center).is(Haul.BEAM.get())) {
                    if (aligned!=null) { aligned = null; break; }
                    aligned = d;
                }
            }
            if (aligned!=null) face = aligned;
        }
        return defaultBlockState().setValue(FACE,face);
    }
    @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) { return new Shell(pos,state); }

    @Override public void setPlacedBy(Level w, BlockPos p, BlockState s, LivingEntity who, ItemStack stack) {
        if (who instanceof ServerPlayer player && w instanceof ServerLevel level && level.dimension()==Level.OVERWORLD
                && level.getBlockEntity(p) instanceof Shell shell) {
            shell.stamp = UUID.randomUUID();
            shell.setChanged();
            Yard.of(level).sign(player,shell);
        }
    }

    @Override protected void onRemove(BlockState state, Level w, BlockPos p, BlockState next, boolean moving) {
        if (w instanceof ServerLevel level && level.dimension()==Level.OVERWORLD && !next.is(this))
            Yard.of(level).removed(p);
        super.onRemove(state,w,p,next,moving);
    }

    @Override protected ItemInteractionResult useItemOn(ItemStack held, BlockState state, Level world,
            BlockPos pos, Player who, InteractionHand hand, BlockHitResult hit) {
        if (hand!=InteractionHand.MAIN_HAND || held.isEmpty()) return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        if (held.getItem() instanceof BlockItem && !held.is(Haul.BEAM.get().asItem()))
            return ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION;
        if (who instanceof ServerPlayer player) use(player,pos,held);
        return ItemInteractionResult.sidedSuccess(world.isClientSide);
    }
    @Override protected InteractionResult useWithoutItem(BlockState state, Level world, BlockPos pos,
                                                          Player who, BlockHitResult hit) {
        if (who instanceof ServerPlayer player) use(player,pos,ItemStack.EMPTY);
        return InteractionResult.sidedSuccess(world.isClientSide);
    }
    private void use(ServerPlayer player, BlockPos pos, ItemStack held) {
        ServerLevel level = player.serverLevel();
        if (level.dimension()!=Level.OVERWORLD || !ClaimAccess.canEdit(player,pos)
                || !(level.getBlockEntity(pos) instanceof Shell shell)) return;
        Yard yard = Yard.of(level);
        try {
            UUID team = IndustryLedger.team(player);
            Yard.require(team!=null && IndustryLedger.member(player,team)
                    && IndustryLedger.owns(level,pos,team),"claim");
            Yard.require(IndustryLedger.unlocked(level.getServer(),team,"M5"),"m5");
            yard.sign(player,shell);
            var site = yard.sites.get(pos);
            Yard.require(site!=null && IndustryLedger.same(site.team,team) && site.stamp.equals(shell.stamp),"stale");
            if (this instanceof Bay && (held.is(Kind.TANK.insert()) || held.is(Kind.POWER.insert())
                    || held.isEmpty() && player.isShiftKeyDown())) yard.fit(player,site,held);
            else if (this instanceof Head && !held.isEmpty() && Consist.vehicle(held)!=null)
                yard.attach(player,site,held);
            else Panel.open(player,site);
        } catch (Yard.Failure failure) {
            player.displayClientMessage(failure.text,true);
        }
    }
    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext context, List<Component> lines, TooltipFlag f) {
        lines.add(Component.translatable("haul.tip."+(this instanceof Head ? "head" : "bay")));
    }

    /** A station is just a physical incarnation. Never store a second inventory here. */
    static final class Shell extends BlockEntity {
        UUID stamp;
        Shell(BlockPos pos, BlockState state) { super(Haul.SHELL.get(),pos,state); }
        @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider lookup) {
            super.saveAdditional(tag,lookup);
            if (stamp!=null) tag.putUUID("Stamp",stamp);
        }
        @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider lookup) {
            super.loadAdditional(tag,lookup);
            stamp = tag.hasUUID("Stamp") ? tag.getUUID("Stamp") : null;
        }
    }
}
