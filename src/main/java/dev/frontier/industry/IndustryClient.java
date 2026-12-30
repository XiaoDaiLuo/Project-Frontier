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
                case "quench"->"正下方保留熔岩源，输液管另接水。";
                case "retort","refinery"->"物料和液体分开输送，记得接走副产物。";
                case "uplink","collider"->"建议独立供电，先检查线路额定容量。";
                default->"点进度条查看 JEI，点 + 固定工艺并补料。";
            };
        }else if(Industry.LINES.containsKey(key)){
            var block=Industry.LINES.get(key).get();
            hint="§b"+switch(key){
                case "pump"->"静止水源正上方 · 240 FE / 桶 · 每秒 1 桶";
                case "tank"->"容量 64 桶 · 支持便携液罐和水桶";
                case "depot"->"同维度货运 · 用航线芯片先记收货站";
                case "splitter"->"前 / 右 / 左轮流出货，跳过堵塞出口";
                case "merger"->"从背后和两侧收货，向前合流";
                case "sorter"->"样品右击设过滤 · 匹配品右转，其余直行";
                case "meter"->"拿样品堆右击，背面集齐整批后放行";
                case "manifold"->"背面进液，前 / 左 / 右均分";
                case "pipe"->"从背面抽液，箭头朝向下游";
                default->"每 "+block.speed+" 刻最多 "+block.batch+" 件 · "+(1200*block.batch/block.speed)+" 件/分";
            };
            details=switch(key){
                case "depot"->"两站都要加载，发货收取 800 FE 加每件 40 FE。";
                case "tank","pipe","manifold"->"拆前回收液体。管线扳手右击设出液面。";
                case "meter","sorter"->"双手清空后潜行右击重设，红石信号暂停。";
                default->"管线扳手点选输出面，潜行右击反向。";
            };
        }else hint=switch(key){
            case "wrench"->"§b点管带表面设定出口，潜行右击反向。";
            case "dispatch_chip"->"§b先点收货站，再点发货站。潜行右击重写。";
            case "process_card"->"§b右击记录固定工艺，再点同种机器复制。";
            case "drive_module"->"§e加工速度 ×2 · 瞬时功耗 ×3";
            case "efficiency_module"->"§b加工速度不变 · 省电 40%";
            case "ark"->"§b按 H 查看发射坪，手持方舟右击充满电的控制座。";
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
