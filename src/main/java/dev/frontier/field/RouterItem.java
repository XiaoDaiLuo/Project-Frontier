package dev.frontier.field;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.vault.Vault;
import dev.frontier.vault.VaultCounts;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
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
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.util.FakePlayer;

/** Two-point router. The selected source lives on the tool, in server-written item data.
 * The server recomputes the complete route on the second click. */
public final class RouterItem extends Item {
    private static final String KEY="frontier_link";
    static int source(Player player) {
        return player.hasInfiniteMaterials() ? -1 : Vault.source(player);
    }

    // Bind the source, not the balance. Replenishing the original supply remains valid.
    private static CompoundTag payment(ServerPlayer player,RoutePath.Pin pin) {
        var level=player.serverLevel();
        var server=level.getServer();
        var tag=new CompoundTag();
        tag.putUUID("Player",player.getUUID());
        tag.putUUID("World",IndustryLedger.world(server));
        tag.putInt("Source",source(player));
        UUID team=IndustryLedger.team(player);
        if (team!=null) {
            tag.putUUID("Team",team);
            tag.putLong("Epoch",IndustryLedger.epoch(server,team));
            tag.putLong("Revision",IndustryLedger.revision(server,team));
        }
        tag.putLong("Claim",IndustryLedger.claimEpoch(level,pin.pos()));
        if (pin.host()!=null) tag.putLong("HostClaim",IndustryLedger.claimEpoch(level,pin.host()));
        return tag;
    }

    record Mark(RoutePath.Pin pin, String dimension, String material, int turn, CompoundTag payment) {
        static Mark read(CompoundTag data) {
            if (!data.contains("start")) return null;
            Direction side=data.contains("face") ? Direction.from3DDataValue(data.getInt("face")) : null;
            return new Mark(new RoutePath.Pin(BlockPos.of(data.getLong("start")),side),
                data.getString("world"),data.getString("material"),Math.floorMod(data.getInt("turn"),16),
                data.getCompound("payment"));
        }
        CompoundTag save() {
            CompoundTag t=new CompoundTag();
            t.putLong("start",pin.pos().asLong());
            t.putString("world",dimension);
            t.putString("material",material);
            t.putInt("turn",turn);
            if (pin.port()!=null) t.putInt("face",pin.port().get3DDataValue());
            t.put("payment",payment.copy());
            return t;
        }
        Mark withTurn(int next) { return new Mark(pin,dimension,material,next,payment); }
        boolean validPayment() {
            if (!payment.hasUUID("Player") || !payment.hasUUID("World") || !payment.contains("Source",Tag.TAG_INT)
                    || !payment.contains("Claim",Tag.TAG_LONG) || pin.host()!=null && !payment.contains("HostClaim",Tag.TAG_LONG)) return false;
            int source=sourceId();
            if (source < -1 || source>2) return false;
            if (!payment.contains("Team")) return source<=0 && !payment.contains("Epoch") && !payment.contains("Revision");
            return payment.hasUUID("Team") && payment.contains("Epoch",Tag.TAG_LONG) && payment.getLong("Epoch")>0
                && payment.contains("Revision",Tag.TAG_LONG) && payment.getLong("Revision")>0;
        }
        int sourceId() { return payment.getInt("Source"); }
        boolean matches(CompoundTag live) { return validPayment() && payment.equals(live); }
        boolean preview(UUID actor,int source) {
            return validPayment() && payment.getUUID("Player").equals(actor) && sourceId()==source;
        }
        boolean current(Player player) {
            if (player instanceof ServerPlayer sp) return matches(RouterItem.payment(sp,pin));
            return preview(player.getUUID(),source(player));
        }
        String issue(Player player, Routing.Material selected) {
            if (!dimension.equals(player.level().dimension().location().toString())) return "world";
            if (!current(player)) return "expired";
            if (selected==null || !selected.key().equals(material)) return "changed";
            return null;
        }
        Component origin() {
            if (!validPayment()) return label("stale");
            return withSource(label("origin",coordinates(pin.pos())),sourceId());
        }
    }

    RouterItem(Properties props) { super(props); }

    static Mark mark(ItemStack tool) {
        if (!tool.has(DataComponents.CUSTOM_DATA)) return null;
        return Mark.read(ScannerItem.data(tool).getCompound(KEY));
    }
    private static void set(ItemStack stack, Mark mark) {
        CustomData.update(DataComponents.CUSTOM_DATA,stack,outer -> {
            if (mark==null) { outer.remove(KEY); return; }
            outer.put(KEY,mark.save());
        });
    }
    // Team revisions are server-only. Invalidate a held start without silently turning
    // the next endpoint click into a new start. That click acknowledges the expiry.
    @Override public void inventoryTick(ItemStack tool,Level level,Entity wearer,int slot,boolean selected) {
        if (!selected || !(wearer instanceof ServerPlayer player) || player.tickCount%10!=0
                || !tool.has(DataComponents.CUSTOM_DATA)) return;
        var mark=mark(tool);
        if (mark!=null && !mark.payment().isEmpty() && mark.dimension().equals(level.dimension().location().toString())
                && !mark.current(player)) {
            set(tool,new Mark(mark.pin(),mark.dimension(),mark.material(),mark.turn(),new CompoundTag()));
        }
    }
    static Component label(String id, Object... args) { return Field.text("route."+id,args); }
    static Component withSource(Component title,int source) {
        return title.copy().append("  ·  ").append(source<0 ? label("creative")
            : Component.translatable("wiring.frontier.source."+source));
    }
    static Component coordinates(BlockPos pos) {
        return Component.literal(pos.getX()+" "+pos.getY()+" "+pos.getZ());
    }
    static Component bill(Routing.Plan plan,boolean creative) {
        return label("bill",plan.needed(),creative?"∞":VaultCounts.compact(plan.available()),plan.matched());
    }
    static Component reason(Routing.Plan plan) {
        if ("expired".equals(plan.error())) return label("expired");
        if ("same".equals(plan.error())) return label("same");
        if ("far".equals(plan.error())) return label("far",plan.path().length(),RoutePath.LIMIT);
        if (plan.error()!=null) return label("error",label(plan.error()),coordinates(plan.firstBad()));
        if (!plan.canBuild()) return label("short",plan.needed(),plan.available());
        return bill(plan,plan.mark()!=null&&plan.mark().sourceId()==-1);
    }
    private static void warn(ServerPlayer p, Component text) {
        p.playNotifySound(SoundEvents.NOTE_BLOCK_BASS.value(),SoundSource.PLAYERS,.45f,.8f);
        p.displayClientMessage(text.copy().withStyle(ChatFormatting.GOLD),true);
    }
    private void expired(ServerPlayer player, ItemStack tool) {
        set(tool,null);
        player.getCooldowns().addCooldown(this,12);
        warn(player,label("expired"));
    }

    private void select(ServerPlayer player, ItemStack stack, BlockPos hit, Direction face) {
        if (player.getCooldowns().isOnCooldown(this)) return;
        player.getCooldowns().addCooldown(this,4);
        var material=Routing.selected(player);
        Mark m=mark(stack);
        if (m!=null) {
            String issue=m.issue(player,material);
            if ("expired".equals(issue)) { expired(player,stack); return; }
            if (issue!=null) { warn(player,label(issue)); return; }
        }
        if (material==null) { warn(player,label("sample")); return; }
        if (!ClaimAccess.canEdit(player,hit)) { warn(player,label("claim")); return; }
        RoutePath.Pin pin=Routing.pin(player,material,hit,face);
        if (m==null) {
            var issue=Routing.checkStart(player,pin,material);
            if (issue!=null) { warn(player,label(issue)); return; }
            var start=new Mark(pin,player.level().dimension().location().toString(),material.key(),0,payment(player,pin));
            if (!start.validPayment()) { warn(player,label("expired")); return; }
            set(stack,start);
            player.displayClientMessage(start.origin(),true);
            player.playNotifySound(SoundEvents.LODESTONE_COMPASS_LOCK,SoundSource.PLAYERS,.65F,1.2F);
            return;
        }
        if (player.isShiftKeyDown()) {
            var path=Routing.path(player,material,m.pin(),pin,m.turn()+1);
            int turn=(m.turn()+1)%(path.choices()==0?6:path.choices());
            set(stack,m.withTurn(turn));
            Component text=path.choices()==0 ? label("adjust") : label("order",path.axis(),turn%path.choices()+1,path.choices());
            player.displayClientMessage(text,true);
            player.playNotifySound(SoundEvents.LEVER_CLICK,SoundSource.PLAYERS,.45F,1.3F);
            return;
        }
        var plan=Routing.plan(player,material,m.pin(),pin,m.turn());
        if (!m.equals(plan.mark())) { expired(player,stack); return; }
        if (!plan.canBuild()) {
            if ("expired".equals(plan.error())) expired(player,stack);
            else warn(player,withSource(reason(plan),m.sourceId()));
            return;
        }
        player.getCooldowns().addCooldown(this,12);
        if (!RouteTransaction.build(player,plan)) {
            if (!m.current(player)) expired(player,stack);
            else warn(player,label("veto"));
            return;
        }
        set(stack,null);
        player.displayClientMessage(withSource(label("done",plan.needed(),plan.matched()),m.sourceId()),true);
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
            } else if (m!=null && "expired".equals(m.issue(p,Routing.selected(p)))) expired(p,stack);
            else p.displayClientMessage(m==null ? label("help") : m.origin(),true);
            p.getCooldowns().addCooldown(this,4);
        }
        return InteractionResultHolder.sidedSuccess(stack,level.isClientSide);
    }
    @Override public void appendHoverText(ItemStack stack, Item.TooltipContext ctx, List<Component> tips, TooltipFlag flags) {
        Mark m=mark(stack);
        if (m!=null) tips.add(m.origin().copy().withStyle(ChatFormatting.GOLD));
        tips.add(label("sample").copy().withStyle(ChatFormatting.AQUA));
        tips.add(label("help").copy().withStyle(ChatFormatting.GRAY));
        tips.add(label("controls").copy().withStyle(ChatFormatting.GRAY));
        tips.add(label("atomic").copy().withStyle(ChatFormatting.DARK_AQUA));
    }
}
