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
        info(r,"trial_bench","在主世界使用。首批 6 根导线先验任务，留下 4 根做线圈。2 根配 1 圆石手压 M0。首车后 D01 交 50 粗铁。科研页只读，交付请到本队试验台。");
        info(r,"trial_chuck","机械及以上试样需要夹座。空闲时可取回，制样不消耗。");
        info(r,"trial_head","精密、高能和星际试样还需安装光读头。");
        info(r,"wire_spool","原架线钳。依次点两端，每成功接一跨消耗 1 根导线。先点一端，再潜行点另一端剪线。已付线退回原付款人或原仓。");
        info(r,"surveyor","施工放样。副手放建材，右击铺设，潜行右击换形。投影和选起点不扣料。");
        info(r,"upload_port","D01 开我的储备和 3×3 合成。点 JEI 的 + 填一份，按住 Shift 点 + 尽量多填，手动取成品。D01 和 M1 开团队公仓，合成需取包权限。D03 可装余料上传口，背面接带、顶部供电。选定一种物料和上限，每件 20 FE。公仓自动交科研另需 A1 和指定限额。");
        info(r,"power_bay","D11 后在复材织造机固定工艺。D15 只收 5 件成品，合用 30 个承力框架和 25 根绕组母排。900 张铁板是框架线的用量，无须另交。");
        info(r,"load_frame","D08 后在机电装配台固定工艺。用于 D09、D11、D13 直交及配电舱段。");
        info(r,"wound_bus","D09 后在机电装配台固定工艺。用于 D10、D12、D13 直交及配电舱段。");
        info(r,"haul_head","M4 后研究 M5。一厢站段为 12 格直梁，两站停车点至少相距 48 格。两端登记工业单箱和带，母站外侧接已登记启用的 M2 受电端子。在母站先挂车、配货，再验线登记，充电后试车。");
        info(r,"haul_bay","每厢一座，第一厢在站首后 6 格。臂朝轨心，背面接货。A2 后加阀门改液口，C2 后装隔离电匣改电口。P3 可扩至六厢。");
        info(r,"dispatch_board","选择合同，确认后逐轮自动收货。用两路传送带、输液管和供电端子按需接入。每轮 30 秒，超时可补。红石信号会暂停收货和计时。");
        info(r,"wrench","右击管线的一个面，物流会向该面输出。潜行右击可反向。传送带从背面抽货，输液管从背面抽液。");
        info(r,"sorter","拿要筛选的物品右击设定样本。面朝输出方向时，匹配品从右边分出，其余物品直行。潜行空手右击清除。");
        info(r,"depot","拿航线芯片右击收货站，再右击同维度的发货站。只给发货站供电。两端须在模拟范围内，可在地图中适量强加载。");
        info(r,"process_card","在控制面板固定工艺后，拿卡右击记录，再右击相同机器批量设定。潜行右击可重写。");
        info(r,"sensor","在工厂内右击，巡检身边 48 格有权限的设备。切换状态页签，悬停查看处理建议，单击设备导航 60 秒。潜行右击管线、泵或货运站查看流量记录。");
        info(r,"fluid_canister","可装 8 桶。右击机器抽取出液，潜行右击向进液槽灌入。在机器面板拿起液罐，左击任一液槽回收。");
        info(r,"meter","拿样品堆右击，设定每批数量。只从背面进料，收够才放行。空手潜行右击可清除并取回余料。");
        info(r,"manifold","只从背后进液，将每一批均分到正前、左、右三个畅通出口，堵住的支路自动跳过。");
        info(r,"pump","紧贴水源正上方建造，接电后每秒提供一桶水。输液管箭头应顺着水流指向机器。");
        info(r,"crude_oil","勘探仪切换至油砂，找到地表矿层。放置地脉钻机并接电。油砂和水在热解反应釜内得到重质原油。");
        info(r,"bauxite","地表铝土矿需要自动钻机。热解反应釜以水洗矿后，电热窑消耗石墨制铝。");
        info(r,"prism_shard","在主世界探测星辉矿点，将涡轮钻机置于其正上方。稳定供电后可自动采集。");
        info(r,"sky_chart","用于首航后的天穹工程。右击地面勘察 69 × 69、高 57 格的实际占位，钉住投影后可绕场走查。北港标金色，潜行右击解除。");
        info(r,"sky_console","用勘察图选址。持真实飞行记录右击登记，再空手打开确认施工。每港先交对应的联运凭证，再接入西侧三路固体和东侧的液口、电口。按 J 计算完整用料。");
        info(r,"sky_spire","八座塔全部建成后，从天穹中控台的「回执」页领取。每位队员各领一份。");
        info(r,"sky_orbit","八段高架轨道闭合后，在天穹中控台的「回执」页领取。");
        info(r,"sky_crown","冠冕合拢后在天穹中控台领取。八港各准备一轮物资，就可以启动联试。");
        info(r,"sky_medal","完成全部 24 次联试，在天穹中控台领取。断供只影响准点轮数，集光帆不会掉回地面。");
        info(r,"sky_receiver","完成联试后，从天穹中控台领取已登记的受电器。每个项目有 8 台，每台输出 2,048 FE/t。南口与底部共享功率，远端不需要母厂加载。");
        info(r,"sulfur","勘探仪寻找硫磺矿点。持铁镐或更好的工具右击采样，之后可接入地脉钻机。");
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
        b.addTooltipArea(x,y,width,14).setTooltip(Component.literal(vault?"打开材料仓 · 从合成终端进入时返回终端":"查看本队科研 "+code+" · 交货请到试验台"));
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
        b.addTooltipArea(78,y,78,14).setTooltip(Component.literal("打开整单备料 · 不移动物品"));
        b.addInputHandler(new Link(new ScreenRectangle(78,y,78,14),()->{
            var mc=Minecraft.getInstance();
            mc.setScreen(PlannerScreen.forResearch(mc.screen,code));
        }));
    }
    private static void buttons(GuiGraphics g,int y,String code,boolean vault){
        var font=Minecraft.getInstance().font;
        g.fill(0,y,76,y+14,0xff205963);g.fill(78,y,156,y+14,0xff183542);
        g.drawCenteredString(font,vault?"材料仓":"科研 "+code,38,y+3,0xff8ffbe2);
        g.drawCenteredString(font,"整单备料",117,y+3,0xffffc487);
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
                .addRichTooltipCallback((slot,t)->t.add(Component.literal("§6台内试样 · 读数后计入本队")));
        }
        private static void tool(IRecipeLayoutBuilder b,int x,String id){
            b.addSlot(RecipeIngredientRole.CATALYST,x,3).setStandardSlotBackground().addItemStack(new ItemStack(Industry.item(id)))
                .addRichTooltipCallback((slot,t)->t.add(Component.literal("§b夹具 · 不消耗")));
        }
        @Override public void draw(Sample s,IRecipeSlotsView slots,GuiGraphics g,double mx,double my){
            var f=Minecraft.getInstance().font;
            g.drawString(f,"→",112,7,0xff194547,false);
            g.fill(0,23,156,82,INK);
            g.drawString(f,s.code()+" · "+s.name(),4,26,0xff80ecd2,false);
            g.drawString(f,s.power()+" FE/t",153-f.width(s.power()+" FE/t"),26,0xffffba71,false);
            g.drawString(f,s.power()==0?"M0 手压即读 · 零电":"制样 "+s.make()+" 刻 · 读 "+s.read()+" 刻",4,37,0xffe2eff2,false);
            g.drawString(f,s.head()?"夹座 + 光读头 · 不消耗":s.chuck()?"需双轴夹座 · 可复用":"台内制读 · 无需夹具",4,48,0xffb3d9ea,false);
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
                .addItemStack(stack(n.witness(),1)).addRichTooltipCallback((slot,t)->t.add(Component.literal("§6只作见证 · 不消耗")));
        }
        private static void entry(IRecipeLayoutBuilder b,Node n,String key,int index,boolean reading){
            // Display the price as text. Large deliveries and single-stack coupons
            // are never represented as illegal oversized item stacks.
            String id=reading?ResearchRules.SAMPLES.get(key).id():key;
            int cost=(reading?n.samples():n.goods()).get(key);
            b.addInputSlot(24+index*19,reading?44:15).setStandardSlotBackground().addItemStack(stack(id,1))
                .addRichTooltipCallback((slot,t)->{
                    t.add(Component.literal("§6"+(reading?"制读 "+cost+" 份 · "+n.owner(key).code():"直交 "+cost+" 件 · 可分批")));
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
        private static String effect(Node n){
            return n.code().equals("D01")?n.effect()+" · 个人仓 3×3 合成":n.effect();
        }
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
            if(!n.witness().isEmpty())g.drawString(f,"见证",133,2,0xff7d4c18,false);
            var v=JeiTeamView.current();
            g.drawString(f,v.ready()?tr("owed"):"直交",2,19,0xff24434b,false);
            g.drawString(f,v.ready()?tr("unread"):"读数",2,48,0xff24434b,false);
            amounts(g,n,v,false);amounts(g,n,v,true);
            g.fill(0,71,156,93,0xff17303c);
            String prev=String.join(" + ",n.requires());
            if(lot(n))prev+=" + 首车";
            line(g,v.ready()?progress(n,v):prev.isEmpty()?"主世界试验台":"前置 "+prev,3,73,150,GOLD);
            g.drawString(f,f.plainSubstrByWidth(effect(n),150),3,83,0xff9fe5dc,false);
            compare(g,TOGGLE,mx,my,v,v.ready()?reason(n,v):tr("order"),v.ready()&&!v.grants().contains(n.code()));
            buttons(g,LINKS,n.code(),false);
        }
        @Override public void createRecipeExtras(IRecipeExtrasBuilder b,Node n,IFocusGroup focus){
            compare(b,TOGGLE);
            actions(b,LINKS,n.code(),false);
        }
        @Override public void getTooltip(ITooltipBuilder t,Node n,IRecipeSlotsView slots,double x,double y){
            if(y<71||y>=TOGGLE+14||y>=TOGGLE&&x>=98)return;
            t.add(Component.literal(effect(n)));
            if(lot(n))t.add(Component.literal("D01 和 M1 开团队公仓，合成需取包权限"));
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
            if(!n.linked().isEmpty())t.add(Component.literal("与 "+n.linked()+" 共享对应进度，仅支付一次。"));
            tip(t,"orderNote");
        }
    }
    private record Device(String item,String code,String note){}
    private static List<Device> devices(){
        var list=new ArrayList<Device>();
        for(String id:List.of("kiln","loom","turbo_drill","refinery","weaver","collider","fusion_core","uplink"))
            list.add(new Device(id,Technology.machineRequired(id),"可预制和放置，投产时查本队许可"));
        list.add(new Device("launch_pad","D15","需实船、发射坪及足额电力"));
        list.add(new Device("upload_port","D03","D01 开个人仓合成，M1 开公仓"));
        list.add(new Device("line_tap","M2","登记塔链，保留真实接线与限额"));
        list.add(new Device("control_board","M4","登记本队分厂，核查供电与领地"));
        for(String id:List.of("haul_head","haul_beam","haul_bay","haul_motor","haul_dry"))
            list.add(new Device(id,"M5","挂车、配货后验线、登记并开行"));
        list.add(new Device("haul_tank","A2","每厢单一流体，月台另装阀门"));
        for(String id:List.of("haul_cell","haul_power"))list.add(new Device(id,"C2","每处电口与每节电厢各需电匣"));
        list.add(new Device("haul_bay","P3","加长各站直段，最多挂六厢"));
        list.add(new Device("turbo_drill","D11","D04 可采钻石，D11 再开星辉"));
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
            g.drawString(f,"需 "+d.code+" "+ResearchRules.NODES.get(d.code).name(),24,12,0xff79481d,false);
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
            g.drawString(font,"每轮交付",3,2,0xff24434b,false);
            g.drawString(font,"整单奖励",118,2,0xff24434b,false);
            g.fill(65,17,123,31,0xff25535a);g.fill(123,20,126,29,0xff25535a);g.fill(126,22,129,27,0xff25535a);
            String rounds="共 "+job.rounds()+" 轮";
            g.drawString(font,rounds,94-font.width(rounds)/2,20,0xffddfff4,false);
            g.fill(0,38,158,73,0xff17303c);
            g.drawString(font,"每轮 30 秒 · 允许补交",4,41,0xff80ecd2,false);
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
            for(int i=0;i<job.inputs.length;i++)b.addInputSlot(3+19*(i%3),3+19*(i/3)).setStandardSlotBackground().addItemStack(job.inputs[i].stack());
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
            if(name.equals("quench"))volume+=" · 下方熔岩源";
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
