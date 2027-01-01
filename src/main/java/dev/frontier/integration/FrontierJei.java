package dev.frontier.integration;

import java.util.*;
import com.mojang.blaze3d.platform.InputConstants;
import dev.frontier.industry.*;
import dev.frontier.dispatch.*;
import dev.frontier.integration.JeiTeamView.View;
import dev.frontier.research.ResearchClient;
import dev.frontier.research.ResearchRules;
import dev.frontier.research.ResearchRules.Node;
import dev.frontier.research.ResearchRules.Sample;
import dev.frontier.tech.Technology;
import dev.frontier.vault.VaultClient;
import dev.frontier.vault.VaultCraftScreen;
import net.neoforged.neoforge.fluids.FluidStack;
import mezz.jei.api.*;
import mezz.jei.api.gui.builder.*;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.gui.inputs.*;
import mezz.jei.api.gui.widgets.IRecipeExtrasBuilder;
import mezz.jei.api.recipe.*;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.registration.*;
import mezz.jei.api.runtime.IRecipesGui;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;

@JeiPlugin
public class FrontierJei implements IModPlugin {
    private final Map<String,RecipeType<Catalog.Process>> types=new LinkedHashMap<>();
    private static final RecipeType<Charter> DELIVERY=new RecipeType<>(Industry.id("dispatch"),Charter.class);
    private static final RecipeType<Sample> SAMPLE=new RecipeType<>(Industry.id("sample"),Sample.class);
    private static final RecipeType<Node> STUDY=new RecipeType<>(Industry.id("study"),Node.class);
    private static final RecipeType<Device> DEVICES=new RecipeType<>(Industry.id("operation"),Device.class);
    public FrontierJei(){
        for(String name:Catalog.DATA.machines.keySet())types.put(name,new RecipeType<>(Industry.id(name),Catalog.Process.class));
    }
    @Override public ResourceLocation getPluginUid(){return Industry.id("processing");}
    @Override public void registerCategories(IRecipeCategoryRegistration r){
        var gui=r.getJeiHelpers().getGuiHelper();
        r.addRecipeCategories(new SampleCard(gui.createDrawableItemStack(new ItemStack(Industry.item("trial_chuck")))),
            new StudyCard(gui.createDrawableItemStack(new ItemStack(Industry.item("trial_bench")))),
            new DeviceCard(gui.createDrawableItemStack(new ItemStack(Industry.item("haul_head")))));
        r.addRecipeCategories(new ContractCard(r.getJeiHelpers().getGuiHelper().createDrawableItemStack(new ItemStack(Dispatch.BOARD.get()))));
        types.forEach((key,type)->r.addRecipeCategories(new ProcessCard(key,type,
            r.getJeiHelpers().getGuiHelper().createDrawableItemStack(new ItemStack(Industry.item(key))))));
    }
    @Override public void registerRecipeCatalysts(IRecipeCatalystRegistration r){
        types.forEach((key,type)->r.addRecipeCatalysts(type,Industry.item(key)));
        r.addRecipeCatalysts(DELIVERY,Dispatch.BOARD.get().asItem());
        for(var type:List.of(SAMPLE,STUDY,DEVICES))r.addRecipeCatalysts(type,Industry.item("trial_bench"));
    }
    @Override public void registerGuiHandlers(IGuiHandlerRegistration registration){
        VaultCraftJei.registerGui(registration);
    }
    @Override public void onRuntimeAvailable(mezz.jei.api.runtime.IJeiRuntime runtime){
        PlannerScreen.lookupKey=(key,scan)->{
            var pressed=InputConstants.getKey(key,scan);
            var keys=runtime.getKeyMappings();
            if(keys.getShowUses().isActiveAndMatches(pressed))return Boolean.TRUE;
            if(keys.getShowRecipe().isActiveAndMatches(pressed))return Boolean.FALSE;
            return null;
        };
        PlannerScreen.lookup=(value,uses)->{
            var helper=runtime.getJeiHelpers().getFocusFactory();
            var role=uses?RecipeIngredientRole.INPUT:RecipeIngredientRole.OUTPUT;
            if(value instanceof ItemStack item){
                var type=mezz.jei.api.constants.VanillaTypes.ITEM_STACK;
                var focus=helper.createFocus(role,type,item);
                if(uses)runtime.getRecipesGui().show(List.of(focus,helper.createFocus(RecipeIngredientRole.CATALYST,type,item)));
                else runtime.getRecipesGui().show(focus);
            }else if(value instanceof FluidStack fluid)
                runtime.getRecipesGui().show(helper.createFocus(role,mezz.jei.api.neoforge.NeoForgeTypes.FLUID_STACK,fluid));
        };
        DispatchScreen.recipes=value->PlannerScreen.lookup.accept(value,false);
        IndustryClient.recipeBook=key->{
            var type=types.get(key);
            if(type!=null)runtime.getRecipesGui().showTypes(List.of(type));
        };
    }
    @Override public void onRuntimeUnavailable(){
        JeiTeamView.reset();
        IndustryClient.recipeBook=null;DispatchScreen.recipes=null;
        PlannerScreen.lookup=null;PlannerScreen.lookupKey=null;
    }
    @Override public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration){
        registration.addRecipeTransferHandler(new VaultCraftJei(registration.getTransferHelper()),
            mezz.jei.api.constants.RecipeTypes.CRAFTING);
        types.forEach((machine,type)->registration.addRecipeTransferHandler(
            new Load(machine,type,registration.getTransferHelper()),type));
    }
    /** The client sends an index, never ingredients, prices or a stack. The menu rechecks everything. */
    private record Load(String key,RecipeType<Catalog.Process> category,mezz.jei.api.recipe.transfer.IRecipeTransferHandlerHelper helper)
            implements mezz.jei.api.recipe.transfer.IRecipeTransferHandler<PanelMenu,Catalog.Process>{
        @Override public Class<? extends PanelMenu> getContainerClass(){return PanelMenu.class;}
        @Override public Optional<net.minecraft.world.inventory.MenuType<PanelMenu>> getMenuType(){return Optional.of(Industry.PANEL.get());}
        @Override public RecipeType<Catalog.Process> getRecipeType(){return category;}
        @Override public mezz.jei.api.recipe.transfer.IRecipeTransferError transferRecipe(PanelMenu menu,Catalog.Process recipe,
                IRecipeSlotsView slots,net.minecraft.world.entity.player.Player player,boolean max,boolean execute){
            if(!menu.key.equals(key)||!key.equals(recipe.machine))return helper.createInternalError();
            int index=Catalog.list(key).indexOf(recipe);
            if(index<0)return helper.createInternalError();
            var gameMode=Minecraft.getInstance().gameMode;
            if(gameMode==null)return helper.createInternalError();
            if(execute)gameMode.handleInventoryButtonClick(menu.containerId,200+index*2+(max?1:0));
            return null;
        }
    }
    @Override public void registerRecipes(IRecipeRegistration r){
        types.forEach((key,type)->r.addRecipes(type,Catalog.list(key)));
        r.addRecipes(DELIVERY,Charter.ALL);
        r.addRecipes(SAMPLE,List.copyOf(ResearchRules.SAMPLES.values()));
        r.addRecipes(STUDY,ResearchRules.ALL);
        r.addRecipes(DEVICES,devices());
        info(r,"trial_bench","在主世界选项目，核对来源后提交。只收缺的材料，交给团队后不能取回。M0 用 2 根导线和 1 圆石自动压印。交完第一批货后，D01 要 50 粗铁。试验台会自动制样和检测，缺电时从背面供电。");
        info(r,"trial_chuck","做机械类（M）及更高级的样品要装夹座。做样品不会消耗它，试验台空闲时可以取回。");
        info(r,"trial_head","做精密、高能和星际类样品，还要装光读头。");
        info(r,"greenhouse","完成 D03 后，放入 1 株种苗，接水、接电并送入矿物肥料。每批用 1 份肥料和 1 桶水，种苗不消耗。换品种时取走旧种苗，下批生效。");
        info(r,"fertilizer","堆肥桶装满植物，等熟透后取出骨粉。用 2 硫磺和 1 骨粉可合成 2 份。量大时可用反应釜加工矿渣、小麦种子和硫磺。");
        info(r,"line_tap","端子贴着机器电口放。用架线盘依次点两端，接通就能供电。同队领地内外都可连接，M2 可增加远端运行名额。");
        info(r,"wire_spool","用来架电线（原名架线钳）。依次点两端，每接好一跨用 1 根导线。剪线时先点一端，再潜行点另一端。退回的导线会还给当初出线的玩家或仓库。");
        info(r,"surveyor","铺设辅助工具：副手拿建筑材料，右击铺设，潜行右击换形状。预览和选起点不扣材料。");
        info(r,"upload_port","D01 开放个人仓，再完成 M1 可用团队公仓。两种仓都不限容量。D03 后可放余料上传口，背面进货，顶部供电，每件 20 FE。完成 A1 后，有科研权限的队员可选公仓为试验台补料。");
        info(r,"power_bay","完成 D11 后，在复材织造机上固定做配电舱段。D15 只收做好的 5 个舱段，它们合计要用 30 个承力框架和 25 根绕组母排。900 张铁板是做框架用掉的量，不用另交。");
        info(r,"load_frame","完成 D08 后，在机电装配台上固定做它。D09、D11、D13 交货和配电舱段都要用。");
        info(r,"wound_bus","完成 D09 后，在机电装配台上固定做它。D10、D12、D13 交货和配电舱段都要用。");
        info(r,"haul_head","先做 M4，再研究 M5。站内每节车厢需要 12 格直梁，两站停车点至少相距 48 格。两端的工业单箱和传送带要登记，母站外侧贴受电端子并接线。在母站先挂车厢、设好货单，再检查线路并登记，充好电后试车。");
        info(r,"haul_bay","每节车厢放一个，第一节的位置在列车站首后 6 格。机械臂朝向轨道中心，货物从背面接入。完成 A2 后加阀门可改成液体口，完成 C2 后装隔离电匣可改成电力口。完成 P3 最多挂 6 节。");
        info(r,"dispatch_board","选一份合同并确认后，它会一轮轮自动收货。需要什么就接什么：两路传送带、输液管和供电端子。每轮 30 秒，超时还能继续补。通红石信号会暂停收货和计时。");
        info(r,"wrench","右击传送带或输液管的某个面，它就朝那个面输出；潜行右击反向。传送带从背面抽物品，输液管从背面抽液体。");
        info(r,"sorter","拿着要挑出的物品右击它，设为筛选物品。面向出货方向时，这种物品从右边出去，其他物品直走。潜行空手右击清除。");
        info(r,"depot","拿航线芯片先右击收货站，再右击同一维度的发货站。只需给发货站供电。两个站都要在游戏运行范围内，也可以在地图上强制加载少量区块。");
        info(r,"process_card","先在机器面板固定工艺，拿卡右击这台机器记下设置，再右击同类机器就能套用。潜行右击可改记新的设置。");
        info(r,"sensor","在工厂里右击，查看周围 48 格内你有权限的设备。点页签按状态分类，悬停看处理建议，点某台设备会指路 60 秒。潜行右击传送带、管道、泵或货运站可看流量记录。");
        info(r,"fluid_canister","能装 8 桶液体。右击机器抽出它做好的液体，潜行右击把液体灌进进液槽。也可以在机器面板里拿起液罐，左击任意液槽收回液体。");
        info(r,"meter","拿一组物品右击它，按这组的数量设定每批个数。只从背面进料，攒够一批才放出去。潜行空手右击清除设定，并取回剩下的物品。");
        info(r,"manifold","只从背面进液体，把每批平均分给正前、左、右三个出口；堵住的出口自动跳过。");
        info(r,"pump","紧贴着水源放在正上方，接电后每秒抽一桶水。输液管的箭头要顺着水流指向机器。");
        info(r,"crude_oil","把勘探仪切到油砂模式，找到地表油砂矿层，在上面放地脉钻机并接电。油砂加水放进热解反应釜，就能得到重质原油。");
        info(r,"bauxite","铝土矿在地表，要用自动钻机开采。先在热解反应釜里用水洗矿，再放进电热窑消耗石墨炼成铝。");
        info(r,"prism_shard","在主世界用勘探仪找到星辉矿点，把涡轮钻机放在正上方，稳定供电后自动开采。");
        info(r,"sky_chart","首次发射后用来建天穹工程。右击地面预览实际占地（69×69、高 57 格），固定预览后可以绕一圈检查。金色那面是北港。潜行右击取消。");
        info(r,"sky_console","先用勘察图选好位置。拿首航飞行记录右击中控台登记，再空手打开确认开工。每个港先交对应的联运纪念章，再接入西侧三路物品和东侧的液体口、电力口。按 J 查看全部用料。");
        info(r,"sky_spire","八座塔全部建成后，从天穹中控台的「回执」页领取。每位队员各领一份。");
        info(r,"sky_orbit","八段高架轨道闭合后，在天穹中控台的「回执」页领取。");
        info(r,"sky_crown","冠冕合拢后在天穹中控台领取。八个港各备好一轮物资，就能启动联合试运行。");
        info(r,"sky_medal","完成全部 24 次联合试运行后，在天穹中控台领取。途中断供只影响准点次数，送上去的集光帆不会掉下来。");
        info(r,"sky_receiver","联合试运行完成后，在天穹中控台领取已登记的受电器。每个工程有 8 台，每台输出 2,048 FE/t。南口和底部两个口共用这个功率，用电端不需要让母厂保持加载。");
        info(r,"sulfur","用勘探仪找硫磺矿点，拿铁镐或更好的工具右击采样，之后可以用地脉钻机开采。");
    }
    private void info(IRecipeRegistration r,String name,String tip){r.addItemStackInfo(new ItemStack(Industry.item(name)),Component.literal(tip));}
    @Override public void registerIngredientAliases(IIngredientAliasRegistration r) {
        GuideSearch.ALIASES.forEach((id,terms)->{
            var key=ResourceLocation.parse(id);
            if(ProductionPlan.FLUIDS.contains(id))BuiltInRegistries.FLUID.getOptional(key).ifPresent(f->r.addAliases(f,terms));
            else BuiltInRegistries.ITEM.getOptional(key).filter(i->i!=Items.AIR).ifPresent(i->r.addAliases(i,terms));
        });
    }
    private static ItemStack stack(String id,int count){
        return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(id)),count);
    }
    /** Read-only actions. JEI may probe an input twice, once with isSimulate(). */
    private record Link(ScreenRectangle area,Runnable action) implements IJeiInputHandler {
        public ScreenRectangle getArea(){return area;}
        @Override public boolean handleInput(double x,double y,IJeiUserInput input){
            var key=input.getKey();
            if(key.getType()!=InputConstants.Type.MOUSE||key.getValue()!=0)return false;
            if(!input.isSimulate())action.run();
            return true;
        }
    }
    private static void jump(IRecipeExtrasBuilder b,int x,int y,int width,String code,boolean vault){
        b.addTooltipArea(x,y,width,14).setTooltip(Component.literal(vault?"打开材料仓（从合成终端进来的话，会回到终端）":"查看本队科研 "+code+" （交货请到试验台）"));
        b.addInputHandler(new Link(new ScreenRectangle(x,y,width,14),()->{
            var mc=Minecraft.getInstance();
            if(mc.player==null||mc.level==null||mc.getConnection()==null)return;
            if(!vault)ResearchClient.open(code);
            else if(mc.screen instanceof IRecipesGui gui&&gui.getParentScreen().orElse(null) instanceof VaultCraftScreen terminal
                    &&terminal.getMenu()==mc.player.containerMenu)mc.screen.onClose();
            else VaultClient.open();
        }));
    }
    private static void actions(IRecipeExtrasBuilder b,int y,String code,boolean vault){
        jump(b,0,y,76,code,vault);
        b.addTooltipArea(78,y,78,14).setTooltip(Component.literal("打开备料清单（不会动你的物品）"));
        b.addInputHandler(new Link(new ScreenRectangle(78,y,78,14),()->{
            var mc=Minecraft.getInstance();
            mc.setScreen(PlannerScreen.forResearch(mc.screen,code));
        }));
    }
    private static void buttons(GuiGraphics g,int y,String code,boolean vault){
        var font=Minecraft.getInstance().font;
        g.fill(0,y,76,y+14,0xff205963);g.fill(78,y,156,y+14,0xff183542);
        g.drawCenteredString(font,vault?"材料仓":"科研 "+code,38,y+3,0xff8ffbe2);
        g.drawCenteredString(font,"备料清单",117,y+3,0xffffc487);
    }
    private static final int INK=0xff17303c, PALE=0xffe2eff2, JADE=0xff80ecd2, MUTED=0xffadc1c7, GOLD=0xffffba71;
    private static String tr(String name,Object... args){return I18n.get("frontier.jei.team."+name,args);}
    private static void line(GuiGraphics g,String text,int x,int y,int width,int color){
        var f=Minecraft.getInstance().font;
        g.drawString(f,f.plainSubstrByWidth(text,width),x,y,color,false);
    }
    private static void compare(IRecipeExtrasBuilder b,int y){
        b.addTooltipArea(98,y,58,14).setTooltip(Component.translatable("frontier.jei.team.hint"));
        b.addInputHandler(new Link(new ScreenRectangle(98,y,58,14),JeiTeamView::toggle));
    }
    private static void compare(GuiGraphics g,int y,double mx,double my,View v,String status,boolean locked){
        boolean hover=mx>=98&&mx<156&&my>=y&&my<y+14;
        g.fill(0,y,96,y+14,INK);
        line(g,v.selected()&&!v.ready()?tr("waiting"):status,3,y+3,90,locked?MUTED:v.ready()?JADE:PALE);
        g.fill(98,y,156,y+14,hover?0xff397b81:v.selected()?0xff684622:0xff205963);
        g.drawCenteredString(Minecraft.getInstance().font,tr(v.selected()?"reset":"show"),127,y+3,v.selected()?GOLD:JADE);
    }
    private static void tip(ITooltipBuilder tooltip,String key,Object... args){
        tooltip.add(Component.translatable("frontier.jei.team."+key,args));
    }
    private static String firstUse(Sample s){
        return ResearchRules.ALL.stream().filter(n->n.samples().containsKey(s.code()))
            .findFirst().map(Node::code).orElse("");
    }
    private record SampleCard(IDrawable icon) implements IRecipeCategory<Sample>{
        private static final int TOGGLE=84, LINKS=TOGGLE+16;
        public RecipeType<Sample> getRecipeType(){return SAMPLE;}
        public Component getTitle(){return Component.translatable("guide.frontier.jei.sample");}
        public IDrawable getIcon(){return icon;}
        public int getWidth(){return 156;}
        public int getHeight(){return LINKS+14;}
        @Override public ResourceLocation getRegistryName(Sample s){return ResourceLocation.parse(s.recipe());}
        @Override public void setRecipe(IRecipeLayoutBuilder b,Sample s,IFocusGroup focus){
            for(int i=0;i<2;i++)b.addInputSlot(3+i*20,3).setStandardSlotBackground().addItemStack(stack(s.item(i),s.units(i)));
            if(s.chuck())tool(b,53,"trial_chuck");
            if(s.head())tool(b,73,"trial_head");
            b.addOutputSlot(136,3).setStandardSlotBackground().addItemStack(stack(s.id(),1))
                .addRichTooltipCallback((slot,t)->t.add(Component.literal("§6试验台里的样品，检测后算进本队进度")));
        }
        private static void tool(IRecipeLayoutBuilder b,int x,String id){
            b.addSlot(RecipeIngredientRole.CATALYST,x,3).setStandardSlotBackground().addItemStack(new ItemStack(Industry.item(id)))
                .addRichTooltipCallback((slot,t)->t.add(Component.literal("§b装在试验台上用，不会消耗")));
        }
        @Override public void draw(Sample s,IRecipeSlotsView slots,GuiGraphics g,double mx,double my){
            var f=Minecraft.getInstance().font;
            g.drawString(f,"→",112,7,0xff194547,false);
            g.fill(0,23,156,82,INK);
            g.drawString(f,s.code()+" · "+s.name(),4,26,0xff80ecd2,false);
            g.drawString(f,s.power()+" FE/t",153-f.width(s.power()+" FE/t"),26,0xffffba71,false);
            g.drawString(f,s.power()==0?"M0 自动压印 · 不用电":"制作 "+s.make()+" 刻 · 检测 "+s.read()+" 刻",4,37,0xffe2eff2,false);
            g.drawString(f,s.head()?"夹座和光读头，不消耗":s.chuck()?"需要双轴夹座，可重复用":"在试验台里做，不需要夹座和光读头",4,48,0xffb3d9ea,false);
            var v=JeiTeamView.current();
            var bench=JeiForecast.bench(s,v.grants());
            if(s.power()==0)line(g,tr("manual"),4,64,148,PALE);
            else if(!v.ready()){
                line(g,tr("parallelRule"),4,59,148,PALE);
                line(g,tr("fastRule"),4,70,148,PALE);
            }else{
                boolean many=bench.lanes()>1;
                line(g,many?tr("parallel",bench.lanes()-1,bench.lanes(),bench.parallelWatts()):tr("parallelLock"),
                        4,59,148,many?JADE:MUTED);
                line(g,bench.fast()?tr("fast",bench.fastMake(),bench.fastRead(),bench.fastWatts()):tr("fastLock"),
                        4,70,148,bench.fast()?JADE:MUTED);
            }
            compare(g,TOGGLE,mx,my,v,tr(v.ready()?"team":"base"),false);
            buttons(g,LINKS,firstUse(s),false);
        }
        @Override public void getTooltip(ITooltipBuilder t,Sample s,IRecipeSlotsView slots,double x,double y){
            if(y<23||y>=82||s.power()==0)return;
            var v=JeiTeamView.current();
            if(v.ready()){
                var bench=JeiForecast.bench(s,v.grants());
                if(bench.lanes()>1)tip(t,"parallel",bench.lanes()-1,bench.lanes(),bench.parallelWatts());
                else tip(t,"parallelLock");
                if(bench.fast())tip(t,"fast",bench.fastMake(),bench.fastRead(),bench.fastWatts());
                else tip(t,"fastLock");
            }
            tip(t,"benchRule");
            tip(t,"benchPower");
        }
        @Override public void createRecipeExtras(IRecipeExtrasBuilder b,Sample s,IFocusGroup focus){
            compare(b,TOGGLE);
            actions(b,LINKS,firstUse(s),false);
        }
    }
    private record StudyCard(IDrawable icon) implements IRecipeCategory<Node>{
        private static final int TOGGLE=94, LINKS=TOGGLE+16;
        public RecipeType<Node> getRecipeType(){return STUDY;}
        public Component getTitle(){return Component.translatable("guide.frontier.jei.study");}
        public IDrawable getIcon(){return icon;}
        public int getWidth(){return 156;}
        public int getHeight(){return LINKS+14;}
        @Override public ResourceLocation getRegistryName(Node n){return ResourceLocation.parse(n.id());}
        @Override public void setRecipe(IRecipeLayoutBuilder b,Node n,IFocusGroup focus){
            int i=0;
            for(var key:n.goods().keySet())entry(b,n,key,i++,false);
            i=0;
            for(var key:n.samples().keySet())entry(b,n,key,i++,true);
            if(!n.witness().isEmpty())b.addSlot(RecipeIngredientRole.CATALYST,136,15).setStandardSlotBackground()
                .addItemStack(stack(n.witness(),1)).addRichTooltipCallback((slot,t)->t.add(Component.literal("§6只需出示 · 不消耗")));
        }
        private static void entry(IRecipeLayoutBuilder b,Node n,String key,int index,boolean reading){
            // Display the price as text. Large deliveries and single-stack coupons
            // are never represented as illegal oversized item stacks.
            String id=reading?ResearchRules.SAMPLES.get(key).id():key;
            int cost=(reading?n.samples():n.goods()).get(key);
            b.addInputSlot(24+index*19,reading?44:15).setStandardSlotBackground().addItemStack(stack(id,1))
                .addRichTooltipCallback((slot,t)->{
                    t.add(Component.literal("§6"+(reading?"检测样品 "+cost+" 份 · "+n.owner(key).code():"交货 "+cost+" 件 · 可分批")));
                    var v=JeiTeamView.current();
                    if(v.ready()){
                        int done=JeiForecast.credited(n,key,reading,v.paid());
                        tip(t,reading?"readCount":"paidCount",done,cost-done);
                        if(reading)tip(t,"unreadNote");
                    }
                });
        }
        private static void amounts(GuiGraphics g,Node n,View v,boolean reading){
            var font=Minecraft.getInstance().font;
            int y=reading?62:33;
            var values=reading?n.samples():n.goods();
            int i=0;
            for(var e:values.entrySet()){
                int count=e.getValue()-JeiForecast.credited(n,e.getKey(),reading,v.paid());
                var s=Integer.toString(count);
                g.drawString(font,s,32+19*i++-font.width(s)/2,y,count==0?0xff206354:0xff163640,false);
            }
            if(values.isEmpty())g.drawString(font,"无",26,y-13,0xff425b61,false);
        }
        private static boolean lot(Node n){return n.code().equals("D01")||n.code().equals("M1");}
        private static String progress(Node n,View v){
            var p=JeiForecast.progress(n,v.paid());
            String a=p.goods()==0?"":tr("delivery",p.paid(),p.goods());
            String b=p.samples()==0?"":tr("reading",p.read(),p.samples());
            return (a+"  "+b).trim();
        }
        private static String reason(Node n,View v){
            if(v.grants().contains(n.code()))return tr("granted",n.code());
            var missing=n.requires().stream().filter(k->!v.grants().contains(k)).toList();
            if(!missing.isEmpty())return tr("requires",String.join("+",missing));
            if(lot(n))return tr("lot");
            if(!n.witness().isEmpty())return tr("witness");
            return tr("pending",n.code());
        }
        @Override public void draw(Node n,IRecipeSlotsView slots,GuiGraphics g,double mx,double my){
            var f=Minecraft.getInstance().font;
            g.drawString(f,n.code()+"  "+n.name(),2,2,0xff17303c,false);
            if(!n.witness().isEmpty())g.drawString(f,"出示",133,2,0xff7d4c18,false);
            var v=JeiTeamView.current();
            g.drawString(f,v.ready()?tr("owed"):"交货",2,19,0xff24434b,false);
            g.drawString(f,v.ready()?tr("unread"):"检测",2,48,0xff24434b,false);
            amounts(g,n,v,false);amounts(g,n,v,true);
            g.fill(0,71,156,93,0xff17303c);
            String prev=String.join(" + ",n.requires());
            if(lot(n))prev+=" + 第一批货";
            line(g,v.ready()?progress(n,v):prev.isEmpty()?"主世界试验台":"前置 "+prev,3,73,150,GOLD);
            g.drawString(f,f.plainSubstrByWidth(n.effect(),150),3,83,0xff9fe5dc,false);
            compare(g,TOGGLE,mx,my,v,v.ready()?reason(n,v):tr("order"),v.ready()&&!v.grants().contains(n.code()));
            buttons(g,LINKS,n.code(),false);
        }
        @Override public void createRecipeExtras(IRecipeExtrasBuilder b,Node n,IFocusGroup focus){
            compare(b,TOGGLE);
            actions(b,LINKS,n.code(),false);
        }
        @Override public void getTooltip(ITooltipBuilder t,Node n,IRecipeSlotsView slots,double x,double y){
            if(y<71||y>=TOGGLE+14||y>=TOGGLE&&x>=98)return;
            t.add(Component.literal(n.effect()));
            if(lot(n))t.add(Component.literal("D01 和 M1 解锁团队公仓，用公仓合成要有取出权限"));
            var v=JeiTeamView.current();
            if(v.ready()){
                t.add(Component.literal(progress(n,v)));
                t.add(Component.literal(reason(n,v)));
                if(!n.linked().isEmpty()&&!v.grants().contains(n.linked()))tip(t,"linked",n.linked());
                if(!n.samples().isEmpty())tip(t,"unreadNote");
            }
            if(!n.requires().isEmpty())tip(t,"requires",String.join("+",n.requires()));
            if(lot(n))tip(t,"lot");
            if(!n.witness().isEmpty())tip(t,"witness");
            if(!n.linked().isEmpty())t.add(Component.literal("与 "+n.linked()+" 共用样品进度，只需做一次。"));
            tip(t,"orderNote");
        }
    }
    private record Device(String item,String code,String note){}
    private static List<Device> devices(){
        var list=new ArrayList<Device>();
        for(String id:List.of("kiln","loom","greenhouse","turbo_drill","refinery","weaver","collider","fusion_core","uplink"))
            list.add(new Device(id,Technology.machineRequired(id),"可以先做出来放好，开机时才检查本队是否已解锁"));
        list.add(new Device("launch_pad","D15","要有方舟实物、发射坪和足够的电"));
        list.add(new Device("upload_port","D03","D01 解锁我的储备合成，M1 解锁公仓"));
        list.add(new Device("control_board","M4","要登记给本队托管，并检查供电和领地"));
        for(String id:List.of("haul_head","haul_beam","haul_bay","haul_motor","haul_dry"))
            list.add(new Device(id,"M5","先挂车厢、设货单，再检查线路、登记、发车"));
        list.add(new Device("haul_tank","A2","每节车厢只装一种液体，月台要另装阀门"));
        for(String id:List.of("haul_cell","haul_power"))list.add(new Device(id,"C2","每个电力口和每节电力车厢都要装隔离电匣"));
        list.add(new Device("haul_bay","P3","各车站直梁要加长，最多挂 6 节车厢"));
        list.add(new Device("turbo_drill","D11","D04 起能采钻石，D11 起能采星辉"));
        return list;
    }
    private record DeviceCard(IDrawable icon) implements IRecipeCategory<Device>{
        private static final int TOGGLE=43, LINKS=TOGGLE+16;
        public RecipeType<Device> getRecipeType(){return DEVICES;}
        public Component getTitle(){return Component.translatable("guide.frontier.jei.device");}
        public IDrawable getIcon(){return icon;}
        public int getWidth(){return 156;}
        public int getHeight(){return LINKS+14;}
        @Override public ResourceLocation getRegistryName(Device d){
            return Industry.id("operation/"+d.item+"/"+d.code.toLowerCase(Locale.ROOT));
        }
        @Override public void setRecipe(IRecipeLayoutBuilder b,Device d,IFocusGroup focus){
            b.addSlot(RecipeIngredientRole.CATALYST,3,3).setStandardSlotBackground().addItemStack(new ItemStack(Industry.item(d.item)));
        }
        @Override public void draw(Device d,IRecipeSlotsView slots,GuiGraphics g,double mx,double my){
            var f=Minecraft.getInstance().font;
            g.drawString(f,f.plainSubstrByWidth(Industry.item(d.item).getDescription().getString(),129),24,1,0xff17303c,false);
            g.drawString(f,"需先做 "+d.code+" "+ResearchRules.NODES.get(d.code).name(),24,12,0xff79481d,false);
            g.fill(0,24,156,41,0xff17303c);
            g.drawString(f,f.plainSubstrByWidth(d.note,150),3,28,0xffe2eff2,false);
            var v=JeiTeamView.current();
            var code=Technology.machineRequired(d.item);
            String missing=(!code.isEmpty()&&!v.grants().contains(code))?code:!v.grants().contains(d.code)?d.code:"";
            String status=!v.ready()?tr("base"):missing.isEmpty()?tr("granted",d.code):tr("requires",missing);
            compare(g,TOGGLE,mx,my,v,status,v.ready()&&!missing.isEmpty());
            buttons(g,LINKS,d.code,d.item.equals("upload_port"));
        }
        @Override public void createRecipeExtras(IRecipeExtrasBuilder b,Device d,IFocusGroup focus){
            compare(b,TOGGLE);
            actions(b,LINKS,d.code,d.item.equals("upload_port"));
        }
        @Override public void getTooltip(ITooltipBuilder t,Device d,IRecipeSlotsView slots,double x,double y){
            if(y<24||y>=TOGGLE+14||y>=TOGGLE&&x>=98)return;
            var v=JeiTeamView.current();
            var machine=Technology.machineRequired(d.item);
            if(!machine.isEmpty()&&!machine.equals(d.code))
                tip(t,v.ready()&&v.grants().contains(machine)?"granted":"requires",machine);
            tip(t,v.ready()&&v.grants().contains(d.code)?"granted":"requires",d.code);
            t.add(Component.literal(d.note));
        }
    }
    private record ContractCard(IDrawable icon) implements IRecipeCategory<Charter>{
        @Override public RecipeType<Charter> getRecipeType(){return DELIVERY;}
        @Override public Component getTitle(){return Dispatch.BOARD.get().getName();}
        @Override public IDrawable getIcon(){return icon;}
        @Override public int getWidth(){return 158;}
        @Override public int getHeight(){return 73;}
        @Override public void setRecipe(IRecipeLayoutBuilder b,Charter job,IFocusGroup focus){
            b.addInputSlot(4,16).setStandardSlotBackground().addItemStack(new ItemStack(job.itemA(),job.quantityA()));
            b.addInputSlot(24,16).setStandardSlotBackground().addItemStack(new ItemStack(job.itemB(),job.quantityB()));
            if(job.mb()>0)b.addInputSlot(44,16).setStandardSlotBackground().setFluidRenderer(job.mb(),false,16,16).addFluidStack(job.medium(),job.mb());
            b.addOutputSlot(136,16).setStandardSlotBackground().addItemStack(new ItemStack(job.award()));
        }
        @Override public void draw(Charter job,IRecipeSlotsView slots,GuiGraphics g,double mx,double my){
            var font=Minecraft.getInstance().font;
            g.drawString(font,"每轮要交",3,2,0xff24434b,false);
            g.drawString(font,"全部完成奖励",118,2,0xff24434b,false);
            g.fill(65,17,123,31,0xff25535a);g.fill(123,20,126,29,0xff25535a);g.fill(126,22,129,27,0xff25535a);
            String rounds="共 "+job.rounds()+" 轮";
            g.drawString(font,rounds,94-font.width(rounds)/2,20,0xffddfff4,false);
            g.fill(0,38,158,73,0xff17303c);
            g.drawString(font,"每轮 30 秒，超时可补",4,41,0xff80ecd2,false);
            String power=job.energy()>0?job.energy()/Charter.PERIOD+" FE/t":"无需供电";
            String fluid=job.mb()>0?job.mb()+" mB":"无需液体";
            g.drawString(font,power,4,52,0xffffba71,false);
            g.drawString(font,fluid,154-font.width(fluid),52,0xff8bd2ff,false);
            g.drawString(font,"开工后从相邻设备自动收货",4,63,0xffe2eff2,false);
        }
    }
    private record ProcessCard(String name,RecipeType<Catalog.Process> type,IDrawable icon) implements IRecipeCategory<Catalog.Process> {
        private static final int TOGGLE=89, LINKS=TOGGLE+16;
        @Override public RecipeType<Catalog.Process> getRecipeType(){return type;}
        @Override public ResourceLocation getRegistryName(Catalog.Process r){
            return r.id==null||r.id.isBlank()?null:ResourceLocation.parse(r.id);
        }
        @Override public Component getTitle(){return Industry.item(name).getDescription();}
        @Override public IDrawable getIcon(){return icon;}
        @Override public int getWidth(){return 156;}
        @Override public int getHeight(){return LINKS+14;}
        private static String target(Catalog.Process r){
            String code=Technology.required(r);
            if(code.isEmpty())code=Technology.improvement(r);
            if(code.isEmpty())code=Technology.machineRequired(r.machine);
            if(code.isEmpty()&&!Technology.scale(r.machine).isEmpty())code=Technology.scale(r.machine)+"1";
            return code;
        }
        @Override public void createRecipeExtras(IRecipeExtrasBuilder b,Catalog.Process r,IFocusGroup focus){
            compare(b,TOGGLE);
            String code=target(r);
            if(ResearchRules.NODES.containsKey(code))actions(b,LINKS,code,false);
        }
        @Override public void setRecipe(IRecipeLayoutBuilder b,Catalog.Process job,IFocusGroup f){
            for(int i=0;i<job.inputs.length;i++){
                var part=job.inputs[i];
                int x=3+19*(i%3),y=3+19*(i/3);
                if(job.retains(part))b.addSlot(RecipeIngredientRole.CATALYST,x,y).setStandardSlotBackground()
                    .addItemStack(part.stack()).addRichTooltipCallback((slot,t)->t.add(Component.literal("§a留种 · 每台 1 株，可取回")));
                else b.addInputSlot(x,y).setStandardSlotBackground().addItemStack(part.stack());
            }
            for(int i=0;i<job.outputs.length;i++)b.addOutputSlot(115+19*i,3).setStandardSlotBackground().addItemStack(job.outputs[i].stack());
            if(job.consume.length>0)liquid(b.addInputSlot(62,13),job.consume[0]);
            if(job.produce.length>0)liquid(b.addOutputSlot(115,23),job.produce[0]);
        }
        private static void liquid(IRecipeSlotBuilder slot,Catalog.Amount q){
            slot.setStandardSlotBackground().setFluidRenderer(q.count,false,16,16).addFluidStack(q.fluid(),q.count);
        }
        private static void rate(GuiGraphics g,String label,int ticks,int watts,int y,int color){
            var f=Minecraft.getInstance().font;
            g.drawString(f,label,4,y,color,false);
            String t=tr("ticks",ticks);
            String w=watts+" FE/t";
            g.drawString(f,t,82-f.width(t),y,color,false);
            g.drawString(f,w,152-f.width(w),y,GOLD,false);
        }
        private static String gate(JeiForecast.Batch batch,boolean team){
            if(batch.missing().contains("version"))return tr("version");
            var codes=team?batch.missing():batch.gates();
            if(!codes.isEmpty()){
                String key=team?"locked":Technology.fixedOnly(batch.job())?"fixedNeeds":"requires";
                return tr(key,String.join("+",codes));
            }
            return tr(Technology.fixedOnly(batch.job())?"fixed":"open");
        }
        @Override public void draw(Catalog.Process r,IRecipeSlotsView slots,GuiGraphics g,double mx,double my){
            g.fill(83,18,106,21,0xff247467);g.fill(99,15,104,24,0xff247467);g.fill(104,17,108,22,0xff247467);
            g.fill(0,43,156,87,INK);
            var v=JeiTeamView.current();
            var b=JeiForecast.batch(r,v.grants());
            boolean preview=v.ready()&&b.allowed();
            var quote=b.rates(0);
            rate(g,tr("baseRate"),r.ticks,r.basePower(),45,PALE);
            if(preview)rate(g,tr("preview"),quote.duration(),quote.watts(),56,JADE);
            else line(g,gate(b,v.ready()),4,56,148,v.ready()?MUTED:JADE);
            String volume=r.consume.length==0?"":("进 "+r.consume[0].count+" mB ");
            volume+=r.produce.length==0?"":" 出 "+r.produce[0].count+" mB";
            if(name.equals("quench"))volume+=" · 下方要有熔岩源";
            if(name.equals("greenhouse"))volume+=" · 种苗不消耗";
            if(volume.isEmpty())volume=tr("energy",(long)quote.duration()*quote.watts());
            line(g,volume,4,67,148,PALE);
            if(!b.improvement().isEmpty()){
                boolean locked=v.ready()&&!b.improved();
                line(g,tr(locked?"needBoost":"boost",b.improvement()),4,78,73,locked?MUTED:JADE);
            }
            if(!b.family().isEmpty()){
                boolean locked=v.ready()&&b.tier()==0;
                var scale=b.family()+(!v.ready()?"1–3":Integer.toString(Math.max(1,b.tier())));
                line(g,tr(locked?"needScale":"scale",scale),80,78,73,locked?MUTED:JADE);
            }
            if(b.improvement().isEmpty()&&b.family().isEmpty())line(g,tr("plain"),4,78,148,PALE);
            compare(g,TOGGLE,mx,my,v,tr(!v.ready()?"base":preview?"preset":"unavailable"),v.ready()&&!preview);
            String code=target(r);
            if(ResearchRules.NODES.containsKey(code))buttons(g,LINKS,code,false);
            else line(g,gate(b,v.ready()),3,LINKS+3,150,0xff24434b);
        }
        @Override public void getTooltip(ITooltipBuilder t,Catalog.Process r,IRecipeSlotsView slots,double x,double y){
            if(y<43||y>=TOGGLE+14||y>=TOGGLE&&x>=98)return;
            var v=JeiTeamView.current();
            var b=JeiForecast.batch(r,v.grants());
            if(!b.gates().isEmpty())t.add(Component.literal(gate(b,false)));
            if(v.ready()&&!b.allowed())t.add(Component.literal(gate(b,true)));
            if(!b.improvement().isEmpty())tip(t,v.ready()&&!b.improved()?"needBoost":"boost",b.improvement());
            if(!b.family().isEmpty()){
                for(int i=1;i<=3;i++){
                    var key=b.family()+i;
                    tip(t,v.ready()&&!v.grants().contains(key)?"needScale":"scale",key);
                }
            }
            totals(t,"baseRate",Technology.rates(r,0,false,0));
            if(v.ready()&&b.allowed()){
                totals(t,"preview",b.rates(0));
                totals(t,"overdrive",b.rates(1));
                totals(t,"efficiency",b.rates(2));
            }
            tip(t,"settings");
            if(!b.improvement().isEmpty()||!b.family().isEmpty())tip(t,"restriction");
        }
        private static void totals(ITooltipBuilder t,String label,Technology.Rates rates){
            tip(t,"rates",tr(label),rates.duration(),rates.watts(),(long)rates.duration()*rates.watts());
        }
    }
}
