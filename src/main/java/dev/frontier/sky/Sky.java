package dev.frontier.sky;

import dev.frontier.grid.ClaimAccess;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.*;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.*;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.registries.*;

/** A player-built orbital power station. Only the central station ticks. */
public final class Sky {
    private Sky(){}
    private static final DeferredRegister.Blocks BLOCKS=DeferredRegister.createBlocks("frontier");
    private static final DeferredRegister.Items ITEMS=DeferredRegister.createItems("frontier");
    private static final DeferredRegister<BlockEntityType<?>> TYPES=DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE,"frontier");
    private static final DeferredRegister<MenuType<?>> MENUS=DeferredRegister.create(BuiltInRegistries.MENU,"frontier");
    private static final Map<String,DeferredBlock<Block>> PARTS=new LinkedHashMap<>();
    private static final Map<String,Supplier<Item>> GIFTS=new LinkedHashMap<>();
    public static final DeferredItem<Item> CHART=ITEMS.registerItem("sky_chart",Chart::new,new Item.Properties().stacksTo(1));
    public static final Supplier<BlockEntityType<SkyCore>> CORE=TYPES.register("sky_core",
        ()->BlockEntityType.Builder.of(SkyCore::new,block("sky_console")).build(null));
    public static final Supplier<BlockEntityType<SkyDock>> DOCK=TYPES.register("sky_dock",
        ()->BlockEntityType.Builder.of(SkyDock::new,block("sky_dock")).build(null));
    public static final Supplier<MenuType<SkyMenu>> MENU=MENUS.register("sky_console",()->IMenuTypeExtension.create(SkyMenu::client));
    public static Block block(String key){return PARTS.get(key).get();}
    public static Item gift(int index){return GIFTS.get(SkyOrders.GIFTS.get(index)).get();}
    public static boolean ours(Block b){return b instanceof SkyPart;}
    /** Resolve the project directly from its receipt. Do not call a capability
     * or a claim gate here: this lookup is itself used by those gates. */
    @org.jetbrains.annotations.Nullable
    public static UUID powerOwner(ServerLevel level, BlockPos pos, BlockState state) {
        if (!level.getServer().isSameThread() || !level.hasChunkAt(pos))
            return dev.frontier.core.IndustryLedger.UNKNOWN_CLAIM;
        if (state.is(SkyReceiver.SOCKET.get()) && level.getBlockEntity(pos) instanceof ReceiverUnit receiver) {
            var seat = receiver.binding(level);
            return seat == null ? null : seat.owner();
        }
        if (state.is(block("sky_grid"))) {
            BlockPos dock = pos.west(2);
            if (level.hasChunkAt(dock) && level.getBlockEntity(dock) instanceof SkyDock unit)
                return unit.powerOwner();
        }
        // Empty sockets and unassembled docks have no live energy capability.
        return null;
    }
    public static void init(IEventBus bus){
        for(String key:List.of("sky_console","sky_dock","sky_light","sky_feed_a","sky_feed_b","sky_feed_c","sky_grid",
            "sky_liquid","sky_graphite","sky_girder","sky_ceramic","sky_copper","sky_tread","sky_socket","sky_coil",
            "sky_guard","sky_arc","sky_beacon","sky_flux","sky_sun","sky_scope")){
            PARTS.put(key,BLOCKS.register(key,()->make(key)));
        }
        ITEMS.register("sky_console",()->new BlockItem(block("sky_console"),new Item.Properties().stacksTo(1).rarity(Rarity.RARE)){
            @Override public void appendHoverText(ItemStack s,TooltipContext c,List<Component> lines,TooltipFlag flags){
                lines.add(Component.literal("§b首航后 · 以中控台为中心建造天穹枢纽"));
                lines.add(Component.literal("§7先用勘察图检查场地，69×69 范围要属于同一领地。"));
                lines.add(Component.literal("§7拿飞行记录右击登记，再空手打开中控台。"));
            }
        });
        for(String k:SkyOrders.GIFTS)GIFTS.put(k,ITEMS.registerItem(k,RecordItem::new,
            new Item.Properties().stacksTo(1).rarity(k.equals("sky_medal")?Rarity.EPIC:Rarity.RARE)));
        BLOCKS.register(bus);ITEMS.register(bus);TYPES.register(bus);MENUS.register(bus);
        bus.addListener(SkyPort::register);
        NeoForge.EVENT_BUS.addListener(Sky::protect);
        SkyReceiver.init(bus);
    }
    private static Block make(String key){
        var properties=BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(5.0F,3600.0F)
            .sound(SoundType.NETHERITE_BLOCK).pushReaction(PushReaction.BLOCK).requiresCorrectToolForDrops();
        if(!key.equals("sky_console"))properties.noLootTable();
        if(key.equals("sky_light"))return new SkyPart.Light(key,properties.noOcclusion().lightLevel(s->s.getValue(SkyPart.Light.LIT)?14:1));
        int emission=switch(key){
            case "sky_sun"->15;
            case "sky_beacon"->11;
            case "sky_arc","sky_flux"->10;
            case "sky_console"->5;
            case "sky_dock","sky_feed_a","sky_feed_b","sky_feed_c","sky_grid","sky_liquid","sky_scope"->3;
            default->0;
        };
        if(emission!=0)properties.lightLevel(s->emission);
        if(key.equals("sky_console"))return new SkyPart.Machine(key,properties.noOcclusion());
        if(key.equals("sky_dock"))return new SkyPart.Machine(key,properties);
        return new SkyPart(key,properties);
    }
    private static void protect(BlockEvent.BreakEvent event){
        if(!(event.getLevel() instanceof ServerLevel world)||!(event.getState().getBlock() instanceof SkyPart part))return;
        var pos=event.getPos();
        var be=world.getBlockEntity(pos);
        if((be instanceof SkyCore core&&core.locked())||be instanceof SkyDock){
            event.setCanceled(true);
            event.getPlayer().displayClientMessage(Component.literal("§e这是枢纽的控制设备，请在中控台里安全拆除。"),true);
        }
    }
    static final class Chart extends Item{
        Chart(Properties p){super(p);}
        @Override public net.minecraft.world.InteractionResultHolder<ItemStack> use(net.minecraft.world.level.Level level,
                net.minecraft.world.entity.player.Player actor, net.minecraft.world.InteractionHand hand) {
            var stack=actor.getItemInHand(hand);
            if (hand!=net.minecraft.world.InteractionHand.MAIN_HAND || !actor.isShiftKeyDown()
                    || !actor.getOffhandItem().is(SkyOrders.lookup("frontier:flight_record")))
                return net.minecraft.world.InteractionResultHolder.pass(stack);
            if (actor instanceof ServerPlayer p) SkyReceiver.retired(p);
            return net.minecraft.world.InteractionResultHolder.sidedSuccess(stack,level.isClientSide);
        }
        @Override public InteractionResult useOn(UseOnContext context){
            var p=context.getClickedPos();
            if(!context.getLevel().getBlockState(p).is(block("sky_console")))p=p.relative(context.getClickedFace());
            boolean clear=context.getPlayer()!=null&&context.getPlayer().isShiftKeyDown();
            if(context.getLevel().isClientSide)SkyProjection.pin(context.getLevel(),p,clear);
            if(clear && context.getPlayer() instanceof ServerPlayer player && player.serverLevel().hasChunkAt(p)
                    && player.serverLevel().getBlockEntity(p) instanceof SkyCore core)core.confirmHandover(player);
            if(!clear&&context.getPlayer() instanceof ServerPlayer player){
                ServerLevel w=player.serverLevel();
                if(!ClaimAccess.canEdit(player,p))return InteractionResult.FAIL;
                var report=SkySite.survey(w,p,player,!w.getBlockState(p).is(block("sky_console")));
                boolean live=w.getBlockEntity(p) instanceof SkyCore core&&core.locked();
                String message=live&&report.good()?"§a已经建好的部分是对的，还没建的位置留空着。":report.text();
                player.displayClientMessage(Component.literal("§b天穹勘察 · 中心 "+p.toShortString()+"§r\n"+message),false);
            }
            return InteractionResult.sidedSuccess(context.getLevel().isClientSide);
        }
        @Override public void appendHoverText(ItemStack s,TooltipContext c,List<Component> lines,TooltipFlag flags){
            lines.add(Component.literal("§b右击地面固定预览并检查场地，潜行右击取消。"));
            lines.add(Component.literal("§7占地 69×69、高 57。只检查建筑实际占用的位置。"));
            lines.add(Component.literal("§7副手拿原飞行记录，潜行右击空气可找已拆工程的受电器。"));
            lines.add(Component.literal("§7原登记人以前的个人队或已解散队伍的受电器，会归到当前队伍。"));
        }
    }
    static final class RecordItem extends Item{
        RecordItem(Properties p){super(p);}
        @Override public void appendHoverText(ItemStack s,TooltipContext c,List<Component> lines,TooltipFlag flags){
            var data=s.get(DataComponents.CUSTOM_DATA);
            if(data==null||!data.contains("SkyProject")){lines.add(Component.literal("§7在天穹中控台完成阶段后领取。"));return;}
            var n=data.copyTag();
            if(!n.hasUUID("SkyProject"))return;
            lines.add(Component.literal("§b天穹枢纽 · "+n.getUUID("SkyProject").toString().substring(0,8).toUpperCase(Locale.ROOT)));
            lines.add(Component.literal("§7"+BlockPos.of(n.getLong("SkyCenter")).toShortString()+" · 第 "+n.getLong("SkyDay")+" 天"));
            if(s.is(gift(3)))lines.add(Component.literal("§6轨道集光帆 24 / 24 · 准点 "+n.getInt("SkyStreak")+" 轮"));
        }
    }
}
