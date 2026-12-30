package dev.frontier.integration;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.google.gson.Gson;
import dev.frontier.industry.*;
import dev.frontier.dispatch.*;
import net.neoforged.neoforge.fluids.FluidStack;
import mezz.jei.api.*;
import mezz.jei.api.gui.builder.*;
import mezz.jei.api.gui.drawable.IDrawable;
import mezz.jei.api.gui.ingredient.IRecipeSlotsView;
import mezz.jei.api.recipe.*;
import mezz.jei.api.recipe.category.IRecipeCategory;
import mezz.jei.api.registration.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;

@JeiPlugin
public class FrontierJei implements IModPlugin {
    private final Map<String,RecipeType<Catalog.Process>> types=new LinkedHashMap<>();
    private static final RecipeType<Charter> DELIVERY=new RecipeType<>(Industry.id("dispatch"),Charter.class);
    public FrontierJei(){
        for(String name:Catalog.DATA.machines.keySet())types.put(name,new RecipeType<>(Industry.id(name),Catalog.Process.class));
    }
    @Override public ResourceLocation getPluginUid(){return Industry.id("processing");}
    @Override public void registerCategories(IRecipeCategoryRegistration r){
        r.addRecipeCategories(new ContractCard(r.getJeiHelpers().getGuiHelper().createDrawableItemStack(new ItemStack(Dispatch.BOARD.get()))));
        types.forEach((key,type)->r.addRecipeCategories(new ProcessCard(key,type,
            r.getJeiHelpers().getGuiHelper().createDrawableItemStack(new ItemStack(Industry.item(key))))));
    }
    @Override public void registerRecipeCatalysts(IRecipeCatalystRegistration r){
        types.forEach((key,type)->r.addRecipeCatalysts(type,Industry.item(key)));
        r.addRecipeCatalysts(DELIVERY,Dispatch.BOARD.get().asItem());
    }
    @Override public void onRuntimeAvailable(mezz.jei.api.runtime.IJeiRuntime runtime){
        DispatchScreen.recipes=value->{
            var helper=runtime.getJeiHelpers().getFocusFactory();
            if(value instanceof ItemStack item)
                runtime.getRecipesGui().show(helper.createFocus(RecipeIngredientRole.OUTPUT,mezz.jei.api.constants.VanillaTypes.ITEM_STACK,item));
            else if(value instanceof FluidStack fluid)
                runtime.getRecipesGui().show(helper.createFocus(RecipeIngredientRole.OUTPUT,mezz.jei.api.neoforge.NeoForgeTypes.FLUID_STACK,fluid));
        };
        IndustryClient.recipeBook=key->{
            var type=types.get(key);
            if(type!=null)runtime.getRecipesGui().showTypes(List.of(type));
        };
    }
    @Override public void onRuntimeUnavailable(){IndustryClient.recipeBook=null;DispatchScreen.recipes=null;}
    @Override public void registerRecipeTransferHandlers(IRecipeTransferRegistration registration){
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
        var input=getClass().getResourceAsStream("/frontier/aliases.json");if(input==null)return;
        try(var reader=new InputStreamReader(input,StandardCharsets.UTF_8)){
            for(String[] row:new Gson().fromJson(reader,String[][].class)){
                Item item=Industry.item(row[0]);if(item!=Items.AIR)r.addAliases(item,Arrays.asList(row).subList(1,row.length));
            }
        }catch(IOException ex){throw new UncheckedIOException(ex);}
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
        @Override public RecipeType<Catalog.Process> getRecipeType(){return type;}
        @Override public Component getTitle(){return Industry.item(name).getDescription();}
        @Override public IDrawable getIcon(){return icon;}
        @Override public int getWidth(){return 156;}
        @Override public int getHeight(){return 66;}
        @Override public void setRecipe(IRecipeLayoutBuilder b,Catalog.Process job,IFocusGroup f){
            for(int i=0;i<job.inputs.length;i++)b.addInputSlot(3+19*(i%3),3+19*(i/3)).setStandardSlotBackground().addItemStack(job.inputs[i].stack());
            for(int i=0;i<job.outputs.length;i++)b.addOutputSlot(115+19*i,3).setStandardSlotBackground().addItemStack(job.outputs[i].stack());
            if(job.consume.length>0)liquid(b.addInputSlot(62,13),job.consume[0]);
            if(job.produce.length>0)liquid(b.addOutputSlot(115,23),job.produce[0]);
        }
        private static void liquid(IRecipeSlotBuilder slot,Catalog.Amount q){
            slot.setStandardSlotBackground().setFluidRenderer(q.count,false,16,16).addFluidStack(q.fluid(),q.count);
        }
        @Override public void draw(Catalog.Process r,IRecipeSlotsView slots,GuiGraphics g,double mx,double my){
            var font=Minecraft.getInstance().font;
            g.fill(83,18,106,21,0xff247467);g.fill(99,15,104,24,0xff247467);g.fill(104,17,108,22,0xff247467);
            g.fill(0,43,156,66,0xff17303c);
            g.drawString(font,r.basePower()+" FE/t",4,46,0xffffba71,false);
            String t=(r.ticks/20)+" s";
            g.drawString(font,t,152-font.width(t),46,0xff80ecd2,false);
            String volume=r.consume.length==0?"":("进 "+r.consume[0].count+" mB ");
            volume+=r.produce.length==0?"":" 出 "+r.produce[0].count+" mB";
            if(name.equals("quench"))volume+=" · 下方熔岩源";
            if(volume.isEmpty())volume="每批 "+r.ticks*r.basePower()+" FE";
            g.drawString(font,volume,4,56,0xffe2eff2,false);
        }
    }
}
