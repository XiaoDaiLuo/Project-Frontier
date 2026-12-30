package dev.frontier.field;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

public final class ScannerItem extends Item {
    private static final Seam[] TYPES = Seam.values();
    private static final String MODE = "frontier_filter", TARGET = "frontier_target";
    ScannerItem(Properties props) { super(props); }

    record Lock(Seam seam, int grade, BlockPos pos, boolean confirmed, boolean water, int ordinal) {}

    static CompoundTag data(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    static Seam mode(CompoundTag tag) {
        int index = tag.getInt(MODE);
        return index > 0 && index <= TYPES.length ? TYPES[index - 1] : null;
    }

    static Component label(Seam seam) {
        return seam == null ? Field.text("scan.all") : Field.material(seam);
    }

    static Lock target(CompoundTag tag) {
        if (!tag.contains(TARGET)) return null;
        CompoundTag t = tag.getCompound(TARGET);
        int id = t.getInt("ore");
        if (id < 0 || id >= TYPES.length) return null;
        return new Lock(TYPES[id], Math.clamp(t.getInt("grade"), 0, 2), BlockPos.of(t.getLong("position")),
            t.getBoolean("confirmed"), t.getBoolean("water"), Math.clamp(t.getInt("index"), 0, 4));
    }

    private void saveLock(ItemStack stack, CompoundTag t, SeamFeature.Reading reading) {
        t.putInt("ore", reading.site().seam().ordinal());
        t.putInt("grade", reading.site().grade());
        t.putLong("position", reading.pos().asLong());
        t.putBoolean("confirmed", reading.confirmed());
        t.putBoolean("water", reading.water());
        CustomData.update(DataComponents.CUSTOM_DATA, stack, d -> d.put(TARGET, t));
    }

    static Seam sample(ItemStack stack) {
        if (stack.isEmpty()) return null;
        for (Seam s : TYPES) if (stack.is(Field.product(s))) return s;
        if (stack.is(Items.IRON_INGOT)) return Seam.IRON;
        if (stack.is(Items.COPPER_INGOT)) return Seam.COPPER;
        if (stack.is(Items.GOLD_INGOT)) return Seam.GOLD;
        return null;
    }

    private void operate(Player player, ItemStack stack) {
        if (!(player.level() instanceof ServerLevel level) || player.getCooldowns().isOnCooldown(this)) return;
        if (level.dimension() != Level.OVERWORLD) {
            player.displayClientMessage(Field.text("scan.world"), true);
            return;
        }
        CompoundTag tag = data(stack);
        if (player.isShiftKeyDown()) {
            int next = (Math.clamp(tag.getInt(MODE), 0, TYPES.length) + 1) % (TYPES.length + 1);
            CustomData.update(DataComponents.CUSTOM_DATA, stack, d -> { d.putInt(MODE, next); d.remove(TARGET); });
            player.displayClientMessage(Field.text("scan.mode", label(next == 0 ? null : TYPES[next - 1])), true);
            player.playNotifySound(SoundEvents.LEVER_CLICK, SoundSource.PLAYERS, .4f, 1.3f);
            player.getCooldowns().addCooldown(this, 3);
            return;
        }
        player.getCooldowns().addCooldown(this, 10);
        Seam filter = sample(player.getOffhandItem());
        if (filter == null) filter = mode(tag);
        int filterIndex = filter == null ? 0 : filter.ordinal() + 1;
        BlockPos origin = player.blockPosition();
        List<SeamFeature.Reading> nearest = new ArrayList<>(5);
        for (SeamLayout.Site site : SeamLayout.near(level.getSeed(), origin.getX(), origin.getZ(), filter)) {
            if (!level.getWorldBorder().isWithinBounds(new BlockPos(site.x(), origin.getY(), site.z()))) continue;
            SeamFeature.Reading reading = SeamFeature.read(level, site);
            if (reading != null) nearest.add(reading);
            if (nearest.size() == 5) break;
        }
        if (nearest.isEmpty()) {
            CustomData.update(DataComponents.CUSTOM_DATA, stack, d -> d.remove(TARGET));
            player.displayClientMessage(Field.text("scan.empty"), true);
            return;
        }
        CompoundTag previous = tag.getCompound(TARGET);
        long age = level.getGameTime() - previous.getLong("time");
        int index = 0;
        if (tag.contains(TARGET) && age >= 0 && age < 300 && previous.getInt("filter") == filterIndex
                && BlockPos.of(previous.getLong("origin")).distSqr(origin) < 100) {
            index = Math.floorMod(previous.getInt("index") + 1, nearest.size());
        }
        SeamFeature.Reading reading = nearest.get(index);
        CompoundTag target = new CompoundTag();
        target.putInt("filter", filterIndex);
        target.putLong("time", level.getGameTime());
        target.putLong("origin", origin.asLong());
        target.putInt("index", index);
        saveLock(stack, target, reading);
        player.playNotifySound(SoundEvents.LODESTONE_COMPASS_LOCK, SoundSource.PLAYERS, .65f, 1.25f);
        player.displayClientMessage(Field.text("scan.lock", label(reading.site().seam()), index + 1,
            reading.pos().getX(), reading.pos().getZ()), true);
    }

    @Override
    public InteractionResult onItemUseFirst(ItemStack stack, UseOnContext context) {
        if (context.getPlayer() == null) return InteractionResult.PASS;
        operate(context.getPlayer(), stack);
        return InteractionResult.sidedSuccess(context.getLevel().isClientSide);
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        operate(player, stack);
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide);
    }

    @Override
    public void inventoryTick(ItemStack stack, Level world, Entity holder, int slot, boolean selected) {
        if (!selected || !(world instanceof ServerLevel level) || level.dimension() != Level.OVERWORLD
            || !(holder instanceof ServerPlayer player) || (world.getGameTime() + player.getId()) % 20 != 0) return;
        CompoundTag tag = data(stack);
        Lock lock = target(tag);
        if (lock == null) return;
        BlockPos p = lock.pos();
        if (!lock.confirmed()) {
            SeamLayout.Site site = SeamLayout.at(level.getSeed(), p.getX() >> 5, p.getZ() >> 5);
            if (site == null || site.seam() != lock.seam()) {
                CustomData.update(DataComponents.CUSTOM_DATA, stack, d -> d.remove(TARGET));
                return;
            }
            SeamFeature.Reading resolved = SeamFeature.read(level, site);
            if (resolved == null) {
                CustomData.update(DataComponents.CUSTOM_DATA, stack, d -> d.remove(TARGET));
                player.displayClientMessage(Field.text("scan.lost"), true);
            } else if (resolved.confirmed()) {
                saveLock(stack, tag.getCompound(TARGET), resolved);
                player.playNotifySound(SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, .7f, 1.5f);
            }
        } else if (p.closerToCenterThan(player.position(), 32)) {
            level.sendParticles(player, ParticleTypes.END_ROD, false, p.getX() + .5, p.getY() + 1.25,
                p.getZ() + .5, 5, .17, .35, .17, .02);
        }
    }

    @Override
    public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tips, TooltipFlag flag) {
        tips.add(Field.text("scan.mode", label(mode(data(stack)))).copy().withStyle(ChatFormatting.AQUA));
        tips.add(Field.text("scan.help").copy().withStyle(ChatFormatting.GRAY));
        tips.add(Field.text("scan.sample").copy().withStyle(ChatFormatting.GRAY));
    }
}
