package dev.frontier.field;

import dev.frontier.grid.ClaimAccess;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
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

/** Two-point router. The selected source lives on the tool, in server-written item data.
 * The server recomputes the complete route on the second click. */
public final class RouterItem extends Item {
    private static final String KEY="frontier_link";
    record Mark(RoutePath.Pin pin, String dimension, String material, int turn) {
        String issue(Player player, Routing.Material selected) {
            if (!dimension.equals(player.level().dimension().location().toString())) return "world";
            if (selected==null || !selected.key().equals(material)) return "changed";
            return null;
        }
    }

    RouterItem(Properties props) { super(props); }

    static Mark mark(ItemStack tool) {
        CompoundTag data=ScannerItem.data(tool).getCompound(KEY);
        if (!data.contains("start")) return null;
        Direction side=data.contains("face") ? Direction.from3DDataValue(data.getInt("face")) : null;
        return new Mark(new RoutePath.Pin(BlockPos.of(data.getLong("start")),side),
            data.getString("world"),data.getString("material"),Math.floorMod(data.getInt("turn"),6));
    }
    private static void set(ItemStack stack, Mark mark) {
        CustomData.update(DataComponents.CUSTOM_DATA,stack,outer -> {
            if (mark==null) { outer.remove(KEY); return; }
            CompoundTag t=new CompoundTag();
            t.putLong("start",mark.pin().pos().asLong());
            t.putString("world",mark.dimension());
            t.putString("material",mark.material());
            t.putInt("turn",mark.turn());
            if (mark.pin().port()!=null) t.putInt("face",mark.pin().port().get3DDataValue());
            outer.put(KEY,t);
        });
    }
    static Component label(String id, Object... args) { return Field.text("route."+id,args); }
    static Component coordinates(BlockPos pos) {
        return Component.literal(pos.getX()+" "+pos.getY()+" "+pos.getZ());
    }
    static Component reason(Routing.Plan plan) {
        if ("same".equals(plan.error())) return label("same");
        if ("far".equals(plan.error())) return label("far",plan.path().length(),RoutePath.LIMIT);
        if (plan.error()!=null) return label("error",label(plan.error()),coordinates(plan.firstBad()));
        if (!plan.canBuild()) return label("short",plan.needed(),plan.available());
        return label("bill",plan.needed(),plan.available()==Integer.MAX_VALUE ? "∞" : plan.available(),plan.matched());
    }
    private static void warn(ServerPlayer p, Component text) {
        p.playNotifySound(SoundEvents.NOTE_BLOCK_BASS.value(),SoundSource.PLAYERS,.45f,.8f);
        p.displayClientMessage(text.copy().withStyle(ChatFormatting.GOLD),true);
    }

    private void select(ServerPlayer player, ItemStack stack, BlockPos hit, Direction face) {
        if (player.getCooldowns().isOnCooldown(this)) return;
        player.getCooldowns().addCooldown(this,4);
        var material=Routing.selected(player);
        Mark m=mark(stack);
        if (m!=null && m.issue(player,material)!=null) { warn(player,label(m.issue(player,material))); return; }
        if (material==null) { warn(player,label("sample")); return; }
        if (!ClaimAccess.canEdit(player,hit)) { warn(player,label("claim")); return; }
        RoutePath.Pin pin=Routing.pin(player,material,hit,face);
        if (m==null) {
            var issue=Routing.checkStart(player,pin,material);
            if (issue!=null) { warn(player,label(issue)); return; }
            set(stack,new Mark(pin,player.level().dimension().location().toString(),material.key(),0));
            player.displayClientMessage(label("origin",coordinates(pin.pos())),true);
            player.playNotifySound(SoundEvents.LODESTONE_COMPASS_LOCK,SoundSource.PLAYERS,.65F,1.2F);
            return;
        }
        if (player.isShiftKeyDown()) {
            var path=Routing.path(player,material,m.pin(),pin,m.turn()+1);
            int turn=(m.turn()+1)%(path.choices()==0?6:path.choices());
            set(stack,new Mark(m.pin(),m.dimension(),m.material(),turn));
            Component text=path.choices()==0 ? label("adjust") : label("order",path.axis(),turn%path.choices()+1,path.choices());
            player.displayClientMessage(text,true);
            player.playNotifySound(SoundEvents.LEVER_CLICK,SoundSource.PLAYERS,.45F,1.3F);
            return;
        }
        var plan=Routing.plan(player,material,m.pin(),pin,m.turn());
        if (!plan.canBuild()) { warn(player,reason(plan)); return; }
        player.getCooldowns().addCooldown(this,12);
        if (!RouteTransaction.build(player,plan)) { warn(player,label("veto")); return; }
        set(stack,null);
        player.displayClientMessage(label("done",plan.needed(),plan.matched()),true);
        if (plan.needed()>0) player.level().playSound(null,hit,SoundEvents.METAL_PLACE,SoundSource.BLOCKS,.7f,.9F);
        player.playNotifySound(SoundEvents.AMETHYST_BLOCK_CHIME,SoundSource.PLAYERS,.6F,1.5F);
    }

    @Override public InteractionResult onItemUseFirst(ItemStack tool, UseOnContext context) {
        if (context.getHand()!=InteractionHand.MAIN_HAND || context.getPlayer()==null) return InteractionResult.PASS;
        if (context.getLevel().isClientSide) return InteractionResult.SUCCESS;
        if (!(context.getPlayer() instanceof ServerPlayer player) || player instanceof FakePlayer) return InteractionResult.FAIL;
        select(player,tool,context.getClickedPos(),context.getClickedFace());
        return InteractionResult.CONSUME;
    }
    @Override public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack=player.getItemInHand(hand);
        if (hand!=InteractionHand.MAIN_HAND) return InteractionResultHolder.pass(stack);
        if (player instanceof ServerPlayer p && !(p instanceof FakePlayer) && !p.getCooldowns().isOnCooldown(this)) {
            Mark m=mark(stack);
            if (m!=null && p.isShiftKeyDown()) {
                set(stack,null);
                p.displayClientMessage(label("cancelled"),true);
                p.playNotifySound(SoundEvents.LEVER_CLICK,SoundSource.PLAYERS,.45f,.65f);
            } else p.displayClientMessage(m==null ? label("help") : label("origin",coordinates(m.pin().pos())),true);
            p.getCooldowns().addCooldown(this,4);
        }
        return InteractionResultHolder.sidedSuccess(stack,level.isClientSide);
    }
    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tips, TooltipFlag flags) {
        Mark m=mark(stack);
        if (m!=null) tips.add(label("origin",coordinates(m.pin().pos())).copy().withStyle(ChatFormatting.GOLD));
        tips.add(label("sample").copy().withStyle(ChatFormatting.AQUA));
        tips.add(label("help").copy().withStyle(ChatFormatting.GRAY));
        tips.add(label("controls").copy().withStyle(ChatFormatting.GRAY));
        tips.add(label("atomic").copy().withStyle(ChatFormatting.DARK_AQUA));
    }
}
