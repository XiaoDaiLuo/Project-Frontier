package dev.frontier.grid;

import dev.frontier.core.IndustryLedger;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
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
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.Nullable;

/** The tool stores only a pending position, never a trusted server-side link.
 * Both positions and both backing machines are re-checked on the second click. */
final class Spool extends Item {
    private static final String POS = "FrontierAnchor";
    private static final String DIM = "FrontierDimension";
    private static final String CHOICE = "FrontierWiring";

    Spool(Properties properties) { super(properties); }

    @Nullable static BlockPos selected(ItemStack held, Level level) {
        if (!held.is(Grid.SPOOL.get())) return null;
        CustomData data = held.get(DataComponents.CUSTOM_DATA);
        if (data == null || !data.contains(POS)) return null;
        CompoundTag tag = data.copyTag();
        return tag.getString(DIM).equals(level.dimension().location().toString()) ? BlockPos.of(tag.getLong(POS)) : null;
    }

    private static void clear(ItemStack held) {
        CustomData.update(DataComponents.CUSTOM_DATA, held, tag -> { tag.remove(POS); tag.remove(DIM); tag.remove(CHOICE); });
    }

    private static CompoundTag selection(ServerPlayer player, WireNode node) {
        var server = player.serverLevel().getServer();
        CompoundTag tag = new CompoundTag();
        tag.putUUID("Base", node.placement);
        tag.putUUID("Player", player.getUUID());
        tag.putUUID("World", IndustryLedger.world(server));
        int source = WireBook.source(player);
        tag.putInt("Source", source);
        UUID team = IndustryLedger.team(player);
        if (team != null) {
            tag.putUUID("Team", team);
            tag.putLong("Epoch", IndustryLedger.epoch(server, team));
            tag.putLong("Revision", IndustryLedger.revision(server, team));
        }
        tag.putLong("Claim", IndustryLedger.claimEpoch(player.serverLevel(), node.getBlockPos()));
        return tag;
    }

    private static boolean boundary(ServerLevel level, WireNode a, WireNode b) {
        UUID owner = IndustryLedger.claim(level, a.getBlockPos());
        return !IndustryLedger.UNKNOWN_CLAIM.equals(owner)
            && Objects.equals(owner, IndustryLedger.claim(level, b.getBlockPos()))
            && (!a.kind.terminal() || Objects.equals(owner, IndustryLedger.claim(level, a.support)))
            && (!b.kind.terminal() || Objects.equals(owner, IndustryLedger.claim(level, b.support)));
    }

    private static void note(Player player, String key, Object... args) {
        player.displayClientMessage(Component.translatable("grid.frontier.wire." + key, args)
            .withStyle(ChatFormatting.AQUA), true);
    }

    @Override public InteractionResult useOn(UseOnContext context) {
        Player player = context.getPlayer();
        Level world = context.getLevel();
        if (player == null || player.isSpectator() || player instanceof FakePlayer) return InteractionResult.FAIL;
        BlockPos hit = context.getClickedPos();
        BlockPos pos = PylonColumn.root(hit, world.getBlockState(hit));
        WireNode current = WireNode.nodeAt(world, pos);
        if (current == null) return InteractionResult.PASS;
        if (world.isClientSide) return InteractionResult.SUCCESS;
        if (!(player instanceof ServerPlayer sp) || !(world instanceof ServerLevel server)
                || !server.getServer().isSameThread() || !sp.canInteractWithBlock(hit, 1.0)
                || !current.canModify(player)) return InteractionResult.FAIL;
        if (current.managed()) {
            player.displayClientMessage(Wiring.text("locked"), true);
            return InteractionResult.CONSUME;
        }
        WireBook book = Wiring.get(server).book;
        book.reconcile(current);
        ItemStack held = context.getItemInHand();
        BlockPos initial = selected(held, world);
        if (initial == null) {
            CustomData.update(DataComponents.CUSTOM_DATA, held, tag -> {
                tag.putLong(POS, pos.asLong());
                tag.putString(DIM, world.dimension().location().toString());
                tag.put(CHOICE, selection(sp, current));
            });
            world.playSound(null, pos, SoundEvents.TRIPWIRE_CLICK_ON, SoundSource.BLOCKS, 0.45f, 1.1f);
            player.displayClientMessage(Component.translatable("grid.frontier.wire.start", pos.getX(),
                pos.getY(), pos.getZ(), current.kind.range()).append(" · ").append(WireBook.cost(sp))
                .withStyle(ChatFormatting.AQUA), true);
        } else if (initial.equals(pos)) {
            clear(held);
            note(player, "cancel");
        } else {
            WireNode first = WireNode.nodeAt(world, initial);
            boolean join = !player.isShiftKeyDown();
            CompoundTag choice = held.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY)
                .copyTag().getCompound(CHOICE);
            if (first != null) book.reconcile(first);
            if (first == null || !first.canModify(player) || first.managed()
                    || !choice.hasUUID("Base") || !first.placement.equals(choice.getUUID("Base"))) {
                clear(held);
                note(player, "gone");
            } else if (!choice.equals(selection(sp, first))) {
                clear(held);
                player.displayClientMessage(Wiring.text("changed"), true);
            } else if (join && !boundary(server, first, current)) {
                clear(held);
                note(player, "claim");
            } else if (!WireNode.within(first, current)) {
                note(player, "far", Math.min(current.kind.range(), first.kind.range()));
            } else if (book.repair(first, current)) {
                clear(held);
                player.displayClientMessage(Wiring.text("repaired"), true);
            } else if (join && book.connected(first, current)) {
                note(player, "exists");
            } else if (!join && !book.connected(first, current)) {
                if (book.id(first, pos) != null || first.links.contains(pos) || current.links.contains(initial))
                    player.displayClientMessage(Wiring.text("conflict"), true);
                else note(player, "missing");
            } else if (join && (first.links.size() >= first.kind.maxLinks() || current.links.size() >= current.kind.maxLinks())) {
                note(player, "full");
            } else {
                if (join) {
                    Component reason = book.join(sp, first, current, choice.getInt("Source"));
                    if (reason != null) {
                        player.displayClientMessage(reason, true);
                        return InteractionResult.CONSUME;
                    }
                } else book.cut(first, current);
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
        if (player.isSpectator() || player instanceof FakePlayer) return InteractionResultHolder.fail(held);
        if (!player.isShiftKeyDown()) {
            if (selected(held, world) != null) return InteractionResultHolder.pass(held);
            if (player instanceof ServerPlayer sp && world instanceof ServerLevel server)
                player.displayClientMessage(Wiring.get(server).book.collect(sp), true);
            return InteractionResultHolder.sidedSuccess(held, world.isClientSide);
        }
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
        lines.add(Wiring.text("collect").withStyle(ChatFormatting.GOLD));
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data != null && data.contains(POS)) {
            BlockPos pos = BlockPos.of(data.copyTag().getLong(POS));
            lines.add(Component.translatable("grid.frontier.tip.anchor", pos.getX(), pos.getY(), pos.getZ())
                .withStyle(ChatFormatting.GOLD));
        }
    }
}
