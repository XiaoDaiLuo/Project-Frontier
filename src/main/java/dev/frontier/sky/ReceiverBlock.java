package dev.frontier.sky;

import java.util.stream.IntStream;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jetbrains.annotations.Nullable;

/** One socket BE at the south lip, twenty ordinary blocks. All offsets use the
 * same west-to-east, north-to-south indexing as the generated collision mesh. */
class ReceiverBlock extends Block {
    static final int ROOT = 7;
    static final IntegerProperty PART = IntegerProperty.create("part", 0, 26);
    static final int[] USED = IntStream.range(0, 27).filter(i -> ReceiverShape.BOXES[i].length > 0).toArray();
    private static final VoxelShape[] SHAPES = shapes();

    private static VoxelShape[] shapes() {
        VoxelShape[] all = new VoxelShape[27];
        for (int i = 0; i < all.length; i++) {
            VoxelShape s = Shapes.empty();
            for (var b : ReceiverShape.BOXES[i]) s = Shapes.or(s, box(b[0], b[1], b[2], b[3], b[4], b[5]));
            all[i] = s.optimize();
        }
        return all;
    }

    private static Properties settings(boolean socket) {
        Properties p = Properties.of().mapColor(MapColor.METAL).strength(2.2F, 3_600_000F)
            .noOcclusion().noLootTable().sound(SoundType.COPPER).pushReaction(PushReaction.BLOCK);
        return socket ? p.lightLevel(state -> state.getValue(BlockStateProperties.LIT) ? 9 : 0) : p;
    }

    ReceiverBlock(boolean socket) {
        super(settings(socket));
        registerDefaultState(socket ? stateDefinition.any().setValue(BlockStateProperties.LIT, false)
            : stateDefinition.any().setValue(PART, 0));
    }

    static BlockPos at(BlockPos core, int id) { return core.offset(id % 3 - 1, id / 9, id / 3 % 3 - 2); }
    static int index(BlockState s) { return s.getBlock() instanceof Socket ? ROOT : s.getValue(PART); }
    static BlockPos core(BlockPos pos, BlockState s) {
        int i = index(s);
        return pos.offset(1 - i % 3, -i / 9, 2 - i / 3 % 3);
    }

    static boolean isPiece(BlockState s, int id) {
        return id == ROOT ? s.is(SkyReceiver.SOCKET.get())
            : s.is(SkyReceiver.PART.get()) && s.getValue(PART) == id;
    }

    static BlockState piece(int id) {
        return id == ROOT ? SkyReceiver.SOCKET.get().defaultBlockState()
            : SkyReceiver.PART.get().defaultBlockState().setValue(PART, id);
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(PART);
    }

    @Override public VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext ctx) {
        return SHAPES[index(state)];
    }

    @Override public ItemStack getCloneItemStack(LevelReader reader, BlockPos pos, BlockState state) {
        return ItemStack.EMPTY;
    }

    @Override protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player,
                                                          BlockHitResult hit) {
        if (player instanceof ServerPlayer actor && level instanceof ServerLevel world) {
            if (player.isShiftKeyDown()) SkyReceiver.collect(world, pos, state, actor);
            else {
                BlockPos output = core(pos, state);
                boolean active = world.hasChunkAt(output) && world.getBlockState(output).is(SkyReceiver.SOCKET.get())
                    && world.getBlockState(output).getValue(BlockStateProperties.LIT);
                String msg = active ? "§b轨道受电器 · 南侧与下方合计 2,048 FE/t"
                                    : "§e受电器离线：请检查结构是否完整、区块是否加载、是否在本队领地";
                player.displayClientMessage(Component.literal(msg + " §7· 潜行空手右击回收整机"), true);
            }
        }
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override public boolean onDestroyedByPlayer(BlockState state, Level level, BlockPos pos, Player player,
                                                 boolean harvest, FluidState fluid) {
        if (level instanceof ServerLevel world && player instanceof ServerPlayer actor)
            return SkyReceiver.collect(world, pos, state, actor);
        return level.isClientSide && super.onDestroyedByPlayer(state, level, pos, player, harvest, fluid);
    }

    @Override protected void onRemove(BlockState old, Level level, BlockPos pos, BlockState next, boolean moving) {
        if (level instanceof ServerLevel world && !world.restoringBlockSnapshots && !old.is(next.getBlock()))
            SkyReceiver.removed(world, pos, old);
        super.onRemove(old, level, pos, next, moving);
    }

    static final class Socket extends ReceiverBlock implements EntityBlock {
        Socket() { super(true); }

        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
            builder.add(BlockStateProperties.LIT);
        }

        @Override public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
            return new ReceiverUnit(pos, state);
        }

        @Nullable @Override public <T extends BlockEntity> BlockEntityTicker<T> getTicker(
                Level level, BlockState state, BlockEntityType<T> type) {
            return level.isClientSide || type != SkyReceiver.TYPE.get() ? null
                : (w, p, s, be) -> ReceiverUnit.tick(w, p, s, (ReceiverUnit)be);
        }
    }
}
