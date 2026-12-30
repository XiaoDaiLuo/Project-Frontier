package dev.frontier.grid;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;

/** Commemorative item. No crafting recipe or generic block inventory contains it. */
final class FlightRecord extends Item {
    FlightRecord(Properties properties) { super(properties); }

    static ItemStack create(ServerPlayer commander, BlockPos pad, long day) {
        ItemStack record = new ItemStack(Grid.RECORD.get());
        CompoundTag entry = new CompoundTag();
        entry.putUUID("FrontierFlight", UUID.randomUUID());
        entry.putString("Commander", commander.getGameProfile().getName());
        entry.putLong("LaunchSite", pad.asLong());
        entry.putLong("FlightDay", day);
        record.set(DataComponents.CUSTOM_DATA, CustomData.of(entry));
        return record;
    }

    @Override public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag entry = data == null ? null : data.copyTag();
        if (entry == null || !entry.hasUUID("FrontierFlight")) {
            lines.add(LaunchPlan.say("record_hint").withStyle(ChatFormatting.AQUA));
            return;
        }
        BlockPos origin = BlockPos.of(entry.getLong("LaunchSite"));
        String flight = entry.getUUID("FrontierFlight").toString().substring(0, 8).toUpperCase(Locale.ROOT);
        lines.add(LaunchPlan.say("record_id", flight, entry.getString("Commander")).withStyle(ChatFormatting.GOLD));
        lines.add(LaunchPlan.say("record_site", entry.getLong("FlightDay"), origin.getX(), origin.getY(), origin.getZ())
            .withStyle(ChatFormatting.AQUA));
        lines.add(LaunchPlan.say("record_story").withStyle(ChatFormatting.GRAY));
    }
}
