package dev.frontier.awards;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DirectionProperty;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredRegister;

/** The contract issues the item. A placed seal has no inventory or ticking entity. */
public final class Awards {
    private Awards() {}
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks("frontier");
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems("frontier");

    public static void init(IEventBus bus) {
        for (String key : List.of("seal_steel", "seal_motor", "seal_water", "seal_fuel",
                "seal_rail", "seal_optic", "seal_fusion", "seal_orbit")) {
            var seal = BLOCKS.register(key, SealBlock::new);
            ITEMS.register(key, () -> new BlockItem(seal.get(), new Item.Properties().rarity(Rarity.UNCOMMON)) {
                @Override public void appendHoverText(ItemStack stack, Item.TooltipContext context,
                        List<Component> lines, TooltipFlag flags) {
                    super.appendHoverText(stack, context, lines, flags);
                    lines.add(Component.translatable("award.frontier." + key).withStyle(ChatFormatting.AQUA));
                    lines.add(Component.translatable("award.frontier.display").withStyle(ChatFormatting.GRAY));
                }
            });
        }
        BLOCKS.register(bus);
        ITEMS.register(bus);
    }

    private static final class SealBlock extends Block {
        private static final DirectionProperty FACING = BlockStateProperties.HORIZONTAL_FACING;
        private static final VoxelShape NORTH_SOUTH = Shapes.or(
                box(1.5, 0, 3, 14.5, 4, 13), box(2, 4, 6, 14, 16, 10));
        private static final VoxelShape EAST_WEST = Shapes.or(
                box(3, 0, 1.5, 13, 4, 14.5), box(6, 4, 2, 10, 16, 14));

        SealBlock() {
            super(Properties.of().mapColor(MapColor.METAL).sound(SoundType.COPPER)
                    .strength(1.2F, 12F).noOcclusion().pushReaction(PushReaction.BLOCK)
                    .isValidSpawn((s,b,p,e) -> false).isViewBlocking((s,b,p) -> false)
                    .isSuffocating((s,b,p) -> false));
            registerDefaultState(defaultBlockState().setValue(FACING, Direction.NORTH));
        }

        @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block,BlockState> builder) {
            builder.add(FACING);
        }
        @Override public BlockState getStateForPlacement(BlockPlaceContext context) {
            return defaultBlockState().setValue(FACING, context.getHorizontalDirection().getOpposite());
        }
        @Override protected BlockState rotate(BlockState state, Rotation rotation) {
            return state.setValue(FACING, rotation.rotate(state.getValue(FACING)));
        }
        @Override protected BlockState mirror(BlockState state, Mirror mirror) {
            return state.setValue(FACING, mirror.mirror(state.getValue(FACING)));
        }
        @Override protected VoxelShape getShape(BlockState state, BlockGetter world, BlockPos pos, CollisionContext context) {
            return state.getValue(FACING).getAxis() == Direction.Axis.Z ? NORTH_SOUTH : EAST_WEST;
        }
    }
}
