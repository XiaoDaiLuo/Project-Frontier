package dev.frontier.industry;

import com.google.gson.Gson;
import dev.frontier.dispatch.Charter;
import dev.frontier.sky.SkyBill;
import dev.frontier.sky.SkyScreen;
import dev.frontier.dispatch.DispatchScreen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.*;
import net.neoforged.neoforge.fluids.FluidStack;
import org.lwjgl.glfw.GLFW;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static dev.frontier.industry.ProductionPlan.*;

/** Read-only client screen. No world, network or registry mutation. */
public final class PlannerScreen extends Screen {
    private static final int INK=0xff0b1c25,BASE=0xff102932,PLATE=0xff1c3640,EDGE=0xff365961,HOVER=0xff2c555e,
        GOLD=0xfffcad5b,SEA=0xff68e2c0,SOFT=0xff9fbec4,LIGHT=0xfff4f0e4;
    private static final String[] TABS={"原料","工序","产能","结余"};
    private static final int[] MINUTES={15,30,60,120,240,480};
    private static final List<String> FIRST=List.of(ARK,"frontier:frame","frontier:control_board","frontier:motor",
        "frontier:steel_ingot","frontier:aluminum_ingot","frontier:polymer","frontier:fuel_cell","frontier:chip","frontier:quantum_bus");
    private static final Map<String,Charter> ORDERS=new LinkedHashMap<>();
    static{for(var contract:Charter.ALL)ORDERS.put("frontier:seal_"+contract.id(),contract);}
    private final Screen back;
    private final Map<String,ItemStack> icons=new HashMap<>();
    private final Map<String,String> names=new HashMap<>(),aliases=new HashMap<>();
    private final List<String> products=new ArrayList<>();
    private final List<Row> rows=new ArrayList<>();
    private final Deque<Selection> trail=new ArrayDeque<>();
    private static final int MANIFEST=4;
    private static Selection last=new Selection(ARK,1,false,-1,ARK_LOTS,0);
    private record Selection(String key,long amount,boolean leach,int option,int lots,int tab){}
    private record Row(String icon,String label,String right,String target,long demand,List<String> detail){}
    // All hit targets and paint positions share this layout. On short screens
    // the six inlet rows use lane numbers in place of 16px inventory icons.
    record Layout(int lane,int wide,int height,boolean ship,boolean manifest){
        int navWidth(){return ship&&wide<240?78:123;}
        int orderLeft(){return ship&&wide<240?34:55;}
        int lotWidth(){return Math.min(46,(wide-navWidth()-26)/4);}
        int lotLeft(){return lane+wide-22-4*lotWidth();}
        boolean hasLots(){return ship&&lotWidth()>=21;}
        int lotAt(double mx){
            if(!hasLots()||mx<lotLeft()||mx>=lotLeft()+4*lotWidth())return 0;
            int index=(int)(mx-lotLeft())/lotWidth();
            return index==0?ARK_LOTS:index;
        }
        int rowSpace(){return height-132-(ship?15:0);}
        int stride(){return manifest?Math.clamp(rowSpace()/6,13,19):19;}
        int visibleRows(){return Math.max(1,rowSpace()/stride());}
    }
    private Layout layout;
    private EditBox filter;
    private int x,y,w,h,aside,lane,wide,visible,rowsVisible,offset,start,tab,horizon=2;
    private long peak;
    private boolean useInventory;
    private String target=last.key;
    private long amount=last.amount;
    private int option=last.option,lots=last.lots;
    private boolean leach=last.leach;
    private ProductionPlan plan;
    private boolean orderList=ORDERS.containsKey(target);
    private boolean paced=orderList;
    private List<String> tip;
    private int entryX=Integer.MIN_VALUE,entryY;
    private boolean moved;
    public PlannerScreen(Screen back){
        super(Component.literal("生产规划"));
        this.back=back;
        try(var reader=new InputStreamReader(Objects.requireNonNull(getClass().getResourceAsStream("/frontier/aliases.json")),StandardCharsets.UTF_8)){
            for(String[] row:new Gson().fromJson(reader,String[][].class))aliases.put("frontier:"+row[0],String.join(" ",row));
        }catch(java.io.IOException ignored){}
    }
    public PlannerScreen(DispatchScreen back,Charter c){
        this(back);
        target="frontier:seal_"+c.id();amount=c.rounds();option=-1;
        orderList=paced=true;leach=false;lots=ARK_LOTS;
    }
    private SkyBill skyBill;
    public PlannerScreen(SkyScreen back,SkyBill bill){
        this(back);
        skyBill=bill;
        target=SkyBill.KEY;amount=1;option=-1;
        orderList=false;paced=bill.windows()>0;leach=false;lots=ARK_LOTS;
        tab=MANIFEST;
    }
    private boolean sky(){return SkyBill.KEY.equals(target)&&skyBill!=null;}
    private List<String> skyHelp(){
        return List.of("§6"+skyBill.title(),skyBill.net()?"§a已扣除打开时已交的物资。":"按原始工程需求计算。",
            "交付电量 "+fmt(plan.deliveryEnergy)+" FE",
            "§7不含联运凭证、中控台和外围建设。",
            "§7从中控台打开可读取现场数据。");
    }
    private Charter order(){return ORDERS.get(target);}
    private long period(){
        if(paced){
            var top=trail.peekLast();
            if(skyBill!=null&&skyBill.windows()>0&&(sky()||top!=null&&SkyBill.KEY.equals(top.key())))return skyBill.windows()*600L;
            if(top==null&&order()!=null)return amount*Charter.PERIOD;
            if(top!=null&&ORDERS.containsKey(top.key()))return top.amount()*Charter.PERIOD;
        }
        return MINUTES[horizon]*1_200L;
    }
    private String periodName(){
        long t=period();
        return t%1200L==0?t/1200L+" 分钟":t/20L+" 秒";
    }
    private List<String> invoice(Charter c,long rounds){
        var desc=new ArrayList<String>();
        desc.add("§6"+c.title()+"合同  "+rounds+" / "+c.rounds()+" 轮");
        desc.add("§7送达验收台，准点窗口 "+rounds*30+" 秒");
        desc.add(label(c.a())+"  "+qty(c.a(),rounds*c.quantityA()));
        desc.add(label(c.b())+"  "+qty(c.b(),rounds*c.quantityB()));
        if(c.mb()>0)desc.add("§b"+label(c.fluid())+"  "+qty(c.fluid(),rounds*c.mb()));
        if(c.energy()>0)desc.add("§e额外交电  "+fmt(rounds*c.energy())+" FE · "+fmt(c.energy()/Charter.PERIOD)+" FE/t");
        desc.add("§7对照供料量准备上游库存。");
        return desc;
    }
    private boolean ship(){return ARK.equals(target);}
    private boolean parts(){return ship()&&lots<ARK_LOTS;}
    private static String lotLabel(int n){return n==ARK_LOTS?"整船":n+"/"+ARK_LOTS;}
    private Map<String,Long> manifest(){
        return (parts()||sky())?plan.targets:arkParts((amount-plan.used.getOrDefault(ARK,0L))*ARK_LOTS);
    }
    private String shipNote(){
        if(!parts())return "点配件单看六路用量 · 选 1/4 分批备货";
        return "本次 "+fmt(lots*amount)+" 轮 · 四轮一艘 · 总装另算";
    }
    private List<String> shipHelp(){
        var lines=new ArrayList<String>();
        lines.add(parts()?"§6方舟备件  "+lotLabel(lots)+" × "+fmt(amount)+" 份":"§6整船  × "+fmt(amount));
        if(!parts()&&plan.used.containsKey(ARK))lines.add("§a已抵扣 "+fmt(plan.used.get(ARK))+" 艘成船");
        lines.add("§7按 H 第 16 节从北往南装桶");
        manifest().forEach((key,n)->lines.add(label(key)+"  "+qty(key,n)));
        if(parts()){
            lines.add("§b本次 "+fmt(lots*amount)+" 轮，四轮备齐一艘。");
            lines.add("§7每艘另加 8 桶水、180 秒总装");
            lines.add("§7总装 14,745,600 FE，取水另计。");
        }else lines.add("§7每艘已含 8 桶总装水和 180 秒总装。");
        lines.add("§7发射充电另备 8,192,000 FE。");
        return lines;
    }
    private void partsRows(){
        manifest().forEach((id,all)->{
            long credited=Math.min(all,plan.used.getOrDefault(id,0L)),need=all-credited;
            var lines=new ArrayList<String>();
            lines.add("§6"+label(id)+"  "+qty(id,all));
            if(credited>0)lines.add("§a背包抵扣 "+fmt(credited)+" · 还缺 "+fmt(need));
            lines.add(sky()?"§7交付净量 · 上游加工另见工序":"§7仅列总装投料。内部用量见工序。");
            if(need>0&&OPTIONS.containsKey(id))lines.add("§b单击查看这一路 · 右键返回");
            rows.add(new Row(id,label(id),need==0?"已备齐":credited>0?"缺 "+fmt(need):qty(id,all),
                need==0||!OPTIONS.containsKey(id)?null:id,need,lines));
        });
    }
    private static String fmt(long value){return String.format(Locale.ROOT,"%,d",value);}
    private static String scale(long n){
        if(n<10000)return fmt(n);
        if(n<1000000)return String.format(Locale.ROOT,"%.1fk",n/1000d);
        if(n<1000000000)return String.format(Locale.ROOT,"%.1fM",n/1e6);
        return String.format(Locale.ROOT,"%.2fG",n/1e9);
    }
    private static String time(long ticks){
        if(ticks<1200)return (ticks/20)+"s";
        if(ticks<72000)return String.format(Locale.ROOT,"%.1f min",ticks/1200d);
        return String.format(Locale.ROOT,"%.2f h",ticks/72000d);
    }
    private static String qty(String key,long n){return FLUIDS.contains(key)?fmt(n)+" mB":"× "+fmt(n);}
    private ItemStack icon(String key){
        return icons.computeIfAbsent(key,id->{
            if(id.equals(WATER))return new ItemStack(Items.WATER_BUCKET);
            if(FLUIDS.contains(id))return new ItemStack(Industry.item("tank"));
            return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(id)));
        });
    }
    private String label(String id){
        return names.computeIfAbsent(id,key->FLUIDS.contains(key)
            ?new FluidStack(BuiltInRegistries.FLUID.get(ResourceLocation.parse(key)),1000).getHoverName().getString()
            :icon(key).getHoverName().getString());
    }
    private void filter(String query){
        String find=query.toLowerCase(Locale.ROOT).replace(" ","");
        var keys=new LinkedHashSet<String>();
        if(orderList)keys.addAll(ORDERS.keySet());
        else{keys.addAll(FIRST);keys.addAll(OPTIONS.keySet());}
        products.clear();
        for(var key:keys)if((ORDERS.containsKey(key)||OPTIONS.containsKey(key))&&(find.isEmpty()||key.contains(find)||label(key).toLowerCase(Locale.ROOT).contains(find)
            ||aliases.getOrDefault(key,"").contains(find)))products.add(key);
        offset=0;
    }
    @Override protected void init(){
        entryX=Integer.MIN_VALUE;moved=false;
        w=Math.min(524,width-10);h=Math.min(332,height-10);
        x=(width-w)/2;y=(height-h)/2;aside=Math.clamp(w/3,96,144);
        lane=x+aside+7;wide=w-aside-15;
        visible=(h-72)/20;
        String text=filter==null?"":filter.getValue();
        filter=addRenderableWidget(new EditBox(font,x+9,y+31,aside-17,16,Component.literal("搜索产物")));
        filter.setMaxLength(64);filter.setHint(Component.literal("名称 / 拼音"));
        filter.setResponder(this::filter);filter.setValue(text);filter(text);rebuild();
    }
    private Catalog.Process recipe(){
        var options=OPTIONS.get(target);
        if(options==null)return null;
        return option>=0&&option<options.size()?options.get(option):preferred(target,leach);
    }
    private Selection selection(){return new Selection(target,amount,leach,option,lots,tab);}
    private void rebuild(){
        Map<String,Long> onHand=new HashMap<>();
        if(useInventory&&trail.isEmpty()&&minecraft.player!=null){
            for(var s:minecraft.player.getInventory().items)if(!s.isEmpty()&&ItemStack.isSameItemSameComponents(s,s.getItem().getDefaultInstance()))
                onHand.merge(BuiltInRegistries.ITEM.getKey(s.getItem()).toString(),(long)s.getCount(),Long::sum);
        }
        if(sky())plan=new ProductionPlan(skyBill.targets(),skyBill.fee(),leach,onHand);
        else if(ship())plan=ProductionPlan.ark(lots,amount,leach,onHand);
        else if(order()!=null)plan=new ProductionPlan(order(),amount,leach,onHand);
        else plan=new ProductionPlan(target,amount,recipe(),leach,onHand);
        if(trail.isEmpty()&&!sky())last=selection();
        refresh();
    }
    private List<String> explain(Catalog.Process r,long n){
        var lines=new ArrayList<String>();
        lines.add("§6"+label("frontier:"+r.machine)+" §7· §f"+fmt(n)+" 批");
        for(var a:ProductionPlan.inputs(r))lines.add("§7  "+label(a.key)+"  "+qty(a.key,n*a.count));
        if(r.machine.equals("quench"))lines.add("§6下方熔岩源 · 不消耗");
        lines.add("§b合计产出");
        for(var a:ProductionPlan.products(r))lines.add("§f  "+label(a.key)+"  "+qty(a.key,n*a.count));
        lines.add("§7"+fmt(n*r.ticks*r.basePower())+" FE  ·  "+time(n*r.ticks));
        return lines;
    }
    private void refresh(){
        rows.clear();start=0;peak=0;
        layout=new Layout(lane,wide,h,ship(),tab==MANIFEST);
        rowsVisible=layout.visibleRows();
        long span=period();
        if(order()!=null)peak+=order().energy()/Charter.PERIOD;
        if(sky())peak+=Math.ceilDiv(plan.deliveryEnergy,span);
        for(var e:plan.loads.entrySet())peak+=Math.ceilDiv(e.getValue(),span)*e.getKey().watts();
        switch(tab){
            case 0->plan.raw.forEach((id,n)->{
                String note=ORES.containsKey(id)?(ORES.get(id).required==dev.frontier.field.Seam.Tool.TURBO?"普通品位 · 仅涡轮钻机可采":"普通品位 · 可用地脉钻机"):id.equals(WATER)?"取水泵 · 正下方需要水源":id.equals("minecraft:cobblestone")?"可用淬石床自动供料，另计电耗与供水。":"外部供应 · 自行采集或接入原版产线";
                rows.add(new Row(id,label(id),qty(id,n),null,n,List.of("§b"+label(id)+"  "+qty(id,n),"§7"+note,
                    "目标供给 "+String.format(Locale.ROOT,"%.2f",n*1200d/span)+(FLUIDS.contains(id)?" mB / 分":" 件 / 分"),
                    FLUIDS.contains(id)?String.format(Locale.ROOT,"§7折合 %.2f 桶",n/1000d):"§7按每组 64 件折合 "+fmt(Math.ceilDiv(n,64))+" 组")));
            });
            case 1->plan.jobs.forEach((r,n)->{
                String id=r==recipe()?target:primary(r);
                long made=n*ProductionPlan.products(r).stream().filter(a->a.key.equals(id)).findFirst().orElseThrow().count;
                var desc=explain(r,n);if(!id.equals(target))desc.add("§a单击展开 · 右键返回上层");
                rows.add(new Row(id,label(id),fmt(n)+" 批",id,made,desc));
            });
            case 2->plan.loads.forEach((station,ticks)->{
                String name="frontier:"+station.machine();
                String sub=station.source().isBlank()?"":" · "+label(station.source());
                long units=Math.ceilDiv(ticks,span);
                long power=units*station.watts();
                rows.add(new Row(name,label(name)+sub,"× "+fmt(units),null,0,List.of("§b"+label(name)+sub,
                    "负载 "+time(ticks)+"  /  "+periodName(),
                    "建议至少 "+fmt(units)+" 台，合计 "+fmt(power)+" FE/t",
                    "§7同机型汇总工时，切换配方需要额外时间。",
                    "§7产线按工序独立布置时，可能需要更多设备。")));
            });
            case 3->{
                plan.spare.forEach((id,n)->rows.add(new Row(id,label(id),qty(id,n),null,n,List.of("§b结余 · "+label(id),"整批生产后未使用的余量，已计入副产物。"))));
                plan.used.forEach((id,n)->rows.add(new Row(id,"库存 · "+label(id),qty(id,n),null,n,List.of("§6已抵扣 · "+label(id),"仅按背包内普通物品估算，不移动物品。"))));
            }
            case MANIFEST->partsRows();
        }
    }
    private void select(String id,long n,boolean drill){
        if(drill)trail.push(selection());else{trail.clear();paced=ORDERS.containsKey(id);}
        target=id;option=-1;amount=Math.clamp(n,1L,8_000_000_000L);
        lots=ARK_LOTS;tab=drill?1:0;rebuild();
    }
    private void pop(){
        if(trail.isEmpty())return;
        var s=trail.pop();target=s.key;amount=s.amount;leach=s.leach;option=s.option;lots=s.lots;tab=s.tab;rebuild();
    }
    @Override public void onClose(){
        if(back instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> d&&(minecraft.player==null||minecraft.player.containerMenu!=d.getMenu()))minecraft.setScreen(null);
        else minecraft.setScreen(back);
    }
    @Override public boolean isPauseScreen(){return false;}
    private static boolean inside(double mx,double my,int x,int y,int w,int h){return mx>=x&&mx<x+w&&my>=y&&my<y+h;}
    private void text(GuiGraphics g,String str,int l,int t,int c){g.drawString(font,str,l,t,c,false);}
    private void box(GuiGraphics g,int l,int t,int width,int height,int c){g.fill(l,t,l+width,t+height,c);}
    private void right(GuiGraphics g,String s,int end,int t,int c){text(g,s,end-font.width(s),t,c);}
    private void center(GuiGraphics g,String s,int mid,int t,int c){text(g,s,mid-font.width(s)/2,t,c);}
    private void chip(GuiGraphics g,int mx,int my,int left,int top,int size,String s,boolean active,String... help){
        boolean hover=inside(mx,my,left,top,size,16);
        box(g,left,top,size,16,hover?HOVER:active?0xff225451:PLATE);
        center(g,s,left+size/2,top+4,active?SEA:LIGHT);
        if(hover&&help.length>0)tip=List.of(help);
    }
    // Page selectors keep their underline even while hovered. Stepper controls
    // share the width of the old click targets and never look selected.
    private void tabButton(GuiGraphics g,int mx,int my,int l,int t,int size,String title,boolean selected,String... help){
        boolean hover=inside(mx,my,l,t,size,16);
        box(g,l,t,size,16,hover?HOVER:selected?BASE:INK);
        if(selected)box(g,l,t+14,size,2,SEA);
        center(g,title,l+size/2,t+3,selected?LIGHT:hover?SEA:SOFT);
        if(hover&&help.length>0)tip=List.of(help);
    }
    private void amountButton(GuiGraphics g,int mx,int my,int l,int t,String label,String help){
        boolean hover=inside(mx,my,l,t,16,16);
        box(g,l,t,16,16,hover?GOLD:EDGE);
        box(g,l+1,t+1,14,14,hover?HOVER:INK);
        center(g,label,l+8,t+4,hover?GOLD:LIGHT);
        if(hover)tip=List.of(help);
    }
    private void scroll(GuiGraphics g,int start,int count,int total,int x,int y,int height){
        if(total<=count)return;
        box(g,x,y,2,height,PLATE);int len=Math.max(8,height*count/total);
        box(g,x,y+(height-len)*start/(total-count),2,len,SEA);
    }
    private void lotButtons(GuiGraphics g,int mx,int my){
        int left=layout.lotLeft(),size=layout.lotWidth();
        if(left-lane-layout.navWidth()>32)right(g,"备货",left-6,y+8,SOFT);
        for(int i=0;i<4;i++){
            int n=i==0?ARK_LOTS:i;
            chip(g,mx,my,left+i*size,y+4,size-1,lotLabel(n),lots==n,
                i==0?"整船 · 包含最终总装":"按 "+n+" 轮的六种配件合并备料",
                i==0?"选 1/4、2/4、3/4 可单独备件。":"一轮是整船所需配件的四分之一。",
                i==0?"§7每艘另计发射用电。":"§7用加减号调份数，总装水电另计。");
        }
    }
    @Override public void render(GuiGraphics g,int mx,int my,float partial){
        tip=null;
        if(entryX==Integer.MIN_VALUE){entryX=mx;entryY=my;}
        if(mx!=entryX||my!=entryY)moved=true;
        if(minecraft.level==null)Landing.backdrop(g,width,height);
        g.fill(0,0,width,height,0x99041218);
        box(g,x,y,w,h,INK);box(g,x+1,y+1,w-2,22,PLATE);box(g,x+1,y+1,3,22,GOLD);
        box(g,x+3,y+24,aside-3,h-27,BASE);
        text(g,"生产规划",x+9,y+8,LIGHT);
        tabButton(g,mx,my,x+aside-35,y+4,34,"天穹",sky(),"八港全程备货 · 含 24 轮联试","§7不含联运凭证和基建。");
        if(!trail.isEmpty())chip(g,mx,my,lane,y+4,57,"< 返回",true);
        else{
            tabButton(g,mx,my,lane,y+4,layout.orderLeft()-2,"产物",!orderList&&!sky(),"显示可生产的物品和流体");
            tabButton(g,mx,my,lane+layout.orderLeft(),y+4,layout.navWidth()-layout.orderLeft(),"联运合同",orderList,"把每份合同作为一张备料单，合并共同原料。","§7可在联运验收台直接打开整单规划。");
            if(layout.hasLots())lotButtons(g,mx,my);
        }
        chip(g,mx,my,x+w-26,y+4,19,"×",false,"关闭 · Esc");
        filter.render(g,mx,my,partial);
        for(int i=0;i<visible&&i+offset<products.size();i++){
            int top=y+51+i*20;
            var id=products.get(offset+i);boolean chosen=id.equals(target);
            boolean hover=inside(mx,my,x+7,top,aside-12,19);
            if(chosen||hover)box(g,x+7,top,aside-12,19,hover?HOVER:PLATE);
            if(chosen)box(g,x+7,top,2,19,GOLD);
            g.renderItem(icon(id),x+11,top+1);
            Charter order=ORDERS.get(id);
            String caption=order==null?label(id):order.title()+"  ·  "+order.rounds()+" 轮";
            text(g,font.plainSubstrByWidth(caption,aside-37),x+30,top+5,chosen?GOLD:LIGHT);
            if(hover)tip=order==null?List.of(label(id),"§7"+OPTIONS.get(id).size()+" 条可选工艺"):invoice(order,order.rounds());
        }
        if(products.isEmpty())text(g,orderList?"无匹配合同":"无匹配产物",x+12,y+59,SOFT);
        scroll(g,offset,visible,products.size(),x+aside-4,y+51,visible*20);
        text(g,(orderList?"合同  ":"产物  ")+products.size(),x+11,y+h-16,SOFT);
        g.renderItem(icon(target),lane,y+29);
        Charter order=order();
        String goal=sky()?skyBill.title():parts()?"方舟备件 "+lotLabel(lots)
            :order==null?label(target)+(FLUIDS.contains(target)?" (mB)":""):order.title()+" · 合同轮数";
        text(g,font.plainSubstrByWidth(goal,wide-(sky()?65:92)),lane+20,y+33,GOLD);
        if(inside(mx,my,lane,y+28,wide-72,18))tip=sky()?skyHelp():ship()?shipHelp():order==null?explain(recipe(),1):invoice(order,amount);
        int end=lane+wide;
        if(sky()){
            right(g,skyBill.net()?"净用量":"总用量",end-3,y+33,SEA);
            if(inside(mx,my,lane,y+28,wide,18))tip=skyHelp();
        }else{
        amountButton(g,mx,my,end-70,y+29,"−",order!=null?"少算一轮，最低一轮":FLUIDS.contains(target)?"减少 100 mB · Shift 一桶 · Ctrl 八桶":"减少目标量 · Shift 每次 16");
        center(g,scale(amount),end-35,y+33,LIGHT);
        if(inside(mx,my,end-54,y+29,38,16))tip=ship()?shipHelp():order!=null?invoice(order,amount):List.of("§6"+label(target)+"  "+qty(target,amount),"§7子工序展开显示所需净产量。");
        amountButton(g,mx,my,end-16,y+29,"+",order!=null?"多算一轮，最多整份合同":FLUIDS.contains(target)?"增加 100 mB · Shift 一桶 · Ctrl 八桶":"增加目标量 · Shift 每次 16");
        }
        int col=wide/4;
        var opts=OPTIONS.get(target);
        if(sky())chip(g,mx,my,lane,y+49,col-2,"交付单",tab==MANIFEST,"列出合并后的港口用量","单击有工艺的材料可展开。");
        else if(ship())chip(g,mx,my,lane,y+49,col-2,"配件单",tab==MANIFEST,
            "按 H 第 16 节从北往南分装。","单击列出六路配件，点一行展开。","§7右键返回，队员可分别负责各路。");
        else if(order!=null)chip(g,mx,my,lane,y+49,col-2,amount==order.rounds()?"整单":amount==1?"一轮":amount+"轮",true,
            "单击切换一轮与整单","上方加减按钮调节轮数。","§7悬停名称查看合计交付清单。");
        else chip(g,mx,my,lane,y+49,col-2,(opts.indexOf(recipe())+1)+" / "+opts.size(),false,
            "目标工艺 · 单击切换","悬停上方产物查看单批配方。");
        chip(g,mx,my,lane+col,y+49,col-2,leach?"盐浸":"干炼",leach,"切换上游铁、铜、金的冶炼方式","§7干炼直接入电热窑，盐浸以盐水和石墨增产。");
        if(trail.isEmpty())chip(g,mx,my,lane+2*col,y+49,col-2,useInventory?"抵扣中":"不抵扣",useInventory,
            minecraft.player==null?"进入世界后可抵扣背包物品":"用背包现有物品抵扣需求，包括成品","§7不消耗物品，改名等特殊物品不计入。");
        else chip(g,mx,my,lane+2*col,y+49,col-2,"净生产",true,"展开所需加工批次，比照净产量独立测算。","§7背包物品不会重复抵扣。");
        chip(g,mx,my,lane+3*col,y+49,wide-3*col,paced?"准点":MINUTES[horizon]+"分",paced,
            "按 "+periodName()+" 估算备货产能",paced?"每轮产出 30 秒的货物。先备首轮。":"单击切换计划时长。",
            "§7未计入建设、运输、启动延迟和供电波动。");
        for(int i=0;i<4;i++){
            int size=i==3?wide-3*col:col-2;
            tabButton(g,mx,my,lane+i*col,y+70,size,TABS[i],tab==i);
        }
        int stride=layout.stride();
        for(int i=0;i<rowsVisible&&start+i<rows.size();i++){
            Row r=rows.get(start+i);int top=y+90+i*stride,baseline=top+(stride-9)/2;
            boolean hover=inside(mx,my,lane,top,wide-4,stride-1);
            box(g,lane,top,wide-4,stride-1,hover?HOVER:i%2==0?BASE:INK);
            if(stride<19)center(g,Integer.toString(start+i+1),lane+10,baseline,GOLD);
            else g.renderItem(icon(r.icon),lane+2,top+1);
            text(g,font.plainSubstrByWidth(r.label,wide-39-font.width(r.right)),lane+23,baseline,LIGHT);
            right(g,r.right,end-10,baseline,SEA);
            if(hover)tip=r.detail;
        }
        if(rows.isEmpty())text(g,tab==3?"本批没有结余":"目标量已由库存满足",lane+5,y+98,SOFT);
        scroll(g,start,rowsVisible,rows.size(),end-2,y+90,rowsVisible*stride);
        int foot=y+h-37;
        if(ship()){
            text(g,font.plainSubstrByWidth(shipNote(),wide-3),lane+1,foot-13,parts()?SEA:SOFT);
            if(inside(mx,my,lane,foot-16,wide,15))tip=shipHelp();
        }
        box(g,lane,foot,wide,1,EDGE);
        text(g,"总电耗 "+scale(plan.energy+plan.deliveryEnergy)+" FE",lane+1,foot+6,GOLD);
        right(g,"累计机时 "+time(plan.machineTicks),end-1,foot+6,SOFT);
        text(g,"满负载 "+scale(peak)+" FE/t",lane+1,foot+20,SEA);
        right(g,(rows.isEmpty()?0:start+1)+"–"+Math.min(rows.size(),start+rowsVisible)+" / "+rows.size(),end-1,foot+20,SOFT);
        if(inside(mx,my,lane,foot,wide,34)){
            var bill=new ArrayList<>(List.of("§6估算用电 "+fmt(plan.energy+plan.deliveryEnergy)+" FE",
                "加工 "+fmt(plan.machineEnergy)+" FE · "+time(plan.machineTicks),"采掘与取水 "+fmt(plan.energy-plan.machineEnergy)+" FE · "+time(plan.sourceTicks)));
            if(order!=null)bill.add("§b验收 "+fmt(plan.deliveryEnergy)+" FE · 同时交电预留 "+fmt(order.energy()/Charter.PERIOD)+" FE/t");
            if(sky())bill.add("§b交付 "+fmt(plan.deliveryEnergy)+" FE · 无计时部分按计划时长均摊");
            if(parts())bill.add("§b备件不含最后总装与总装用水。");
            bill.add("功率按 "+periodName()+" 的设备数全部开机估算");
            bill.add("§7时间为各机器累计工时，可并行。");
            bill.add("§7未包含基建、长程中继、外部供料与发射场。");
            bill.add("§7按普通品位、原速、无模块计算。");tip=bill;
        }
        if(tip!=null&&moved)g.renderComponentTooltip(font,tip.stream().map(s->(Component)Component.literal(s)).toList(),mx,my);
    }
    @Override public boolean mouseScrolled(double mx,double my,double h,double v){
        int inc=-(int)Math.signum(v)*2;
        if(mx<lane)offset=Math.clamp(offset+inc,0,Math.max(0,products.size()-visible));
        else start=Math.clamp(start+inc,0,Math.max(0,rows.size()-rowsVisible));
        return true;
    }
    @Override public boolean mouseClicked(double mx,double my,int button){
        if(button==1&&!trail.isEmpty()){pop();return true;}
        if(button!=0)return super.mouseClicked(mx,my,button);
        if(filter.isMouseOver(mx,my))return super.mouseClicked(mx,my,button);
        setFocused(null);
        if(inside(mx,my,x+w-26,y+4,19,16)){onClose();return true;}
        if(inside(mx,my,x+aside-35,y+4,34,16)){
            skyBill=SkyBill.complete();target=SkyBill.KEY;amount=1;option=-1;orderList=paced=false;
            trail.clear();filter.setValue("");filter("");tab=MANIFEST;rebuild();return true;
        }
        if(inside(mx,my,lane,y+4,57,16)&&!trail.isEmpty()){pop();return true;}
        int picked=layout.lotAt(mx);
        if(trail.isEmpty()&&picked>0&&my>=y+4&&my<y+20){
            lots=picked;
            rebuild();return true;
        }
        if(trail.isEmpty()&&inside(mx,my,lane,y+4,layout.navWidth(),16)){
            boolean contract=mx>=lane+layout.orderLeft();
            if(orderList!=contract||sky()){
                orderList=contract;filter.setValue("");filter("");
                String id=products.getFirst();
                select(id,orderList?ORDERS.get(id).rounds():1,false);
            }
            return true;
        }
        if(inside(mx,my,x+7,y+51,aside-12,visible*20)){
            int idx=offset+(int)((my-y-51)/20);
            if(idx<products.size()){
                String id=products.get(idx);select(id,orderList?ORDERS.get(id).rounds():FLUIDS.contains(id)?1000:1,false);
            }
            return true;
        }
        if(mx<lane||mx>=lane+wide)return false;
        int col=Math.min(3,(int)(mx-lane)/(wide/4));
        if(!sky()&&inside(mx,my,lane+wide-70,y+29,70,16)){
            int delta=hasShiftDown()?16:1;
            if(FLUIDS.contains(target))delta=hasControlDown()?8000:hasShiftDown()?1000:100;
            if(mx<lane+wide-54)amount=Math.max(1,amount-delta);
            if(mx>=lane+wide-16)amount=Math.min(order()!=null?order().rounds():trail.isEmpty()?(FLUIDS.contains(target)?100_000_000L:4096L):8_000_000_000L,amount+delta);
            rebuild();return true;
        }
        if(inside(mx,my,lane,y+49,wide,16)){
            switch(col){
                case 0->{
                    if(ship()||sky())tab=tab==MANIFEST?0:MANIFEST;
                    else if(order()!=null)amount=amount==order().rounds()?1:order().rounds();
                    else{var list=OPTIONS.get(target);option=(list.indexOf(recipe())+1)%list.size();}
                }
                case 1->leach=!leach;
                case 2->{if(trail.isEmpty())useInventory=minecraft.player!=null&&!useInventory;}
                case 3->{
                    if(paced){paced=false;horizon=0;}
                    else{
                        horizon=(horizon+1)%MINUTES.length;
                        if(horizon==0&&(orderList||sky()&&skyBill.windows()>0))paced=true;
                    }
                }
            }
            rebuild();return true;
        }
        if(inside(mx,my,lane,y+70,wide,16)){tab=col;refresh();return true;}
        if(inside(mx,my,lane,y+90,wide,rowsVisible*layout.stride())){
            int idx=start+(int)((my-y-90)/layout.stride());
            if(idx<rows.size()){
                Row row=rows.get(idx);
                if(row.target!=null&&!row.target.equals(target))select(row.target,row.demand,true);
            }
            return true;
        }
        return false;
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(key==GLFW.GLFW_KEY_ESCAPE&&!trail.isEmpty()){pop();return true;}
        if(!filter.isFocused()&&IndustryClient.PLAN.matches(key,scan)){onClose();return true;}
        return super.keyPressed(key,scan,mods);
    }
}
