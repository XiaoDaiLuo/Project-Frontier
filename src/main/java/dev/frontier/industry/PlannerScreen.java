package dev.frontier.industry;

import dev.frontier.client.FrontierWidgets;
import dev.frontier.client.FrontierUi;
import dev.frontier.client.InventoryScroll;
import dev.frontier.research.ResearchClient;
import dev.frontier.research.ResearchRules;
import dev.frontier.research.ResearchRules.Node;
import dev.frontier.research.StudyState;
import dev.frontier.tech.Technology;
import dev.frontier.vault.VaultClient;
import dev.frontier.vault.Vault;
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
import java.util.*;

import static dev.frontier.industry.ProductionPlan.*;

/** Local estimates only. Research and vault navigation request their own authorized views. */
public final class PlannerScreen extends Screen {
    private static final int INK=0xff0b1c25,BASE=0xff102932,PLATE=0xff1c3640,EDGE=0xff365961,HOVER=0xff2c555e,
        GOLD=0xfffcad5b,SEA=0xff68e2c0,SOFT=0xff9fbec4,LIGHT=0xfff4f0e4;
    private static final String[] TABS={"原料","工序","产能","结余"};
    private static final String[] TAB_HELP={"要自己采集或从外部供应的原料总量。","每一步用什么工艺、要加工多少批。",
        "按所选时长，每种机器至少要几台、耗多少电。","做完多出来的东西，以及用库存抵扣掉的数量。"};
    private static final int[] MINUTES={15,30,60,120,240,480};
    private static final String STARTER="frontier:iron_plate";
    private static final List<String> FIRST=List.of(STARTER,"frontier:wire","frontier:rivet",ARK,"frontier:frame","frontier:control_board","frontier:motor",
        "frontier:steel_ingot","frontier:aluminum_ingot","frontier:polymer","frontier:fuel_cell","frontier:chip","frontier:quantum_bus");
    private static final Map<String,Charter> ORDERS=new LinkedHashMap<>();
    private static final String PROJECTION="frontier:surveyor";
    private static final Map<String,Node> STUDIES=new LinkedHashMap<>();
    public static java.util.function.BiConsumer<Object,Boolean> lookup;
    public static java.util.function.BiFunction<Integer,Integer,Boolean> lookupKey;
    static {for(Node n:ResearchRules.ALL)STUDIES.put(n.id(),n);}
    static{for(var contract:Charter.ALL)ORDERS.put("frontier:seal_"+contract.id(),contract);}
    private final Screen back;
    private final Map<String,ItemStack> icons=new HashMap<>();
    private final Map<String,String> names=new HashMap<>();
    private final List<String> products=new ArrayList<>();
    private final List<Row> rows=new ArrayList<>();
    private final Deque<Selection> trail=new ArrayDeque<>();
    private static final int MANIFEST=4;
    private static Selection last=new Selection(STARTER,2,false,-1,ARK_LOTS,0);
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
    private EditBox filter,quantity;
    private InventoryScroll goals,details;
    private int x,y,w,h,aside,lane,wide,visible,rowsVisible,offset,start,tab,horizon=2;
    private long peak;
    private boolean useInventory,studyList;
    private boolean unpaid,teamRates;
    private Map<String,Integer> paid=Map.of();
    private Set<String> grants=Set.of();
    private int storeSource;
    private long checkedAt;
    private Study study;
    private Map<String,Integer> construction=Map.of();
    private String pointed;
    private long copiedUntil;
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
        tab=last.tab();
    }
    public static PlannerScreen forResearch(Screen back,String code){
        var screen=new PlannerScreen(back);
        Node node=ResearchRules.find(code);
        screen.target=(node==null?ResearchRules.NODES.get("M0"):node).id();
        screen.amount=1;screen.option=-1;screen.lots=ARK_LOTS;screen.tab=MANIFEST;
        screen.orderList=screen.paced=screen.leach=false;screen.studyList=true;
        return screen;
    }
    public PlannerScreen(DispatchScreen back,Charter c){
        this(back);
        target="frontier:seal_"+c.id();amount=c.rounds();option=-1;tab=0;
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
    private boolean projection(){return target.equals(PROJECTION);}
    private boolean bill(){return study!=null||projection();}
    private String researchCode(){
        if(study!=null)return study.node.code();
        if(projection())return FieldPlan.researchCode();
        if(recipe()==null)return "";
        String code=Technology.required(recipe());
        if(code.isEmpty())code=Technology.improvement(recipe());
        return ResearchRules.NODES.containsKey(code)?code:"";
    }
    private static String cover(Node node){
        if(!node.goods().isEmpty())return node.item(0);
        return ResearchRules.SAMPLES.get(node.sample(0)).id();
    }
    private List<String> skyHelp(){
        return List.of("§6"+skyBill.title(),skyBill.net()?"§a已扣掉打开本页时交过的物资。":"按工程的全部需求计算。",
            "交付电量 "+fmt(plan.deliveryEnergy)+" FE",
            "§7不含联运凭证、中控台和外围建设。",
            "§7从中控台打开才能读到现场进度。");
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
        desc.add("§7送到验收台的时限 "+rounds*30+" 秒");
        desc.add(label(c.a())+"  "+qty(c.a(),rounds*c.quantityA()));
        desc.add(label(c.b())+"  "+qty(c.b(),rounds*c.quantityB()));
        if(c.mb()>0)desc.add("§b"+label(c.fluid())+"  "+qty(c.fluid(),rounds*c.mb()));
        if(c.energy()>0)desc.add("§e另需交电  "+fmt(rounds*c.energy())+" FE · "+fmt(c.energy()/Charter.PERIOD)+" FE/t");
        desc.add("§7按供料量提前备好原料。");
        return desc;
    }
    private boolean ship(){return ARK.equals(target);}
    private boolean bay(){return "frontier:power_bay".equals(target);}
    private boolean parts(){return ship()&&lots<ARK_LOTS;}
    private static String lotLabel(int n){return n==ARK_LOTS?"整船":n+"/"+ARK_LOTS;}
    private Map<String,Long> manifest(){
        return (parts()||sky())?plan.targets:arkParts((amount-plan.used.getOrDefault(ARK,0L))*ARK_LOTS);
    }
    private String shipNote(){
        if(!parts())return "点配件单看六种配件用量 · 选 1/4 可分批备货";
        return "本次 "+fmt(lots*amount)+" 轮 · 四轮一艘 · 总装另算";
    }
    private List<String> shipHelp(){
        var lines=new ArrayList<String>();
        lines.add(parts()?"§6方舟备件  "+lotLabel(lots)+" × "+fmt(amount)+" 份":"§6整船  × "+fmt(amount));
        if(!parts()&&plan.used.containsKey(ARK))lines.add("§a已抵扣 "+fmt(plan.used.get(ARK))+" 艘成品船");
        lines.add("§7按 H 看图解第 16 节，从北往南装桶");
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
            lines.add(sky()?"§7只列要交的数量，中间加工看工序":"§7只列总装要投的材料，中间材料看工序。");
            if(need>0&&OPTIONS.containsKey(id))lines.add("§b点击看这一种 · 右键返回");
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
        if(ticks<1200&&ticks%20!=0)return ticks+"刻";
        if(ticks<1200)return (ticks/20)+"s";
        if(ticks<72000)return String.format(Locale.ROOT,"%.1f min",ticks/1200d);
        return String.format(Locale.ROOT,"%.2f h",ticks/72000d);
    }
    private static String qty(String key,long n){return FLUIDS.contains(key)?fmt(n)+" mB":"× "+fmt(n);}
    private ItemStack icon(String key){
        if(STUDIES.containsKey(key))return icon(cover(STUDIES.get(key)));
        return icons.computeIfAbsent(key,id->{
            if(id.equals(WATER))return new ItemStack(Items.WATER_BUCKET);
            if(FLUIDS.contains(id))return new ItemStack(Industry.item("tank"));
            return new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(id)));
        });
    }
    private String label(String id){
        if(STUDIES.containsKey(id))return STUDIES.get(id).code()+" "+STUDIES.get(id).name();
        if(id.equals(PROJECTION))return "投影材料";
        return names.computeIfAbsent(id,key->FLUIDS.contains(key)
            ?new FluidStack(BuiltInRegistries.FLUID.get(ResourceLocation.parse(key)),1000).getHoverName().getString()
            :icon(key).getHoverName().getString());
    }
    private void filter(String query){
        String find=GuideSearch.fold(query);
        var keys=new LinkedHashSet<String>();
        if(studyList){
            if(!construction.isEmpty())keys.add(PROJECTION);
            keys.add(ResearchRules.NODES.get("M0").id());
            keys.addAll(STUDIES.keySet());
        }else if(orderList)keys.addAll(ORDERS.keySet());
        else{keys.addAll(FIRST);keys.addAll(OPTIONS.keySet());}
        products.clear();
        for(var key:keys){
            if(!studyList&&!ORDERS.containsKey(key)&&!OPTIONS.containsKey(key))continue;
            Node node=STUDIES.get(key);
            if(GuideSearch.matches(key,label(key),find)||node!=null&&matches(node,find)
                ||key.equals(PROJECTION)&&construction.keySet().stream().anyMatch(id->GuideSearch.matches(id,label(id),find)))products.add(key);
        }
        Node exact=ResearchRules.find(find);
        if(studyList&&exact!=null){products.clear();products.add(exact.id());}
        shortcut=null;
        if(products.isEmpty()&&!find.isEmpty()){
            if(exact!=null)shortcut=exact.id();
            else shortcut=GuideSearch.itemLink(find,id->!FLUIDS.contains(id)&&!icon(id).isEmpty());
            if(shortcut==null)shortcut=STUDIES.keySet().stream()
                .filter(id->GuideSearch.matches(id,label(id),find)).findFirst().orElse(null);
        }
        offset=0;
    }
    private boolean matches(Node node,String find){
        if(GuideSearch.fold(node.effect()).contains(find))return true;
        for(String id:node.goods().keySet())if(GuideSearch.matches(id,label(id),find))return true;
        for(String key:node.samples().keySet()){
            var s=ResearchRules.SAMPLES.get(key);
            if(GuideSearch.matches(s.id(),s.name(),find)||GuideSearch.matches(s.first(),label(s.first()),find)
                ||GuideSearch.matches(s.second(),label(s.second()),find))return true;
        }
        return false;
    }
    // Opening J with a key should leave shortcuts active. Click or Tab starts editing.
    @Override protected void setInitialFocus(){}
    @Override protected void rebuildWidgets(){
        boolean editing=filter!=null&&getFocused()==filter&&filter.isFocused();
        super.rebuildWidgets();
        if(quantity!=null)setFocused(quantity);
        else if(editing&&getFocused()==null&&children().contains(filter))setFocused(filter);
    }
    @Override protected void init(){
        entryX=Integer.MIN_VALUE;moved=false;
        w=Math.min(524,width-10);h=Math.min(332,height-10);
        x=(width-w)/2;y=(height-h)/2;aside=Math.clamp(w/3,96,144);
        lane=x+aside+7;wide=w-aside-15;
        visible=Math.max(1,(h-72)/20);
        goals=new InventoryScroll(x+aside-9,y+51,visible*20,visible);
        construction=FieldPlan.materials();
        if(online())StudyState.request();
        if(projection()&&construction.isEmpty())target=ResearchRules.NODES.get("M0").id();
        boolean fresh=filter==null;
        int first=offset;
        if(fresh){
            filter=FrontierWidgets.field(font,x+9,y+31,aside-17,16,Component.literal("搜产物、研究代号、样品"));
            filter.setMaxLength(64);filter.setHint(Component.literal("名称 / 拼音"));
            filter.setResponder(this::filter);
        }else{
            filter.setPosition(x+9,y+31);
            if(filter.getWidth()!=aside-17){
                // Reflow the visible text without resetting the selection anchor or query.
                int cursor=filter.getCursorPosition();
                filter.setWidth(aside-17);
                filter.setCursorPosition(0);
                filter.setCursorPosition(cursor);
            }
        }
        addRenderableWidget(filter);
        if(quantity!=null){
            quantity.setPosition(lane+wide-70,y+29);
            addRenderableWidget(quantity);
        }
        filter(filter.getValue());rebuild();
        if(fresh)first=products.indexOf(target)-visible/2;
        offset=Math.clamp(first,0,Math.max(0,products.size()-visible));
    }
    private Catalog.Process recipe(){
        var options=OPTIONS.get(target);
        if(options==null)return null;
        return option>=0&&option<options.size()?options.get(option):preferred(target,leach);
    }
    private Selection selection(){return new Selection(target,amount,leach,option,lots,tab);}
    private boolean canEstimateStore(int source){
        if(source<=0||source>2||!online()||!Vault.loaded(minecraft.player))return false;
        boolean main=minecraft.level.dimension()==net.minecraft.world.level.Level.OVERWORLD;
        if(projection())return source==1||main;
        if(study==null||study.node.code().equals("M0")||study.node.code().equals("D01")||!teamReady()||!main)return false;
        var unlocked=StudyState.unlocks();
        return source==1?unlocked.contains("D01"):unlocked.contains("A1")&&unlocked.contains("D03");
    }
    private String creditLabel(){
        return switch(storeSource){case 1->"我的储备";case 2->"公仓";default->useInventory?"背包":"不抵扣";};
    }
    private Map<String,Long> warehouse(int source){
        if(!canEstimateStore(source))return Map.of();
        var credits=new HashMap<String,Long>();
        boolean build=projection();
        for(String id:build?construction.keySet():study.targets().keySet()){
            int n=Vault.preview(minecraft.player,source,icon(id).getItem(),build?"build":"research");
            if(build)n=Math.min(n,construction.get(id));
            if(n>0)credits.put(id,(long)n);
        }
        return credits;
    }
    private boolean lostCredit(){
        if(storeSource==0)return false;
        if(!canEstimateStore(storeSource))return true;
        // Revoke a stale estimate as soon as a source loses the relevant
        // permission or the player receives a new team snapshot.
        String use=projection()?"build":"research";
        for(var row:plan.rowCredit.entrySet())
            if(row.getValue()>Vault.preview(minecraft.player,storeSource,icon(row.getKey()).getItem(),use))return true;
        return false;
    }
    private Map<String,Long> warehouse(){
        var credits=warehouse(storeSource);
        if(credits.isEmpty())storeSource=0;
        else checkedAt=minecraft.level.getGameTime();
        return credits;
    }
    @Override public void tick(){
        if(online()&&minecraft.player.tickCount%10==0)StudyState.request();
        boolean changed=syncTeam();
        boolean stock=trail.isEmpty()&&(storeSource!=0||useInventory);
        if(changed||stock&&(!online()||lostCredit()||minecraft.level.getGameTime()-checkedAt>=20)){
            if(!online()){storeSource=0;useInventory=false;}
            int first=start;
            rebuild();start=Math.min(first,Math.max(0,rows.size()-rowsVisible));
        }
    }
    private boolean teamReady(){return online()&&StudyState.ready();}
    private boolean syncTeam(){
        if(!unpaid&&!teamRates)return false;
        boolean valid=teamReady();
        var nextPaid=unpaid&&valid?StudyState.paid():Map.<String,Integer>of();
        var nextGrants=teamRates&&valid?StudyState.unlocks():Set.<String>of();
        boolean changed=!valid||!paid.equals(nextPaid)||!grants.equals(nextGrants);
        if(unpaid&&(!valid||!paid.equals(nextPaid))&&!trail.isEmpty()&&STUDIES.containsKey(trail.peekLast().key)){
            // A child quantity was derived from an old team bill.
            if(quantity!=null)endQuantity(false);
            var s=trail.peekLast();trail.clear();
            target=s.key;amount=s.amount;leach=s.leach;option=s.option;lots=s.lots;tab=s.tab;
        }
        if(!valid){unpaid=false;teamRates=false;}
        paid=nextPaid;grants=nextGrants;
        return changed;
    }
    private void rebuild(){
        if(!unpaid)paid=Map.of();
        if(!teamRates)grants=Set.of();
        syncTeam();
        Map<String,Long> onHand=new HashMap<>();
        if(useInventory&&trail.isEmpty()&&online()){
            checkedAt=minecraft.level.getGameTime();
            for(var s:minecraft.player.getInventory().items)if(!s.isEmpty()&&ItemStack.isSameItemSameComponents(s,s.getItem().getDefaultInstance()))
                onHand.merge(BuiltInRegistries.ITEM.getKey(s.getItem()).toString(),(long)s.getCount(),Long::sum);
        }
        Node node=STUDIES.get(target);
        study=node==null?null:new Study(node,option==1,paid,grants);
        if(study!=null)plan=study.plan(leach,onHand,warehouse());
        else if(projection())plan=ProductionPlan.construction(construction,leach,storeSource==0?onHand:warehouse());
        else if(sky())plan=new ProductionPlan(skyBill.targets(),skyBill.fee(),leach,onHand);
        else if(ship())plan=ProductionPlan.ark(lots,amount,leach,onHand);
        else if(order()!=null)plan=new ProductionPlan(order(),amount,leach,onHand);
        else plan=new ProductionPlan(target,amount,recipe(),leach,onHand);
        if(teamRates)plan.estimate(grants);
        refresh();
    }
    private List<String> explain(Catalog.Process r,long n){
        var lines=new ArrayList<String>();
        lines.add("§6"+label("frontier:"+r.machine)+" §7· §f"+fmt(n)+" 批");
        String code=Technology.required(r);
        if(ResearchRules.NODES.containsKey(code))lines.add("§e需先完成研究 "+code+" "+ResearchRules.NODES.get(code).name()+(Technology.fixedOnly(r)?" · 须固定工艺":""));
        else if(!code.isBlank())lines.add("§c工艺已更新，旧记录无效");
        for(var a:r.inputs)if(r.retains(a))lines.add("§a  "+label(a.key)+" · 每台留 1 株，不消耗");
        for(var a:ProductionPlan.inputs(r))lines.add("§7  "+label(a.key)+"  "+qty(a.key,n*a.count));
        if(r.machine.equals("quench"))lines.add("§6下方熔岩源 · 不消耗");
        lines.add("§b合计产出");
        for(var a:ProductionPlan.products(r))lines.add("§f  "+label(a.key)+"  "+qty(a.key,n*a.count));
        var rate=ProductionPlan.rates(r,grants);
        if(teamRates){
            var improvement=Technology.improvement(r);
            String group=Technology.scale(r.machine);
            int level=ProductionPlan.tier(group,grants);
            lines.add("§b本队估算"+(grants.contains(improvement)?" · "+improvement:"")+(level==0?"":" · "+group+level)
                +" · "+rate.duration()+" 刻 · "+rate.watts()+" FE/t");
        }
        lines.add("§7"+fmt(n*rate.duration()*rate.watts())+" FE  ·  "+time(n*rate.duration()));
        return lines;
    }
    private static String requirement(Node node){
        var need=new ArrayList<>(node.requires());
        if(node.code().equals("D01")||node.code().equals("M1"))need.add("第一批已交");
        return need.isEmpty()?"可从这里开始":"前置 "+String.join(" + ",need);
    }
    private List<String> billHelp(Node node){
        if(node==null)return List.of("§6"+FieldPlan.title(),"只列这一步还要放的东西和图中新增的接线段数。","§7已接线请手动核对，预览不会扣料。");
        var lines=new ArrayList<String>();
        lines.add("§6"+label(node.id())+" · 第 "+node.chapter()+" 章");
        lines.add("§e"+requirement(node));
        for(String rest=node.effect();!rest.isEmpty();){
            String text=font.plainSubstrByWidth(rest,Math.max(40,Math.min(width-30,208)));
            if(text.isEmpty())break;
            lines.add(text);rest=rest.substring(text.length());
        }
        if(!node.witness().isBlank())lines.add("§b需出示 "+label(node.witness())+" · 不收走");
        if(!node.linked().isBlank())lines.add("§b样品进度与 "+node.linked()+" 共用");
        if(ResearchRules.PARENT.containsKey(node.code()))lines.add("§b已含在 "+ResearchRules.PARENT.get(node.code())+" · 只计一次");
        lines.add(unpaid?"§b已扣除本队交过的材料，含在制样品。":
            online()?"§7整单含已交部分，点「整单」看本队还需提交什么。":"§7进入世界后可查看本队进度。");
        return lines;
    }
    private String reserveNote(){
        return switch(study.node.code()){
            case "M0"->"先让任务书检查 6 根导线。留 4 根做线圈，另 2 根和 1 圆石交给试验台。";
            case "D01","M1"->"先让任务书检查 16 粗铁，再向任务书交 12 粗铁和 8 粗铜。已交就不用再留。";
            case "D02"->"解锁后留 2 个精车转子装进机器。M1 的 6 份基础样品只需检测一次。";
            case "D03"->"做装配台机身的材料另外留。煤放回炉子用，双轴夹座可重复使用。";
            case "D04"->"给换钻机留材料。有钻石可少备；联控板只要出示，不收走。";
            case "D07","D08"->"先给透平启动留 45 万 FE，沥青留给解锁聚变芯（D14）。";
            case "D10"->"山脊任务单独留料。";
            case "D11","D12","D13","D14"->"解锁星辉开采（D11）后就能提前做 D15 要的配电舱段，框架和母排分两条线做。";
            case "D15"->"解锁星辉开采（D11）后可提前做舱段。两台整形机配三窑约 27 分钟，配五窑约 16 分钟。";
            default->"先留出机身材料、回炉用的煤和燃料棒，富余的再分给别处。";
        };
    }
    private void billRows(){
        for(var row:plan.targets.entrySet()){
            String id=row.getKey();
            long total=row.getValue(),credit=plan.rowCredit.getOrDefault(id,0L),need=total-credit;
            long direct=study==null?0:study.goods.getOrDefault(id,0L);
            long feed=total-direct;
            var lines=new ArrayList<String>();
            lines.add("§6"+label(id)+"  × "+fmt(total));
            if(study!=null){
                lines.add("交货 "+direct+" · 做样品 "+feed+" · 建议留 "+study.reserve.getOrDefault(id,0L));
                if(direct>0)lines.add("§7只收成品，不能用折算的原料代交。");
            }else lines.add(id.equals("frontier:wire")?"每新接一段用 1 根，已接好的请自己扣掉。":"§7只算这一步能放的位置，实际放置要另外确认。");
            if(credit>0)lines.add("§a库存抵扣 "+credit+" · 还缺 "+need);
            long upstream=plan.used.getOrDefault(id,0L)-credit;
            if(upstream>0)lines.add("§7上游工序已用掉 "+upstream+" 件库存，这一行不再重复扣。");
            boolean drill=need>0&&OPTIONS.containsKey(id);
            if(drill)lines.add("§b点击看还要做多少 · 右键返回");
            String split=study==null?"施工":direct==0?"原料":feed==0?"交货":"合计";
            rows.add(new Row(id,split+" "+label(id),need==0?"已备齐":credit>0?"缺 "+need:qty(id,total),drill?id:null,need,lines));
            if(id.equals("frontier:power_bay"))bayInputs();
        }
        if(study==null)return;
        var keep=new ArrayList<>(List.of("§6主线留料 · 不算进交货和总数"));
        for(var e:study.reserve.entrySet())keep.add(label(e.getKey())+"  × "+e.getValue());
        keep.add("§7"+reserveNote());
        rows.add(new Row("frontier:industrial_crate","主线留料","查看建议",null,0,keep));
        if(!study.node.witness().isBlank()){
            var id=study.node.witness();
            rows.add(new Row(id,label(id),"只需出示",null,0,List.of("§b"+label(id),"带着实物检查一次就行，不会收走。")));
        }
        for(String id:study.equipment)rows.add(new Row(id,label(id),"安装一次",null,0,List.of("§b"+label(id),"装一次可一直用。首次安装的材料要另外备。")));
        study.samples.forEach((key,n)->{
            var s=ResearchRules.SAMPLES.get(key);
            String owner=study.node.owner(key).code();
            rows.add(new Row(s.id(),"自动检测 "+s.name(),qty(s.id(),n),null,n,List.of("§6"+s.name()+" · "+owner,
                "每份用 "+label(s.first())+" × "+s.a()+" + "+label(s.second())+" × "+s.b(),
                s.power()==0?"提交原料后自动压印，不用电。":"自动制样 "+s.make()+" 刻 · 检测 "+s.read()+" 刻 · "+s.power()+" FE/t",
                unpaid?"§7含正在检测的份数。只需补交清单里的材料。":"§7试验台会处理样品，直接提交原料即可。")));
        });
        var info=billHelp(study.node);
        info.add("§b"+benchMode()+" "+time(study.ticks)+" · "+fmt(study.fee)+" FE");
        String duration=study.ticks>0?time(study.ticks):!study.samples.isEmpty()?"自动压印":
            study.goods.isEmpty()?"无需备料":"只需交货";
        rows.add(new Row("frontier:trial_bench","试验台",duration,null,0,info));
    }
    private String benchMode(){return study.lanes==1?"单份":study.lanes+" 份同做";}
    private void bayInputs(){
        String bay="frontier:power_bay",frame="frontier:load_frame";
        for(String id:List.of(frame,"frontier:wound_bus","frontier:iron_plate")){
            String line=id.equals("frontier:iron_plate")?frame:bay;
            long n=plan.lineInput(line,id);
            if(n==0)continue;
            rows.add(new Row(id,(line.equals(frame)?"框架用 ":"配套 ")+label(id),qty(id,n),id,n,List.of("§6"+label(line)+" 用 "+label(id)+" × "+fmt(n),
                "配套用量已含在工序里，别重复备料。","§7点开按这项用量单独估算，不计现有库存。")));
        }
    }
    private void copyBill(){
        // Copy public base requirements only. Never include player's inventory or paid progress.
        var out=new StringBuilder(projection()?FieldPlan.title():label(target));
        if(this.study!=null){
            var study=new Study(this.study.node,this.study.throughLast,Map.of());
            if(study.throughLast)out.append(" 到本组最高级");
            out.append("\n按整单计算，没扣库存和已交的部分");
            study.targets().forEach((id,n)->out.append("\n提交 ").append(label(id)).append(" × ").append(n));
            study.samples.forEach((key,n)->out.append("\n试验台自动检测 ").append(ResearchRules.SAMPLES.get(key).name()).append(" × ").append(n));
            study.reserve.forEach((id,n)->out.append("\n另留 ").append(label(id)).append(" × ").append(n));
            if(!study.node.witness().isEmpty())out.append("\n出示 ").append(label(study.node.witness()));
            for(String id:study.equipment)out.append("\n安装 ").append(label(id));
        }else construction.forEach((id,n)->out.append("\n").append(label(id)).append(" × ").append(n));
        minecraft.keyboardHandler.setClipboard(out.toString());
        copiedUntil=net.minecraft.Util.getMillis()+1400;
    }
    private void refresh(){
        rows.clear();start=0;peak=0;
        if(trail.isEmpty()&&!sky()&&!bill())last=selection();
        layout=new Layout(lane,wide,h,ship(),tab==MANIFEST);
        rowsVisible=bill()?Math.max(1,(layout.rowSpace()-15)/layout.stride()):layout.visibleRows();
        details=new InventoryScroll(lane+wide-8,y+90,rowsVisible*layout.stride(),rowsVisible);
        long span=period();
        if(order()!=null)peak+=order().energy()/Charter.PERIOD;
        if(sky())peak+=Math.ceilDiv(plan.deliveryEnergy,span);
        if(study!=null)peak+=Math.ceilDiv(study.ticks,span)*study.power;
        for(var e:plan.loads.entrySet())peak+=Math.ceilDiv(e.getValue(),span)*e.getKey().watts();
        if(tab==0)for(var job:plan.jobs.keySet())for(var a:job.inputs)if(job.retains(a)){
            long units=0;
            for(var e:plan.loads.entrySet())if(e.getKey().machine().equals(job.machine))
                units+=Math.ceilDiv(e.getValue(),span);
            rows.add(new Row(a.key,label(a.key),"留种 × "+fmt(units),null,0,
                List.of("§a"+label(a.key)+" · 每台 1 株","可随时取回，取走后下批需补种。")));
        }
        switch(tab){
            case 0->plan.raw.forEach((id,n)->{
                String note=ORES.containsKey(id)?(ORES.get(id).required==dev.frontier.field.Seam.Tool.TURBO?
                    "普通品位 · 涡轮钻机 · "+Technology.drillRequired(true,ORES.get(id)):"普通品位 · 可用地脉钻机"):id.equals(WATER)?"取水泵 · 正下方需要水源":id.equals("minecraft:cobblestone")?"可用淬石床自动供应，电和水另算。":"不在本规划内：自己采集，或接原版生产线";
                if(id.equals("frontier:fertilizer"))note="2 硫磺和 1 骨粉合成 2 份。堆肥桶可产骨粉。";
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
                    "工时 "+time(ticks)+"  /  "+periodName(),
                    "建议至少 "+fmt(units)+" 台，合计 "+fmt(power)+" FE/t",
                    "§7同一种机器的工时加在一起算，换工艺还要另花时间。",
                    "§7产线按工序独立布置时，可能需要更多设备。")));
            });
            case 3->{
                plan.spare.forEach((id,n)->rows.add(new Row(id,label(id),qty(id,n),null,n,List.of("§b结余 · "+label(id),"整批做完后多出来的部分（含副产物）。"))));
                plan.used.forEach((id,n)->rows.add(new Row(id,creditLabel()+" · "+label(id),qty(id,n),null,n,List.of("§6已抵扣 · "+label(id),
                    storeSource==0?"仅按背包内普通物品估算，不移动物品。":projection()?"仅按有施工权限的材料估算，不会预订或扣除。":"按允许交货的数量估算，不会预订或扣除。"))));
            }
            case MANIFEST->{if(bill())billRows();else if(bay())bayInputs();else partsRows();}
        }
        if(tab==2&&study!=null&&study.ticks>0){
            rows.add(new Row("frontier:trial_bench","试验台","× "+Math.ceilDiv(study.ticks,span),null,0,
                List.of("§6做样品和检测 · "+time(study.ticks),benchMode()+" · 峰值 "+study.power+" FE/t",
                    "§7按计划时长估算，没算接传送带和等料的时间。")));
        }
        if(tab==2&&(!plan.loads.isEmpty()||study!=null&&study.ticks>0)){
            if(study!=null&&(plan.loads.isEmpty()||study.ticks>Collections.max(plan.loads.values()))){
                rows.addFirst(new Row("frontier:trial_bench","建议先加试验台",time(study.ticks),null,0,
                    List.of("§6单台"+benchMode()+"最忙 · 试验台","按不断料估算做样和检测时间。")));
                return;
            }
            var busiest=Collections.max(plan.loads.entrySet(),Map.Entry.comparingByValue());
            String id="frontier:"+busiest.getKey().machine();
            String name=busiest.getKey().source().isBlank()?label(id):label(busiest.getKey().source());
            rows.addFirst(new Row(id,"建议先加 "+name,time(busiest.getValue()),null,0,List.of("§6单机最忙 · "+name,
                "目标时长 "+periodName()+" · 预计需 "+Math.ceilDiv(busiest.getValue(),span)+" 台",
                "§7普通品位，假设每道工序各一台。","§7先检查缺料、断电和出口堵塞。")));
        }
    }
    private void select(String id,long n,boolean drill){
        var job=drill?plan.plannedRecipe(id):null;
        if(drill)trail.push(selection());else{trail.clear();paced=ORDERS.containsKey(id);storeSource=0;}
        target=id;option=-1;amount=Math.clamp(n,1L,8_000_000_000L);
        if(job!=null&&job!=preferred(id,leach))option=OPTIONS.get(id).indexOf(job);
        lots=ARK_LOTS;tab=drill?1:STUDIES.containsKey(id)||projection()||bay()?MANIFEST:0;rebuild();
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
        dev.frontier.client.FrontierUi.button(g,left,top,size,16,active?2:(hover?1:0));
        center(g,s,left+size/2,top+4,active?SEA:LIGHT);
        if(hover&&help.length>0)tip=List.of(help);
    }
    private void teamChip(GuiGraphics g,int mx,int my,int left,int top,String label,boolean active,String... help){
        if(teamReady()){chip(g,mx,my,left,top,36,label,active,help);return;}
        dev.frontier.client.FrontierUi.button(g,left,top,36,16,0);
        center(g,label,left+18,top+4,SOFT);
        if(inside(mx,my,left,top,36,16))tip=List.of("§7还没读到本队数据，暂时不能切换。",help[0]);
    }
    // Page selectors keep their underline even while hovered. Stepper controls
    // share the width of the old click targets and never look selected.
    private void tabButton(GuiGraphics g,int mx,int my,int l,int t,int size,String title,boolean selected,String... help){
        boolean hover=inside(mx,my,l,t,size,16);
        dev.frontier.client.FrontierUi.button(g,l,t,size,16,selected?2:(hover?1:0));
        if(selected)box(g,l+2,t+14,size-4,2,SEA);
        center(g,title,l+size/2,t+3,selected?LIGHT:hover?SEA:SOFT);
        if(hover&&help.length>0)tip=List.of(help);
    }
    private void amountButton(GuiGraphics g,int mx,int my,int l,int t,String label,String help){
        boolean hover=inside(mx,my,l,t,16,16);
        FrontierUi.button(g,l,t,16,16,hover?1:0);
        center(g,label,l+8,t+4,hover?GOLD:LIGHT);
        if(hover)tip=List.of(help);
    }
    private long limit(){
        return order()!=null?order().rounds():!trail.isEmpty()?8_000_000_000L:FLUIDS.contains(target)?100_000_000L:4096L;
    }
    private void beginQuantity(){
        quantity=FrontierWidgets.field(font,lane+wide-70,y+29,70,16,Component.literal("目标数量"));
        quantity.setMaxLength(10);
        quantity.setFilter(value->value.chars().allMatch(c->c>='0'&&c<='9'));
        quantity.setValue(Long.toString(amount));
        addRenderableWidget(quantity);
        setFocused(quantity);
        quantity.setHighlightPos(0);
    }
    private void endQuantity(boolean commit){
        String raw=quantity.getValue();
        setFocused(null);
        removeWidget(quantity);
        quantity=null;
        if(commit&&!raw.isEmpty()){
            long wanted=Math.clamp(Long.parseLong(raw),1L,limit());
            if(wanted!=amount){amount=wanted;rebuild();}
        }
    }
    private void syncBars(){
        goals.rows(products.size());
        if(goals.first()!=offset)goals.reset(offset);
        details.rows(rows.size());
        if(details.first()!=start)details.reset(start);
    }
    private void lotButtons(GuiGraphics g,int mx,int my){
        int left=layout.lotLeft(),size=layout.lotWidth();
        if(left-lane-layout.navWidth()>32)right(g,"备货",left-6,y+8,SOFT);
        for(int i=0;i<4;i++){
            int n=i==0?ARK_LOTS:i;
            chip(g,mx,my,left+i*size,y+4,size-1,lotLabel(n),lots==n,
                i==0?"整船 · 包含最终总装":"按 "+n+" 轮的六种配件合并备料",
                i==0?"选 1/4、2/4、3/4 可分批备配件。":"一轮是整船所需配件的四分之一。",
                i==0?"§7每艘另计发射用电。":"§7用加减号调份数，总装水电另算。");
        }
    }
    private boolean online(){return minecraft.player!=null&&minecraft.level!=null&&minecraft.getConnection()!=null;}
    private int stockY(){return y+h-21;}
    /** Send a public catalog choice, never an inventory-derived child quantity. */
    private PlanArchive.Spec archiveSpec(){
        if(!trail.isEmpty()||projection())return PlanArchive.VIEW;
        if(sky())return PlanArchive.Spec.sky(skyBill,leach);
        if(study!=null)return new PlanArchive.Spec(PlanArchive.STUDY,ResearchRules.ALL.indexOf(study.node),
            study.throughLast?1:0,1,leach,false);
        if(order()!=null)return new PlanArchive.Spec(PlanArchive.CONTRACT,Charter.ALL.indexOf(order()),0,(int)amount,leach,false);
        if(ship())return new PlanArchive.Spec(PlanArchive.SHIP,0,lots,(int)amount,leach,!parts());
        return new PlanArchive.Spec(PlanArchive.PRODUCT,PlanArchive.PRODUCTS.indexOf(target),
            OPTIONS.get(target).indexOf(recipe()),(int)amount,leach,true);
    }
    private void list(int mode){
        trail.clear();paced=orderList=mode==1;studyList=mode==2;
        filter.setValue("");filter("");
        String id=products.getFirst();
        select(id,orderList?ORDERS.get(id).rounds():1,false);
    }
    private String shortcut;
    // A narrow search usually leaves room under the selected order. Keep the
    // prerequisites and the same reserve note as the manifest in view there.
    private void studyHint(GuiGraphics g){
        if(study==null||!studyList||products.size()>=visible||!products.contains(target))return;
        int top=y+56+products.size()*20,space=stockY()-top-3;
        if(space<44)return;
        int left=x+12,width=aside-23;
        box(g,left,top,width,1,EDGE);
        text(g,"备料提示",left,top+7,SEA);
        int cursor=top+20;
        for(String note:List.of(requirement(study.node),reserveNote(),"到试验台点「提交研究材料」。")){
            var lines=font.split(Component.literal(note),width);
            if(cursor+11*lines.size()>top+space)break;
            for(var line:lines){
                g.drawString(font,line,left,cursor,SOFT,false);
                cursor+=11;
            }
            cursor+=4;
        }
    }
    private void searchHint(GuiGraphics g,int mx,int my){
        if(shortcut==null)return;
        boolean research=STUDIES.containsKey(shortcut);
        boolean vault=shortcut.equals("frontier:upload_port");
        g.renderItem(icon(shortcut),x+11,y+76);
        String caption=research?label(shortcut):icon(shortcut).getHoverName().getString();
        text(g,font.plainSubstrByWidth(caption,aside-36),x+30,y+80,GOLD);
        chip(g,mx,my,x+9,y+98,aside-17,research?"查看备料":!online()?"进世界查":vault?"材料仓":"查 JEI",false,
            research?"看研究要交什么、要用多少原料":!online()?"进入世界后可查询":vault?"入仓与解锁条件":"看配方和用途（不设为生产目标）");
        if(!research&&inside(mx,my,x+8,y+75,aside-15,40))pointed=shortcut;
    }
    @Override public void render(GuiGraphics g,int mx,int my,float partial){
        tip=null;pointed=null;
        if(entryX==Integer.MIN_VALUE){entryX=mx;entryY=my;}
        if(mx!=entryX||my!=entryY)moved=true;
        if(minecraft.level==null)Landing.backdrop(g,width,height);
        g.fill(0,0,width,height,0x99041218);
        dev.frontier.client.FrontierUi.panel(g,x,y,w,h);
        dev.frontier.client.FrontierUi.header(g,x+2,y+2,w-4,21);
        dev.frontier.client.FrontierUi.card(g,x+3,y+24,aside-3,h-27);
        String code=researchCode();
        if(online()){
            chip(g,mx,my,x+5,y+4,27,"科研",false,"查看本队科研 "+code,
                "到试验台选择研究，点「提交研究材料」。");
            chip(g,mx,my,x+33,y+4,37,"材料仓",false,"打开材料仓",
                "D01 开放个人储备和合成，完成 M1 可开公仓。");
        }
        int billX=online()?71:6;
        tabButton(g,mx,my,x+billX,y+4,aside-billX+2,"备料",studyList,"查研究样品、主线留料或当前投影",
            "§7可按代号、名称或材料搜索。");
        tabButton(g,mx,my,x+aside-39,stockY(),35,"天穹",sky(),"八个港口全部备货 · 含 24 轮联试","§7不含联运凭证和基建。");
        if(online())tabButton(g,mx,my,x+aside-76,stockY(),35,"快照",false,"备料清单存档（S3）· 本队可存 8 份",
            "成员可比较，管理员可保存，每张最多 40 项。","§7科研含已交，不计背包或仓库，不代交。");
        if(!trail.isEmpty())chip(g,mx,my,lane,y+4,57,"< 返回",true);
        else{
            tabButton(g,mx,my,lane,y+4,layout.orderLeft()-2,"产物",!orderList&&!sky()&&!studyList,"显示可生产的物品和流体");
            tabButton(g,mx,my,lane+layout.orderLeft(),y+4,layout.navWidth()-layout.orderLeft(),"联运合同",orderList,"把每份合同作为一张备料单，合并共同原料。","§7可在联运验收台直接打开整单规划。");
            if(layout.hasLots())lotButtons(g,mx,my);
        }
        chip(g,mx,my,x+w-26,y+4,19,"×",false,"关闭 · Esc / "+minecraft.options.keyInventory.getTranslatedKeyMessage().getString());
        syncBars();
        filter.render(g,mx,my,partial);
        for(int i=0;i<visible&&i+offset<products.size();i++){
            int top=y+51+i*20;
            var id=products.get(offset+i);boolean chosen=id.equals(target);
            boolean hover=!goals.dragging()&&inside(mx,my,x+7,top,aside-17,19);
            if(chosen||hover)box(g,x+7,top,aside-17,19,hover?HOVER:PLATE);
            if(chosen)box(g,x+7,top,2,19,GOLD);
            g.renderItem(icon(id),x+11,top+1);
            Charter order=ORDERS.get(id);
            String caption=order==null?label(id):order.title()+"  ·  "+order.rounds()+" 轮";
            text(g,font.plainSubstrByWidth(caption,aside-41),x+30,top+5,chosen?GOLD:LIGHT);
            if(hover){
                if(!studyList)pointed=id;
                tip=studyList?billHelp(STUDIES.get(id)):order==null?List.of(label(id),"§7"+OPTIONS.get(id).size()+" 条可选工艺"):invoice(order,order.rounds());
            }
        }
        if(products.isEmpty())text(g,studyList?"无匹配清单":orderList?"无匹配合同":"无匹配产物",x+12,y+59,SOFT);
        searchHint(g,mx,my);
        studyHint(g);
        if(products.size()>visible)goals.draw(g,mx,my);
        String total=(studyList?"备料 ":orderList?"合同 ":"产物 ")+products.size();
        if(font.width(total)>aside-85)total=Integer.toString(products.size());
        text(g,total,x+6,y+h-16,SOFT);
        g.renderItem(icon(target),lane,y+29);
        Charter order=order();
        String goal=sky()?skyBill.title():parts()?"方舟备件 "+lotLabel(lots)
            :order==null?label(target)+(FLUIDS.contains(target)?" (mB)":""):order.title()+" · 合同轮数";
        text(g,font.plainSubstrByWidth(goal,wide-(study!=null?102:sky()||bill()?65:92)),lane+20,y+33,GOLD);
        if(inside(mx,my,lane,y+28,wide-(bill()?43:72),18)){
            if(!bill())pointed=target;
            tip=bill()?billHelp(STUDIES.get(target)):sky()?skyHelp():ship()?shipHelp():order==null?explain(recipe(),1):invoice(order,amount);
        }
        int end=lane+wide;
        if(bill()){
            if(study!=null&&online())teamChip(g,mx,my,end-78,y+29,unpaid?"待交":"整单",unpaid,
                "切换整单和本队待交清单。","待交会扣除已交货物、已投原料和在制样品。",
                "§7共用检测只算一次。机时按未完成的整份样品估算。");
            chip(g,mx,my,end-40,y+29,40,net.minecraft.Util.getMillis()<copiedUntil?"已复制":"复制",false,
                "复制整单（含已交，不扣背包和仓库）");
        }else if(sky()){
            right(g,skyBill.net()?"净用量":"总用量",end-3,y+33,SEA);
            if(inside(mx,my,lane,y+28,wide,18))tip=skyHelp();
        }else if(quantity!=null){
            quantity.render(g,mx,my,partial);
            if(quantity.isMouseOver(mx,my))tip=List.of("输入 1–"+fmt(limit())+"，回车确定，Esc 取消");
        }else{
            amountButton(g,mx,my,end-70,y+29,"−",order!=null?"少算一轮，最低一轮":FLUIDS.contains(target)?"减少 100 mB · Shift 一桶 · Ctrl 八桶":"减少目标量 · Shift 每次 16");
            boolean over=inside(mx,my,end-54,y+29,38,16);
            FrontierUi.well(g,end-53,y+29,36,16);
            center(g,scale(amount),end-35,y+33,over?SEA:LIGHT);
            if(over)tip=List.of("§6"+label(target)+"  "+qty(target,amount),"点击直接输入 1–"+fmt(limit()));
            amountButton(g,mx,my,end-16,y+29,"+",order!=null?"多算一轮，最多整份合同":FLUIDS.contains(target)?"增加 100 mB · Shift 一桶 · Ctrl 八桶":"增加目标量 · Shift 每次 16");
        }
        int col=wide/4;
        var opts=OPTIONS.get(target);
        if(bill())chip(g,mx,my,lane,y+49,col-2,study!=null&&study.throughLast?"算到满级":"清单",tab==MANIFEST,
            "列出本次备料 · 点可生产材料展开",study!=null&&study.node.scale()?"再点一次，切换只算这一级或算到满级":"右键返回上层");
        else if(sky())chip(g,mx,my,lane,y+49,col-2,"交付单",tab==MANIFEST,"列出合并后的港口用量","单击有工艺的材料可展开。");
        else if(bay())chip(g,mx,my,lane,y+49,col-2,"备件",tab==MANIFEST,"列出框架、母排，以及框架线要用的铁板","§7解锁 D11 可提前做；D15 只收做好的配电舱段。");
        else if(ship())chip(g,mx,my,lane,y+49,col-2,"配件单",tab==MANIFEST,
            "按 H 看图解第 16 节，从北往南分装。","点击列出六种配件，再点一行展开。","§7右键返回。可以让队员各负责一种。");
        else if(order!=null)chip(g,mx,my,lane,y+49,col-2,amount==order.rounds()?"整单":amount==1?"一轮":amount+"轮",true,
            "单击切换一轮与整单","上方加减按钮调节轮数。","§7悬停名称查看合计交付清单。");
        else if(opts.size()==1)center(g,"单工艺",lane+(col-2)/2,y+53,SOFT);
        else chip(g,mx,my,lane,y+49,col-2,(opts.indexOf(recipe())+1)+" / "+opts.size(),false,
            "目标工艺 · 单击切换","悬停上方产物查看单批配方。");
        chip(g,mx,my,lane+col,y+49,col-2,leach?"盐浸":"干炼",leach,"切换上游铁、铜、金的冶炼方式","§7干炼直接放进电热窑；盐浸加盐水和石墨，产量更高。");
        if(trail.isEmpty()&&online())chip(g,mx,my,lane+2*col,y+49,col-2,creditLabel(),useInventory||storeSource!=0,
            canEstimateStore(1)?"切换背包和有可用材料的仓库":"用背包普通物品抵扣需求，包括成品",
            storeSource==0?"§7不消耗物品，改名等特殊物品不计入。":projection()?"§7仅抵投影施工材料和导线，不抵上游用料。":"§7仓库可抵交货和检测原料，不抵上游用料。",
            storeSource==0?"§7未计仓库。":"§7核对时刻（游戏刻） "+checkedAt+" · 不预订，不扣除。");
        else center(g,trail.isEmpty()?"总用量":"净生产",lane+2*col+(col-2)/2,y+53,SOFT);
        chip(g,mx,my,lane+3*col,y+49,wide-3*col,paced?"准点":MINUTES[horizon]+"分",paced,
            "按 "+periodName()+" 估算备货产能",paced?"每轮限时 30 秒，要按时送到。先备好第一轮。":"单击切换计划时长。",
            "§7没算建设、运输、开机延迟和供电波动。");
        for(int i=0;i<4;i++){
            int size=i==3?wide-3*col:col-2;
            tabButton(g,mx,my,lane+i*col,y+70,size,TABS[i],tab==i,TAB_HELP[i]);
        }
        int stride=layout.stride();
        for(int i=0;i<rowsVisible&&start+i<rows.size();i++){
            Row r=rows.get(start+i);int top=y+90+i*stride,baseline=top+(stride-9)/2;
            boolean hover=!details.dragging()&&inside(mx,my,lane,top,wide-9,stride-1);
            box(g,lane,top,wide-9,stride-1,hover?HOVER:i%2==0?BASE:INK);
            if(stride<19)center(g,Integer.toString(start+i+1),lane+10,baseline,GOLD);
            else g.renderItem(icon(r.icon),lane+2,top+1);
            text(g,font.plainSubstrByWidth(r.label,wide-39-font.width(r.right)),lane+23,baseline,LIGHT);
            right(g,r.right,end-10,baseline,SEA);
            if(hover){tip=r.detail;pointed=r.icon;}
        }
        if(rows.isEmpty())text(g,switch(tab){
            case 1->"本批无需工业加工";case 2->"本批无需设备";case 3->"本批没有结余或抵扣";
            default->"本批无需另备原料";
        },lane+5,y+98,SOFT);
        if(rows.size()>rowsVisible)details.draw(g,mx,my);
        int foot=y+h-37;
        if(ship()||bill()){
            String note=projection()?"投影 · 每段 1 根线 · "+(storeSource==0?"未计仓库":creditLabel()+"估算"):bill()?
                ((unpaid?"本队待交":"整单含已交")+" · "+(storeSource==0?"未计仓库":creditLabel()+"估算")):shipNote();
            text(g,font.plainSubstrByWidth(note,wide-3),lane+1,foot-13,parts()||bill()?SEA:SOFT);
            if(inside(mx,my,lane,foot-16,wide,15))tip=bill()?billHelp(STUDIES.get(target)):shipHelp();
        }
        box(g,lane,foot,wide,1,EDGE);
        text(g,"总电耗 "+scale(plan.energy+plan.deliveryEnergy)+" FE",lane+1,foot+6,GOLD);
        right(g,(wide<240?"机时 ":"累计机时 ")+time(plan.machineTicks+(study==null?0:study.ticks)),end-1,foot+6,SOFT);
        String watts=scale(peak)+" FE/t";
        text(g,(font.width("满负载 "+watts)<wide-98?"满负载 ":"")+watts,lane+1,foot+20,SEA);
        right(g,(rows.isEmpty()?0:start+1)+"–"+Math.min(rows.size(),start+rowsVisible)+" / "+rows.size(),end-1,foot+20,SOFT);
        if(inside(mx,my,lane,foot,wide,34)){
            var bill=new ArrayList<>(List.of("§6估算用电 "+fmt(plan.energy+plan.deliveryEnergy)+" FE",
                "加工 "+fmt(plan.machineEnergy)+" FE · "+time(plan.machineTicks),"采掘与取水 "+fmt(plan.energy-plan.machineEnergy)+" FE · "+time(plan.sourceTicks)));
            if(order!=null)bill.add("§b验收 "+fmt(plan.deliveryEnergy)+" FE · 同时交电需留 "+fmt(order.energy()/Charter.PERIOD)+" FE/t");
            if(sky())bill.add("§b交付 "+fmt(plan.deliveryEnergy)+" FE · 没有时限的部分按计划时长平均分");
            if(study!=null)bill.add("§b试验台 "+fmt(study.fee)+" FE · "+benchMode()+" "+time(study.ticks));
            if(parts())bill.add("§b备件不含最后总装与总装用水。");
            bill.add("功率按 "+periodName()+" 的设备数全部开机估算");
            bill.add("§7时间为各机器累计工时，可并行。");
            bill.add("§7没算基建、远距离中继、外部供料和发射场。");
            if(teamRates)bill.add("§b按本队已解锁改良和最高级估算，没查机器实际级别。");
            bill.add("§7按普通品位、原速、无模块计算。");tip=bill;
        }
        if(online())teamChip(g,mx,my,end-94,foot+16,teamRates?"本队":"基础",teamRates,
            "切换基础和本队估算（没查机器实际级别）","按本队可用改良和最高级别估算。",
            "试验台按最多份同做算，钻机算上 B3 省电，都不装模块。",
            "§7只估算时间和电耗，不检查能不能开工。");
        if(tip!=null&&moved)g.renderComponentTooltip(font,tip.stream().map(s->(Component)Component.literal(s)).toList(),mx,my);
    }
    @Override public boolean mouseScrolled(double mx,double my,double h,double v){
        syncBars();
        if(mx<lane){goals.wheel(v*2);offset=goals.first();}
        else{details.wheel(v*2);start=details.first();}
        return true;
    }
    @Override public boolean mouseDragged(double mx,double my,int button,double dx,double dy){
        if(button==0&&goals.dragging()){goals.drag(my);offset=goals.first();return true;}
        if(button==0&&details.dragging()){details.drag(my);start=details.first();return true;}
        return super.mouseDragged(mx,my,button,dx,dy);
    }
    @Override public boolean mouseReleased(double mx,double my,int button){
        if(button==0&&(goals.dragging()||details.dragging())){
            goals.release();details.release();return true;
        }
        return super.mouseReleased(mx,my,button);
    }
    private void finishEditing(){
        if(filter.isFocused())filter.setHighlightPos(filter.getCursorPosition());
        setFocused(null);
    }
    @Override public boolean mouseClicked(double mx,double my,int button){
        if(quantity!=null){
            if(quantity.isMouseOver(mx,my))return button!=0||super.mouseClicked(mx,my,button);
            endQuantity(true);
        }
        if(filter.isMouseOver(mx,my)){
            if(button==1){filter.setValue("");setFocused(filter);return true;}
            return super.mouseClicked(mx,my,button);
        }
        finishEditing();
        if(button==1&&!trail.isEmpty()){pop();return true;}
        if(button!=0)return super.mouseClicked(mx,my,button);
        syncBars();
        if(products.size()>visible&&goals.press(mx,my)){offset=goals.first();return true;}
        if(rows.size()>rowsVisible&&details.press(mx,my)){start=details.first();return true;}
        if(inside(mx,my,x+w-26,y+4,19,16)){onClose();return true;}
        if(online()&&inside(mx,my,x+5,y+4,27,16)){
            ResearchClient.open(researchCode());
            return true;
        }
        if(online()&&inside(mx,my,x+33,y+4,37,16)){
            VaultClient.open();
            return true;
        }
        int billX=online()?71:6;
        if(inside(mx,my,x+billX,y+4,aside-billX+2,16)){list(2);return true;}
        if(online()&&inside(mx,my,x+aside-76,stockY(),35,16)){
            minecraft.setScreen(new PlanArchiveScreen(this,archiveSpec()));
            return true;
        }
        if(inside(mx,my,x+aside-39,stockY(),35,16)){
            storeSource=0;
            skyBill=SkyBill.complete();target=SkyBill.KEY;amount=1;option=-1;studyList=orderList=paced=false;
            trail.clear();filter.setValue("");filter("");tab=MANIFEST;rebuild();return true;
        }
        if(products.isEmpty()&&shortcut!=null&&inside(mx,my,x+9,y+98,aside-17,16)){
            if(STUDIES.containsKey(shortcut)){
                String id=shortcut;studyList=true;orderList=false;
                filter.setValue(STUDIES.get(id).code());filter(filter.getValue());select(id,1,false);
            }else if(shortcut.equals("frontier:upload_port")&&online())VaultClient.open();
            else showRecipe(shortcut,false);
            return true;
        }
        if(inside(mx,my,lane,y+4,57,16)&&!trail.isEmpty()){pop();return true;}
        int picked=layout.lotAt(mx);
        if(trail.isEmpty()&&picked>0&&my>=y+4&&my<y+20){
            lots=picked;
            rebuild();return true;
        }
        if(trail.isEmpty()&&inside(mx,my,lane,y+4,layout.navWidth(),16)){
            boolean contract=mx>=lane+layout.orderLeft();
            if(orderList!=contract||sky()||studyList)list(contract?1:0);
            return true;
        }
        if(inside(mx,my,x+7,y+51,aside-17,visible*20)){
            int idx=offset+(int)((my-y-51)/20);
            if(idx<products.size()){
                String id=products.get(idx);select(id,orderList?ORDERS.get(id).rounds():FLUIDS.contains(id)?1000:1,false);
            }
            return true;
        }
        if(mx<lane||mx>=lane+wide)return false;
        int col=Math.min(3,(int)(mx-lane)/(wide/4));
        if(study!=null&&inside(mx,my,lane+wide-78,y+29,36,16)){
            if(teamReady()){unpaid=!unpaid;rebuild();}
            return true;
        }
        if(inside(mx,my,lane+wide-94,y+h-21,36,16)){
            if(teamReady()){teamRates=!teamRates;rebuild();}
            return true;
        }
        if(bill()&&inside(mx,my,lane+wide-40,y+29,40,16)){copyBill();return true;}
        if(!bill()&&!sky()&&inside(mx,my,lane+wide-70,y+29,70,16)){
            if(inside(mx,my,lane+wide-54,y+29,38,16)){beginQuantity();return true;}
            int delta=hasShiftDown()?16:1;
            if(FLUIDS.contains(target))delta=hasControlDown()?8000:hasShiftDown()?1000:100;
            if(mx<lane+wide-54)amount=Math.max(1,amount-delta);
            if(mx>=lane+wide-16)amount=Math.min(limit(),amount+delta);
            rebuild();return true;
        }
        if(inside(mx,my,lane,y+49,wide,16)){
            switch(col){
                case 0->{
                    if(bill()){
                        if(tab==MANIFEST&&study!=null&&study.node.scale())option=option==1?-1:1;
                        tab=MANIFEST;
                    }else if(ship()||sky()||bay())tab=tab==MANIFEST?0:MANIFEST;
                    else if(order()!=null)amount=amount==order().rounds()?1:order().rounds();
                    else{var list=OPTIONS.get(target);if(list.size()==1)return true;option=(list.indexOf(recipe())+1)%list.size();}
                }
                case 1->leach=!leach;
                case 2->{
                    if(!trail.isEmpty()||!online())return true;
                    if(!useInventory&&storeSource==0)useInventory=true;
                    else{
                        useInventory=false;
                        int next=storeSource+1;
                        while(next<=2&&warehouse(next).isEmpty())next++;
                        storeSource=next<=2?next:0;
                    }
                }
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
        if(inside(mx,my,lane,y+90,wide-9,rowsVisible*layout.stride())){
            int idx=start+(int)((my-y-90)/layout.stride());
            if(idx<rows.size()){
                Row row=rows.get(idx);
                if(row.target!=null&&!row.target.equals(target))select(row.target,row.demand,true);
            }
            return true;
        }
        return false;
    }
    private boolean showRecipe(String id,boolean uses){
        if(id==null||lookup==null||!online())return false;
        if(FLUIDS.contains(id))lookup.accept(new FluidStack(BuiltInRegistries.FLUID.get(ResourceLocation.parse(id)),1000),uses);
        else if(!icon(id).isEmpty())lookup.accept(icon(id),uses);
        return true;
    }
    static boolean closes(net.minecraft.client.KeyMapping binding,int key,int scan,int mods){
        if(binding.isUnbound()||!binding.matches(key,scan))return false;
        return switch(binding.getKeyModifier()){
            case NONE->true;
            case SHIFT->(mods&GLFW.GLFW_MOD_SHIFT)!=0;
            case ALT->(mods&GLFW.GLFW_MOD_ALT)!=0;
            case CONTROL->(mods&(net.minecraft.client.Minecraft.ON_OSX?GLFW.GLFW_MOD_SUPER:GLFW.GLFW_MOD_CONTROL))!=0;
        };
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(quantity!=null){
            if(key==GLFW.GLFW_KEY_ESCAPE)endQuantity(false);
            else if(key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER||key==GLFW.GLFW_KEY_TAB)endQuantity(true);
            else quantity.keyPressed(key,scan,mods);
            return true;
        }
        if(filter.isFocused()){
            if(key==GLFW.GLFW_KEY_ESCAPE||key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER){
                finishEditing();return true;
            }
            return super.keyPressed(key,scan,mods);
        }
        if(key==GLFW.GLFW_KEY_ESCAPE&&!trail.isEmpty()){pop();return true;}
        if(closes(IndustryClient.PLAN,key,scan,mods)||closes(minecraft.options.keyInventory,key,scan,mods)){
            onClose();return true;
        }
        if(pointed!=null&&lookupKey!=null){
            Boolean uses=lookupKey.apply(key,scan);
            if(uses!=null&&showRecipe(pointed,uses))return true;
        }
        return super.keyPressed(key,scan,mods);
    }
}
