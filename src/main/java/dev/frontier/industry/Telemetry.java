package dev.frontier.industry;

import java.util.List;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

/** The telemetry unit already used in avionics doubles as a reusable, read-only survey tool. */
public final class Telemetry extends Item {
    Telemetry(Properties properties){super(properties);}
    private static void open(Player player){
        if(!(player instanceof ServerPlayer sp)||sp.isSpectator()||sp.getCooldowns().isOnCooldown(Industry.item("sensor")))return;
        sp.getCooldowns().addCooldown(Industry.item("sensor"),40);
        var batch=SurveyMenu.take(sp);
        sp.openMenu(new SimpleMenuProvider((id,bag,p)->new SurveyMenu(id,batch),Component.literal("车间巡检")),batch::write);
    }
    @Override public InteractionResultHolder<ItemStack> use(Level level,Player p,InteractionHand hand){
        open(p);return InteractionResultHolder.sidedSuccess(p.getItemInHand(hand),level.isClientSide);
    }
    @Override public InteractionResult onItemUseFirst(ItemStack held,UseOnContext ctx){
        if(ctx.getPlayer()==null||ctx.getPlayer().isSpectator())return InteractionResult.PASS;
        if(ctx.getPlayer().isShiftKeyDown()){
            if(!(ctx.getLevel().getBlockState(ctx.getClickedPos()).getBlock() instanceof LineBlock))return InteractionResult.PASS;
            if(ctx.getPlayer() instanceof ServerPlayer sp)FlowMenu.open(sp,ctx.getClickedPos());
            return InteractionResult.sidedSuccess(ctx.getLevel().isClientSide);
        }
        if(ctx.getLevel().getBlockState(ctx.getClickedPos()).getBlock() instanceof LineBlock line
                &&(line.meter||line.key.equals("sorter")))return InteractionResult.PASS;
        open(ctx.getPlayer());return InteractionResult.sidedSuccess(ctx.getLevel().isClientSide);
    }
    @Override public void appendHoverText(ItemStack stack,TooltipContext context,List<Component> lines,TooltipFlag flags){
        lines.add(Component.literal("§b右击检查身边 48 格内的机器"));
        lines.add(Component.literal("§7点列表里的设备可标出位置，60 秒后消失。"));
        lines.add(Component.literal("§e潜行右击传送带或管道，记录最近 60 秒的送出量。"));
    }
}
