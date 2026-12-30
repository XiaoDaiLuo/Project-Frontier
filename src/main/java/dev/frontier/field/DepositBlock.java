package dev.frontier.field;

import dev.frontier.grid.ClaimAccess;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.neoforged.neoforge.common.util.FakePlayer;

public final class DepositBlock extends Block {
    public static final IntegerProperty GRADE = IntegerProperty.create("grade", 0, 2);
    private static final String NEXT = "frontierHandExtraction";
    public final Seam seam;
    DepositBlock(Seam seam, Properties props) {
        super(props);
        this.seam = seam;
        registerDefaultState(defaultBlockState().setValue(GRADE, 1));
    }

    @Override protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> b) { b.add(GRADE); }
    @Override public boolean canEntityDestroy(BlockState state, BlockGetter level, BlockPos pos, Entity e) { return false; }

    Component requirement() { return Field.text("tool." + seam.required.name().toLowerCase(Locale.ROOT)); }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tips, TooltipFlag flag) {
        tips.add(Field.text("seam.help", Field.material(seam), requirement()).copy().withStyle(ChatFormatting.AQUA));
        tips.add(Field.text("seam.fixed").copy().withStyle(ChatFormatting.GRAY));
    }

    @Override
    protected InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hit) {
        if (!player.getMainHandItem().isEmpty()) return InteractionResult.PASS;
        if (!level.isClientSide) player.displayClientMessage(Field.text("seam.probe", Field.material(seam), Field.grade(state.getValue(GRADE)), requirement()), true);
        return InteractionResult.sidedSuccess(level.isClientSide);
    }

    @Override
    protected ItemInteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos,
                                               Player player, InteractionHand hand, BlockHitResult hit) {
        if (!stack.is(ItemTags.PICKAXES)) return ItemInteractionResult.PASS_TO_DEFAULT_BLOCK_INTERACTION;
        if (level instanceof ServerLevel server) {
            if (player instanceof FakePlayer || !ClaimAccess.canEdit(player, pos)) return ItemInteractionResult.FAIL;
            boolean suitable = switch (seam.required) {
                case STONE -> stack.isCorrectToolForDrops(Blocks.IRON_ORE.defaultBlockState());
                case IRON -> stack.isCorrectToolForDrops(Blocks.DIAMOND_ORE.defaultBlockState());
                default -> false;
            };
            long now = server.getGameTime();
            long wait = player.getPersistentData().getLong(NEXT) - now;
            if (!suitable) {
                player.displayClientMessage(Field.text("seam.probe", Field.material(seam), Field.grade(state.getValue(GRADE)), requirement()), true);
            } else if (server.getBlockState(pos.above()).getBlock() instanceof DrillBlock) {
                player.displayClientMessage(Field.text("seam.busy"), true);
            } else if (wait > 0 && wait <= 1200) {
                player.displayClientMessage(Field.text("seam.cool", (wait + 19) / 20), true);
            } else {
                // Cooldown follows the player, so swapping pickaxes cannot skip it.
                int delay = seam.ticks(false, state.getValue(GRADE)) * 2;
                player.getPersistentData().putLong(NEXT, now + delay);
                stack.hurtAndBreak(2, player, hand == InteractionHand.MAIN_HAND ? EquipmentSlot.MAINHAND : EquipmentSlot.OFFHAND);
                ItemStack out = new ItemStack(Field.product(seam), seam.count);
                if (!player.addItem(out) && !out.isEmpty()) player.drop(out, false);
                server.playSound(null, pos, SoundEvents.DEEPSLATE_BREAK, SoundSource.BLOCKS, .8f, 1.1f);
                player.displayClientMessage(Field.text("seam.collected", Field.material(seam), seam.count, (delay + 19) / 20), true);
            }
        }
        return ItemInteractionResult.sidedSuccess(level.isClientSide);
    }
}
