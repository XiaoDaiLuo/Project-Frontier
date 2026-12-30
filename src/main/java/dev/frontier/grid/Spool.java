package dev.frontier.grid;

import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

/** The tool stores only a pending position, never a trusted server-side link.
 * Both positions and both backing machines are re-checked on the second click. */
final class Spool extends Item {
    private static final String POS = "FrontierAnchor";
    private static final String DIM = "FrontierDimension";

    Spool(Properties properties) { super(properties); }

    @Nullable static BlockPos selected(ItemStack held, Level level) {
        if (!held.is(Grid.SPOOL.get())) return null;
        CustomData data = held.get(DataComponents.CUSTOM_DATA);
        if (data == null || !data.contains(POS)) return null;
        CompoundTag tag = data.copyTag();
        return tag.getString(DIM).equals(level.dimension().location().toString()) ? BlockPos.of(tag.getLong(POS)) : null;
    }

    private static void clear(ItemStack held) {
        CustomData.update(DataComponents.CUSTOM_DATA, held, tag -> { tag.remove(POS); tag.remove(DIM); });
    }

    private static void note(Player player, String key, Object... args) {
        player.displayClientMessage(Component.translatable("grid.frontier.wire." + key, args)
            .withStyle(ChatFormatting.AQUA), true);
    }

    @Override public InteractionResult useOn(UseOnContext context) {
        Player player = context.getPlayer();
        Level world = context.getLevel();
        if (player == null || player.isSpectator()) return InteractionResult.FAIL;
        BlockPos hit = context.getClickedPos();
        BlockPos pos = PylonColumn.root(hit, world.getBlockState(hit));
        WireNode current = WireNode.nodeAt(world, pos);
        if (current == null) return InteractionResult.PASS;
        if (world.isClientSide) return InteractionResult.SUCCESS;
        if (!current.canModify(player)) return InteractionResult.FAIL;
        ItemStack held = context.getItemInHand();
        BlockPos initial = selected(held, world);
        if (initial == null) {
            CustomData.update(DataComponents.CUSTOM_DATA, held, tag -> {
                tag.putLong(POS, pos.asLong());
                tag.putString(DIM, world.dimension().location().toString());
            });
            world.playSound(null, pos, SoundEvents.TRIPWIRE_CLICK_ON, SoundSource.BLOCKS, 0.45f, 1.1f);
            note(player, "start", pos.getX(), pos.getY(), pos.getZ(), current.kind.range());
        } else if (initial.equals(pos)) {
            clear(held);
            note(player, "cancel");
        } else {
            WireNode first = WireNode.nodeAt(world, initial);
            boolean join = !player.isShiftKeyDown();
            if (first == null || !first.canModify(player)) {
                clear(held);
                note(player, "gone");
            } else if (join && world instanceof ServerLevel server && !ClaimAccess.sameClaim(server, initial, pos)) {
                clear(held);
                note(player, "claim");
            } else if (!WireNode.within(first, current)) {
                note(player, "far", Math.min(current.kind.range(), first.kind.range()));
            } else if (join && first.links.contains(pos) && current.links.contains(initial)) {
                note(player, "exists");
            } else if (!join && !first.links.contains(pos) && !current.links.contains(initial)) {
                note(player, "missing");
            } else if (join && (first.links.size() >= first.kind.maxLinks() || current.links.size() >= current.kind.maxLinks())) {
                note(player, "full");
            } else {
                first.connect(current, join);
                clear(held);
                world.playSound(null, pos, join ? SoundEvents.CHAIN_PLACE : SoundEvents.CHAIN_BREAK,
                    SoundSource.BLOCKS, 0.68f, join ? 1.4f : 0.87f);
                note(player, join ? "joined" : "cut", (int)Math.ceil(Math.sqrt(initial.distSqr(pos))));
            }
        }
        return InteractionResult.CONSUME;
    }

    @Override public InteractionResultHolder<ItemStack> use(Level world, Player player, InteractionHand hand) {
        ItemStack held = player.getItemInHand(hand);
        if (!player.isShiftKeyDown()) return InteractionResultHolder.pass(held);
        if (!world.isClientSide) {
            clear(held);
            note(player, "cancel");
        }
        return InteractionResultHolder.sidedSuccess(held, world.isClientSide);
    }

    @Override public void appendHoverText(ItemStack stack, TooltipContext ctx, List<Component> lines, TooltipFlag flags) {
        lines.add(Component.translatable("grid.frontier.tip.wire_spool").withStyle(ChatFormatting.AQUA));
        lines.add(Component.translatable("grid.frontier.tip.cut").withStyle(ChatFormatting.GRAY));
        lines.add(Component.translatable("grid.frontier.tip.claim").withStyle(ChatFormatting.GRAY));
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data != null && data.contains(POS)) {
            BlockPos pos = BlockPos.of(data.copyTag().getLong(POS));
            lines.add(Component.translatable("grid.frontier.tip.anchor", pos.getX(), pos.getY(), pos.getZ())
                .withStyle(ChatFormatting.GOLD));
        }
    }
}
