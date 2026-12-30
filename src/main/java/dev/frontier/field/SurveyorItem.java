package dev.frontier.field;

import dev.frontier.sky.ClientChunks;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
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

public final class SurveyorItem extends Item {
    private static final Construction.Mode[] MODES = Construction.Mode.values();
    private static final String MODE = "frontier_shape";
    private static final String RESUME = "frontier_resume";
    private static final int RESUME_TICKS = 20 * 120;
    final boolean blueprint;

    SurveyorItem(boolean blueprint, Properties props) { super(props); this.blueprint = blueprint; }
    static Construction.Mode mode(ItemStack tool) {
        return MODES[Math.floorMod(ScannerItem.data(tool).getInt(MODE), MODES.length)];
    }
    static Component name(Construction.Mode mode) {
        return Field.text("build." + mode.name().toLowerCase(Locale.ROOT));
    }
    static Component name(Player player, ItemStack stack) {
        var selected = Routing.selected(player);
        return mode(stack)==Construction.Mode.RISE && selected!=null && selected.flow() ?
                Field.text("build.link_rise") : name(mode(stack));
    }

    /** A short-lived pointer, not a saved placement plan. The server rebuilds
     * the bounded layout and revalidates stock, access and collision on every use. */
    static BlockPos resumeAnchor(Player player,ItemStack tool,boolean blueprint,BlockPos hit) {
        var stored=tool.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY);
        if(!stored.contains(RESUME))return null;
        var marker=stored.copyTag().getCompound(RESUME);
        if (!marker.contains("anchor",Tag.TAG_LONG)) return null;
        var level=player.level();
        long remaining=marker.getLong("until")-level.getGameTime();
        if(remaining<=0 || remaining>RESUME_TICKS ||
                !level.dimension().location().toString().equals(marker.getString("world")) ||
                player.getDirection().get2DDataValue()!=marker.getInt("front")) return null;
        if(!blueprint) {
            var sample=Construction.selected(player);
            if(sample==null || mode(tool)==Construction.Mode.RECLAIM || marker.getInt("mode")!=mode(tool).ordinal() ||
                !BuiltInRegistries.BLOCK.getKey(sample).toString().equals(marker.getString("block"))) return null;
        }
        BlockPos anchor=BlockPos.of(marker.getLong("anchor"));
        if(Math.abs(anchor.getX()-hit.getX())>8 || Math.abs(anchor.getZ()-hit.getZ())>8 ||
                Math.abs(anchor.getY()-hit.getY())>12 || !ClientChunks.loaded(level,anchor))return null;
        return anchor;
    }

    private static void clearResume(ItemStack tool) {
        if(tool.getOrDefault(DataComponents.CUSTOM_DATA,CustomData.EMPTY).contains(RESUME))
            CustomData.update(DataComponents.CUSTOM_DATA,tool,d->d.remove(RESUME));
    }

    private void remember(ServerPlayer player,ItemStack tool,Construction.Plan plan) {
        CompoundTag marker=new CompoundTag();
        marker.putLong("anchor",plan.anchor().asLong());
        marker.putString("world",player.level().dimension().location().toString());
        marker.putLong("until",player.level().getGameTime()+RESUME_TICKS);
        marker.putInt("front",player.getDirection().get2DDataValue());
        if(!blueprint) {
            marker.putInt("mode",mode(tool).ordinal());
            marker.putString("block",BuiltInRegistries.BLOCK.getKey(plan.cells().getFirst().block()).toString());
        }
        CustomData.update(DataComponents.CUSTOM_DATA,tool,d->d.put(RESUME,marker));
    }

    private void cycle(ServerPlayer player, ItemStack stack) {
        int index = (mode(stack).ordinal() + 1) % MODES.length;
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {tag.putInt(MODE,index);tag.remove(RESUME);});
        player.displayClientMessage(Field.text("build.mode", name(player,stack)), true);
        player.playNotifySound(SoundEvents.LEVER_CLICK, SoundSource.PLAYERS, .5f, 1.3f);
        player.getCooldowns().addCooldown(this, 3);
    }

    static String emptyHint(Player player, ItemStack tool, boolean blueprint) {
        if (blueprint) return "print.help";
        if (mode(tool) == Construction.Mode.RECLAIM) return "build.undo";
        if (Construction.selected(player) instanceof GuardedRampBlock) return "build.guarded";
        var selected=Construction.selected(player);
        if (mode(tool)==Construction.Mode.RISE && selected!=null && selected.defaultBlockState().is(Field.TRACKS))
            return "build.link_only";
        return "build.help";
    }

    static MutableComponent withMirrors(Component text, long count) {
        var result=text.copy();
        if (count>0) result.append(Field.text("print.mirrored",count));
        return result;
    }

    private void shoppingList(ServerPlayer player, ItemStack stack) {
        var total = new LinkedHashMap<Item, Integer>();
        int processes=0, mirrored=0;
        for (var entry : Construction.pattern(stack)) {
            total.merge(entry.block().asItem(),1,Integer::sum);
            if(!entry.process().isEmpty()) ++processes;
            if(entry.mirrored()) ++mirrored;
        }
        if (total.isEmpty()) {
            player.displayClientMessage(Field.text("print.help"), true);
            return;
        }
        int source = Construction.source(player);
        var stock = Construction.stock(player,source,total.keySet());
        var message = withMirrors(Field.text("print.parts"),mirrored).withStyle(ChatFormatting.AQUA);
        if (source != 0) message.append(Field.text("supply." + source));
        if(processes>0) message.append(Field.text("print.locked",processes));
        int row = 0;
        for (var pair : total.entrySet()) {
            int held = stock.getOrDefault(pair.getKey(), 0);
            var tone = held < pair.getValue() && !player.hasInfiniteMaterials() ? ChatFormatting.GOLD : ChatFormatting.WHITE;
            message.append(Component.literal((row++ & 1) == 0 ? "\n" : "   ·   ").withStyle(ChatFormatting.DARK_GRAY));
            message.append(Field.text("print.cost", pair.getKey().getDescription(), held, pair.getValue()).copy().withStyle(tone));
        }
        player.sendSystemMessage(message);
        player.getCooldowns().addCooldown(this, 12);
    }

    @Override
    public InteractionResult onItemUseFirst(ItemStack tool, UseOnContext context) {
        if (context.getHand() != InteractionHand.MAIN_HAND || context.getPlayer() == null) return InteractionResult.PASS;
        if (context.getLevel().isClientSide) return InteractionResult.SUCCESS;
        if (!(context.getPlayer() instanceof ServerPlayer player) || player instanceof FakePlayer) return InteractionResult.FAIL;
        if (player.getCooldowns().isOnCooldown(this)) return InteractionResult.CONSUME;
        if (!blueprint && player.isShiftKeyDown()) {
            cycle(player, tool);
            return InteractionResult.CONSUME;
        }
        if (!player.canInteractWithBlock(context.getClickedPos(),1.0)
                || !ClientChunks.loaded(player.level(),context.getClickedPos())) return InteractionResult.FAIL;
        Construction.Plan plan = Construction.plan(player, tool, blueprint, context.getClickedPos(), context.getClickedFace());
        if (plan.capture()) {
            ListTag entries = Construction.record(plan, player.getDirection());
            if (entries.isEmpty()) player.displayClientMessage(Field.text("print.empty"), true);
            else {
                CustomData.update(DataComponents.CUSTOM_DATA, tool, tag -> {tag.put(Construction.PRINT,entries);tag.remove(RESUME);});
                long fixed=plan.cells().stream().filter(s->!s.process().isEmpty()).count();
                var text=withMirrors(Field.text("print.count", entries.size()),plan.mirrored());
                if(fixed>0) text.append(Field.text("print.locked",fixed));
                player.displayClientMessage(text, true);
                player.playNotifySound(SoundEvents.BOOK_PAGE_TURN, SoundSource.PLAYERS, .8f, 1f);
            }
        } else if (plan.crossesBoundary()) {
            player.displayClientMessage(Field.text("build.link_claim"),true);
        } else if (plan.cells().isEmpty()) {
            player.displayClientMessage(Field.text(emptyHint(player,tool,blueprint)), true);
        } else {
            var result=Construction.build(player,plan);
            int done = result.built();
            int missing = plan.count(Construction.Flag.MISSING);
            int blocked = plan.count(Construction.Flag.OCCUPIED) + Math.max(0, plan.work() - done);
            boolean reclaimed = plan.count(Construction.Flag.RECLAIM) > 0;
            var message=Field.text(reclaimed ? "build.removed" : "build.result",done,missing,blocked).copy();
            if (!reclaimed && plan.source()!=0) message.append(Field.text("supply." + plan.source()));
            if(!reclaimed && done>0 && missing+blocked>0) {
                remember(player,tool,plan);
                message.append(Field.text("build.resume_hint"));
            } else if(done>0 || plan.resuming() && missing+blocked==0) clearResume(tool);
            if(result.restored()>0) message.append(Field.text("print.restored",result.restored()));
            if(result.skipped()>0) player.sendSystemMessage(Field.text("print.skipped", result.skipped()).copy().withStyle(ChatFormatting.GOLD));
            player.displayClientMessage(message,true);
            if (done > 0) player.playNotifySound(reclaimed ? SoundEvents.METAL_BREAK : SoundEvents.METAL_PLACE, SoundSource.PLAYERS, .6f, 1.0f);
        }
        player.getCooldowns().addCooldown(this, 8);
        return InteractionResult.CONSUME;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (hand != InteractionHand.MAIN_HAND) return InteractionResultHolder.pass(stack);
        if (player instanceof ServerPlayer sp && !player.getCooldowns().isOnCooldown(this)) {
            if (blueprint) shoppingList(sp,stack);
            else if (sp.isShiftKeyDown()) cycle(sp, stack);
            else sp.displayClientMessage(Field.text("build.help"), true);
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tips, TooltipFlag flag) {
        if (blueprint) {
            var entries=Construction.pattern(stack);
            long mirrored=entries.stream().filter(Construction.Pattern::mirrored).count();
            tips.add(withMirrors(Field.text("print.count", entries.size()),mirrored).withStyle(ChatFormatting.AQUA));
            tips.add(Field.text("print.help").copy().withStyle(ChatFormatting.GRAY));
            tips.add(Field.text("supply.print").copy().withStyle(ChatFormatting.GRAY));
            tips.add(Field.text("print.process").copy().withStyle(ChatFormatting.GRAY));
            tips.add(Field.text("print.air").copy().withStyle(ChatFormatting.GOLD));
        } else {
            tips.add(Field.text("build.mode", name(mode(stack))).copy().withStyle(ChatFormatting.AQUA));
            tips.add(Field.text("build.help").copy().withStyle(ChatFormatting.GRAY));
            tips.add(Field.text("supply.rotate").copy().withStyle(ChatFormatting.GRAY));
            tips.add(Field.text("build.undo").copy().withStyle(ChatFormatting.GOLD));
        }
    }
}
