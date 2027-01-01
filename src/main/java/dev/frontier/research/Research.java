package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.TransferAccess;
import dev.frontier.industry.Mill;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.capabilities.*;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.extensions.IMenuTypeExtension;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.registries.*;

public final class Research {
    static final String BENCH="trial_bench", CHUCK="frontier:trial_chuck", HEAD="frontier:trial_head";
    private static final DeferredRegister.Blocks BLOCKS=DeferredRegister.createBlocks("frontier");
    private static final DeferredRegister.Items ITEMS=DeferredRegister.createItems("frontier");
    private static final DeferredRegister<BlockEntityType<?>> TYPES=DeferredRegister.create(BuiltInRegistries.BLOCK_ENTITY_TYPE,"frontier");
    private static final DeferredRegister<MenuType<?>> MENUS=DeferredRegister.create(BuiltInRegistries.MENU,"frontier");
    public static final DeferredBlock<TrialBlock> BLOCK=BLOCKS.register(BENCH,TrialBlock::new);
    static final Supplier<BlockEntityType<TrialBench>> TYPE=TYPES.register(BENCH,
            ()->BlockEntityType.Builder.of(TrialBench::new,BLOCK.get()).build(null));
    static final Supplier<MenuType<ResearchMenu>> MENU=MENUS.register(BENCH,
            ()->IMenuTypeExtension.create((id,inv,buf)->new ResearchMenu(id)));
    private Research(){}
    public static void init(IEventBus bus){
        ITEMS.registerSimpleBlockItem(BLOCK,new Item.Properties().stacksTo(1));
        for(String id:List.of("trial_chuck","trial_head")) ITEMS.registerSimpleItem(id);
        for(var s:ResearchRules.SAMPLES.values()) ITEMS.registerSimpleItem(
            ResourceLocation.parse(s.id()).getPath(),new Item.Properties().stacksTo(1));
        BLOCKS.register(bus); ITEMS.register(bus); TYPES.register(bus); MENUS.register(bus);
        bus.addListener(Research::capabilities);
        bus.addListener(ResearchMenu::network);
        if(FMLEnvironment.dist.isClient()) ResearchClient.install(bus);
        NeoForge.EVENT_BUS.addListener(Research::beforeBreak);
        NeoForge.EVENT_BUS.addListener(Research::observeMachine);
        BenchScheduler.init();
        StudyAwards.init();
    }
    private static void capabilities(RegisterCapabilitiesEvent e){
        e.registerBlockEntity(Capabilities.ItemHandler.BLOCK,TYPE.get(),(b,side)->TransferAccess.items(b,side,b.items(side)));
        e.registerBlockEntity(Capabilities.EnergyStorage.BLOCK,TYPE.get(),(b,side)->TransferAccess.power(b,side,b.energy(side)));
    }
    private static void beforeBreak(BlockEvent.BreakEvent e){
        if(e.getLevel() instanceof ServerLevel level && e.getState().is(BLOCK.get()) &&
           level.getBlockEntity(e.getPos()) instanceof TrialBench b && e.getPlayer() instanceof ServerPlayer p && !b.removable(p)){
            p.displayClientMessage(Component.literal("请让原队管理员等本批完成，停止托管并卸下夹座和光读头，再到设置点「解除绑定」。"),true);
            e.setCanceled(true);
        }
    }
    public static void open(ServerPlayer p,String code){ ResearchMenu.show(p,null,ResearchRules.find(code)); }
    private static void observeMachine(net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock event){
        if(event.getEntity() instanceof ServerPlayer p && p.isShiftKeyDown() && event.getItemStack().isEmpty()
                && witness(p,event.getPos()))p.displayClientMessage(Component.literal("已出示这台机器"),true);
    }
    public static boolean witness(ServerPlayer p,BlockPos pos){
        ServerLevel l=p.serverLevel();
        if(l.dimension()!=Level.OVERWORLD||!l.hasChunkAt(pos)||!p.canInteractWithBlock(pos,2))return false;
        var state=l.getBlockState(pos);
        String name=Mill.key(state);
        String key=name.isEmpty()?BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString():"frontier:"+name;
        if(ResearchRules.ALL.stream().noneMatch(n->n.witness().equals(key)))return false;
        if(!Mill.permits(p,pos,state))return false;
        UUID team=IndustryLedger.team(p),claim=IndustryLedger.claim(l,pos);
        if(team==null||claim!=null&&!team.equals(claim))return false;
        if(Mill.formed(state)){
            BlockPos anchor=Mill.anchor(pos,state);
            if(!l.hasChunkAt(anchor))return false;
            var core=l.getBlockState(anchor);
            if(!Mill.sameAssembly(state,core)||!Mill.complete(l,anchor,core))return false;
        }
        new ResearchBook(l.getServer(),team).observe(key);
        return true;
    }
    public static Component title(String code){
        var node=ResearchRules.find(code);
        return Component.literal(node==null?"科研":node.code()+"  "+node.name());
    }
    public static int remaining(MinecraftServer s,UUID team,String code,String itemId){
        if(team==null||!s.isSameThread())return 0;
        return new ResearchBook(s,team).goods(ResearchRules.find(code),itemId);
    }
    public static boolean flight(MinecraftServer s,UUID team,ItemStack original){
        if(original==null||!original.is(item("frontier:flight_record")))return false;
        var data=original.get(DataComponents.CUSTOM_DATA);
        if(data==null)return false;
        var tag=data.copyTag();
        return tag.hasUUID("FrontierFlight") && tag.contains("LaunchSite") && tag.contains("FlightDay") &&
                !tag.getString("Commander").isEmpty() && flight(s,team,tag.getUUID("FrontierFlight"));
    }
    /** Call with the actual signed flight id, never a quest reward or a player-supplied UUID. */
    public static boolean flight(MinecraftServer s,UUID team,UUID flight){
        if(team==null||flight==null||!s.isSameThread()||!IndustryLedger.active(s,team))return false;
        var book=new ResearchBook(s,team);
        var log=IndustryLedger.global(s,"researchFlights");
        if(!book.root.hasUUID("seal"))book.root.putUUID("seal",UUID.randomUUID());
        UUID seal=book.root.getUUID("seal");
        String key=flight.toString();
        if(log.contains(key)&&(!log.hasUUID(key)||!seal.equals(log.getUUID(key))))return false;
        log.putUUID(key,seal);
        book.observe("frontier:flight_record");
        return true;
    }
    /** M4 has certified the original site's handoff. The station can move,
     * but a paid order can travel only within the same research account. */
    public static void follow(ServerLevel level,BlockPos pos,UUID team,UUID seal){
        String key=Long.toString(pos.asLong());
        var sites=BenchScheduler.index(level);
        if(!sites.hasUUID(key)||!dev.frontier.remote.RemoteWorks.ownsExternal(level,team,pos,seal))return;
        var book=new ResearchBook(level.getServer(),team);
        var stations=book.benches();
        if(!stations.contains(key)&&!IndustryLedger.fetch(book.server,book.team,"research","benches",key,"seal",seal,
                (previous,row)->{
                    if(!row.getBoolean("remote"))return false;
                    if(!IndustryLedger.same(previous,book.team))
                        new BenchWork(new ResearchBook(book.server,previous),pos,row).detach();
                    return true;
                }))return;
        var row=stations.getCompound(key);
        if(!row.getBoolean("remote")||!row.hasUUID("seal")||!seal.equals(row.getUUID("seal")))return;
        sites.putUUID(key,team);
        book.dirty();
    }
    static Item item(String id){return BuiltInRegistries.ITEM.get(ResourceLocation.parse(id));}
    static String key(ItemStack s){return BuiltInRegistries.ITEM.getKey(s.getItem()).toString();}
    static boolean plain(ItemStack s){return !s.isEmpty()&&ItemStack.isSameItemSameComponents(s,new ItemStack(s.getItem()));}
    public static int transfer(ServerLevel l,UUID team,BlockPos pos,Direction side,String key,int amount,boolean input,boolean simulate){
        if(!input||amount<=0)return 0;
        var b=BenchScheduler.remote(l,team,pos);
        return b==null?0:b.insert(b.side(side),key,amount,simulate);
    }
    public static List<String> offers(ServerLevel l,UUID team,BlockPos pos,Direction side){return List.of();}
    public static IEnergyStorage power(ServerLevel l,UUID team,BlockPos pos,Direction side){
        var b=BenchScheduler.remote(l,team,pos);
        return b!=null && side==b.facing().getOpposite()?new TrialBench.PortPower(()->BenchScheduler.remote(l,team,pos)):null;
    }
    public static boolean protectedAt(ServerLevel level,BlockPos pos){return BenchScheduler.protectedAt(level,pos);}
}
