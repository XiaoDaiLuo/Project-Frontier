package dev.frontier.industry;

import net.minecraft.client.Minecraft;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.client.extensions.common.*;

@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class IndustryClient {
    public static java.util.function.Consumer<String> recipeBook;
    public static final net.minecraft.client.KeyMapping PLAN=new net.minecraft.client.KeyMapping("key.frontier.plan",
        net.neoforged.neoforge.client.settings.KeyConflictContext.IN_GAME,
        com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM,org.lwjgl.glfw.GLFW.GLFW_KEY_J,"key.categories.frontier");
    public static final net.minecraft.client.KeyMapping GUIDE=new net.minecraft.client.KeyMapping("key.frontier.guide",
        net.neoforged.neoforge.client.settings.KeyConflictContext.IN_GAME,
        com.mojang.blaze3d.platform.InputConstants.Type.KEYSYM,org.lwjgl.glfw.GLFW.GLFW_KEY_H,"key.categories.frontier");
    @SubscribeEvent public static void bindings(RegisterKeyMappingsEvent e){e.register(PLAN);e.register(GUIDE);}
    @SubscribeEvent public static void open(ScreenEvent.Opening e){
        if(e.getNewScreen()!=null&&e.getNewScreen().getClass()==net.minecraft.client.gui.screens.TitleScreen.class
                &&!Minecraft.getInstance().isDemo()&&!Boolean.getBoolean("frontier.vanillaTitle"))e.setNewScreen(new Landing());
    }
    @SubscribeEvent public static void tooltip(net.neoforged.neoforge.event.entity.player.ItemTooltipEvent e){
        if(e.getEntity()==null||e.getItemStack().isEmpty())return;
        var id=net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(e.getItemStack().getItem());
        if(!id.getNamespace().equals("frontier"))return;
        String key=id.getPath();
        var tips=e.getToolTip();
        String hint=null,details=null;
        Integer watts=Catalog.DATA.machines.get(key);
        if(watts!=null){
            hint="§e"+watts+" FE/t  §8·  §b"+Catalog.list(key).size()+" 道工艺";
            details=switch(key){
                case "quench"->"正下方要有熔岩源，另接水管供水。";
                case "greenhouse"->"放一株种苗，接水和电。每批用 1 份矿物肥料，种苗可取回。";
                case "retort","refinery"->"固体走传送带，液体走输液管，记得运走副产物。";
                case "uplink","collider"->"耗电大，建议单独供电，先确认线路够用。";
                default->"选工艺，放入原料并接电。换工艺从下批生效。";
            };
        }else if(Industry.LINES.containsKey(key)){
            var block=Industry.LINES.get(key).get();
            hint="§b"+switch(key){
                case "pump"->"放在静止水源正上方 · 每秒 1 桶，每桶 240 FE";
                case "tank"->"能存 64 桶 · 可用便携液罐和水桶装取";
                case "depot"->"同维度远程送货 · 先拿航线芯片点收货站";
                case "splitter"->"轮流往前、右、左送货，堵住的口跳过";
                case "merger"->"从背后和两侧收货，向前合流";
                case "sorter"->"拿物品右击设筛选目标 · 同样的货向右，其余直走";
                case "meter"->"拿一叠物品右击设数量，凑够一批才放行";
                case "manifold"->"背面进液，平均分给前、左、右";
                case "pipe"->"从背面抽液，箭头指向送出方向";
                default->"每 "+block.speed+" 刻最多 "+block.batch+" 件 · "+(1200*block.batch/block.speed)+" 件/分";
            };
            details=switch(key){
                case "depot"->"两站都要加载。每次发货耗 800 FE，每件加 40 FE。";
                case "tank","pipe","manifold"->"拆前先抽走液体。管线扳手右击设出液面。";
                case "meter","sorter"->"两手空着潜行右击可清除设置，红石信号暂停。";
                default->"用管线扳手点出货面，潜行右击设为反方向。";
            };
        }else hint=switch(key){
            case "wrench"->"§b点传送带或管道的侧面设出口，潜行右击反向。";
            case "dispatch_chip"->"§b先右击收货站，再右击发货站。潜行右击可改记录。";
            case "process_card"->"§b右击机器记下固定工艺，再右击同类机器套用。";
            case "drive_module"->"§e速度 2 倍 · 耗电功率 3 倍";
            case "efficiency_module"->"§b加工速度不变 · 省电 40%";
            case "ark"->"§b按 H 看发射坪图解，拿着方舟右击充满电的控制座。";
            default->null;
        };
        if(hint!=null)tips.add(net.minecraft.network.chat.Component.literal(hint));
        if(details!=null)tips.add(net.minecraft.network.chat.Component.literal(net.minecraft.client.gui.screens.Screen.hasShiftDown()?
            "§7"+details:"§8按住 Shift 查看操作"));
    }
    @SubscribeEvent public static void shortcut(ClientTickEvent.Post e){
        var mc=Minecraft.getInstance();
        while(GUIDE.consumeClick())if(mc.player!=null&&mc.screen==null)mc.setScreen(new WorkshopScreen(null));
        while(PLAN.consumeClick())if(mc.player!=null&&mc.screen==null)mc.setScreen(new PlannerScreen(null));
    }
    @SubscribeEvent public static void menus(RegisterMenuScreensEvent e){e.register(Industry.PANEL.get(),Dashboard::new);e.register(Industry.SURVEY.get(),SurveyScreen::new);e.register(Industry.FLOW.get(),FlowScreen::new);
        e.register(Industry.BAYS.get(),FreightScreen::new);
        e.register(dev.frontier.dispatch.Dispatch.MENU.get(),dev.frontier.dispatch.DispatchScreen::new);}
    @SubscribeEvent public static void compactScreens(net.neoforged.fml.event.lifecycle.FMLClientSetupEvent event){
        if(net.neoforged.fml.ModList.get().isLoaded("ftblibrary"))event.enqueueWork(()->Sidebar.exclude());
    }
    private static final class Sidebar {
        static void exclude(){
            dev.ftb.mods.ftblibrary.api.client.FTBLibraryClientApi.get().addSidebarScreenBlacklist(
                SurveyScreen.class.getName(),FlowScreen.class.getName(),dev.frontier.sky.SkyScreen.class.getName(),dev.frontier.dispatch.DispatchScreen.class.getName(),Dashboard.class.getName(),"dev.frontier.grid.GridScreen");
        }
    }
    @SubscribeEvent public static void fluidClients(RegisterClientExtensionsEvent e){
        Industry.TYPES.forEach((key,type)->e.registerFluidType(new IClientFluidTypeExtensions(){
            @Override public ResourceLocation getStillTexture(){return ResourceLocation.withDefaultNamespace("block/water_still");}
            @Override public ResourceLocation getFlowingTexture(){return ResourceLocation.withDefaultNamespace("block/water_flow");}
            @Override public int getTintColor(){return switch(key){case "petroleum"->0xff624035;case "distillate"->0xffffbc48;default->0xff75dabd;};}
        },type.get()));
    }
}
