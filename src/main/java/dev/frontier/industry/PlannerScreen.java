package dev.frontier.industry;

import dev.frontier.client.FrontierWidgets;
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
    private static final int[] MINUTES={15,30,60,120,240,480};
    private static final List<String> FIRST=List.of(ARK,"frontier:frame","frontier:control_board","frontier:motor",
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
    private boolean bay(){return "frontier:power_bay".equals(target);}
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
        if(id.equals(PROJECTION))return "投影备料";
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
        if(editing&&getFocused()==null&&children().contains(filter))setFocused(filter);
    }
    @Override protected void init(){
        entryX=Integer.MIN_VALUE;moved=false;
        w=Math.min(524,width-10);h=Math.min(332,height-10);
        x=(width-w)/2;y=(height-h)/2;aside=Math.clamp(w/3,96,144);
        lane=x+aside+7;wide=w-aside-15;
        visible=(h-72)/20;
        construction=FieldPlan.materials();
        if(online())StudyState.request();
        if(projection()&&construction.isEmpty())target=ResearchRules.NODES.get("M0").id();
        boolean fresh=filter==null;
        int first=offset;
        if(fresh){
            filter=FrontierWidgets.field(font,x+9,y+31,aside-17,16,Component.literal("搜索产物、交货号或试样"));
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
    private boolean canEstimateStore(){
        return study!=null&&study.node.delivery()&&!study.node.code().equals("D01")&&online()
            &&minecraft.level.dimension()==net.minecraft.world.level.Level.OVERWORLD&&Vault.loaded(minecraft.player);
    }
    private String creditLabel(){
        return switch(storeSource){case 1->"私仓";case 2->"公仓";default->useInventory?"背包":"不抵扣";};
    }
    private Map<String,Long> warehouse(){
        if(!canEstimateStore())storeSource=0;
        if(storeSource==0)return Map.of();
        var credits=new HashMap<String,Long>();
        checkedAt=minecraft.level.getGameTime();
        for(String id:study.goods.keySet()){
            int n=Vault.preview(minecraft.player,storeSource,icon(id).getItem(),"research");
            if(n>0)credits.put(id,(long)n);
        }
        return credits;
    }
    @Override public void tick(){
        if(online()&&minecraft.player.tickCount%10==0)StudyState.request();
        boolean changed=syncTeam();
        boolean stock=trail.isEmpty()&&(storeSource!=0||useInventory);
        if(changed||stock&&(!online()||storeSource!=0&&!canEstimateStore()||minecraft.level.getGameTime()-checkedAt>=20)){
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
        else if(projection())plan=ProductionPlan.construction(construction,leach,onHand);
        else if(sky())plan=new ProductionPlan(skyBill.targets(),skyBill.fee(),leach,onHand);
        else if(ship())plan=ProductionPlan.ark(lots,amount,leach,onHand);
        else if(order()!=null)plan=new ProductionPlan(order(),amount,leach,onHand);
        else plan=new ProductionPlan(target,amount,recipe(),leach,onHand);
        if(teamRates)plan.estimate(grants);
        if(trail.isEmpty()&&!sky()&&!bill())last=selection();
        refresh();
    }
    private List<String> explain(Catalog.Process r,long n){
        var lines=new ArrayList<String>();
        lines.add("§6"+label("frontier:"+r.machine)+" §7· §f"+fmt(n)+" 批");
        String code=Technology.required(r);
        if(ResearchRules.NODES.containsKey(code))lines.add("§e开工需 "+code+" "+ResearchRules.NODES.get(code).name()+(Technology.fixedOnly(r)?" · 须固定工艺":""));
        else if(!code.isBlank())lines.add("§c工艺版本不符");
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
        if(node.code().equals("D01")||node.code().equals("M1"))need.add("首车已交");
        return need.isEmpty()?"可从这里开始":"前置 "+String.join(" + ",need);
    }
    private List<String> billHelp(Node node){
        if(node==null)return List.of("§6"+FieldPlan.title(),"只列本步待放的实物和图示新增跨数。","§7已接线请手动核对，预览不会扣料。");
        var lines=new ArrayList<String>();
        lines.add("§6"+label(node.id())+" · 第 "+node.chapter()+" 章");
        lines.add("§e"+requirement(node));
        for(String rest=node.effect();!rest.isEmpty();){
            String text=font.plainSubstrByWidth(rest,Math.max(40,Math.min(width-30,208)));
            if(text.isEmpty())break;
            lines.add(text);rest=rest.substring(text.length());
        }
        if(!node.witness().isBlank())lines.add("§b只验 "+label(node.witness())+" · 不消耗");
        if(!node.linked().isBlank())lines.add("§b与 "+node.linked()+" 共用相应样件进度");
        if(ResearchRules.PARENT.containsKey(node.code()))lines.add("§b已含在 "+ResearchRules.PARENT.get(node.code())+" · 只计一次");
        lines.add(unpaid?"§b本队未付 · 按已交和已读扣减，未扣未读试样。":"§7整单含已交 · 点整单切换本队未付");
        return lines;
    }
    private String reserveNote(){
        return switch(study.node.code()){
            case "M0"->"先验 6 线，留 4 压线圈，另用 1 铜出 6 施工线。";
            case "D01","M1"->"一人先持 16 粗铁过检测，首车交 12 粗铁和 8 粗铜。已交无需重留。";
            case "D02"->"解锁后留两件转子装机。M1 的 6 份断口只读一次。";
            case "D03"->"装配台机身用料另留。煤先回炉，夹座可复用。";
            case "D04"->"换钻留料。已有钻石可省，联控板见证不消耗。";
            case "D07","D08"->"先保透平启动 45 万 FE，沥青留给 D14。";
            case "D10"->"山脊任务单独留料。";
            case "D11","D12","D13","D14"->"D11 后就能预制 D15 舱段，框架和母排分线做。";
            case "D15"->"D11 后可预制舱段。两台整形机配三窑约 27 分钟，配五窑约 16 分钟。";
            default->"先留机身、回炉煤和燃料棒，余料再分流。";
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
                lines.add("直交 "+direct+" · 制样 "+feed+" · 建议留 "+study.reserve.getOrDefault(id,0L));
                if(direct>0)lines.add("§7只收成品，原料折算不可替交。");
            }else lines.add(id.equals("frontier:wire")?"每新接一跨 1 根，已接请自行扣除。":"§7仅本步可放位置，实际施工另行确认。");
            if(credit>0)lines.add("§a库存抵扣 "+credit+" · 尚缺 "+need);
            long upstream=plan.used.getOrDefault(id,0L)-credit;
            if(upstream>0)lines.add("§7上游已另用 "+upstream+" 件库存，本行不重复抵扣。");
            boolean drill=need>0&&OPTIONS.containsKey(id);
            if(drill)lines.add("§b单击展开净需求 · 右键返回");
            String split=study==null?"施工":direct==0?"制样":feed==0?"直交":"直交"+direct+" 制样"+feed;
            rows.add(new Row(id,split+" "+label(id),need==0?"已备齐":credit>0?"缺 "+need:qty(id,total),drill?id:null,need,lines));
            if(id.equals("frontier:power_bay"))bayInputs();
        }
        if(study==null)return;
        var keep=new ArrayList<>(List.of("§6主业留料 · 不计入交付或预算"));
        for(var e:study.reserve.entrySet())keep.add(label(e.getKey())+"  × "+e.getValue());
        keep.add("§7"+reserveNote());
        rows.add(new Row("frontier:industrial_crate","主业留料","查看建议",null,0,keep));
        if(!study.node.witness().isBlank()){
            var id=study.node.witness();
            rows.add(new Row(id,label(id),"仅见证",null,0,List.of("§b"+label(id),"实物只验一次，不消耗。")));
        }
        for(String id:study.equipment)rows.add(new Row(id,label(id),"夹具",null,0,List.of("§b"+label(id),"一次安装，可复用。另备开办用料。")));
        study.samples.forEach((key,n)->{
            var s=ResearchRules.SAMPLES.get(key);
            String owner=study.node.owner(key).code();
            rows.add(new Row(s.id(),"读 "+s.name(),qty(s.id(),n),null,n,List.of("§6"+s.name()+" · "+owner,
                label(s.first())+" × "+n*s.a()+" + "+label(s.second())+" × "+n*s.b(),
                s.power()==0?"手压即读 · 零电":"制样 "+s.make()+" 刻 · 读数 "+s.read()+" 刻 · "+s.power()+" FE/t",
                "§7原料已列在制样行，不要重复准备。")));
        });
        var info=billHelp(study.node);
        info.add("§b"+benchMode()+" "+time(study.ticks)+" · "+fmt(study.fee)+" FE");
        String duration=study.ticks>0?time(study.ticks):!study.samples.isEmpty()?"手压即读":
            study.goods.isEmpty()?"无需备料":"仅直交";
        rows.add(new Row("frontier:trial_bench","试验台",duration,null,0,info));
    }
    private String benchMode(){return study.lanes==1?"单模":study.lanes+" 路并行";}
    private void bayInputs(){
        String bay="frontier:power_bay",frame="frontier:load_frame";
        for(String id:List.of(frame,"frontier:wound_bus","frontier:iron_plate")){
            String line=id.equals("frontier:iron_plate")?frame:bay;
            long n=plan.lineInput(line,id);
            if(n==0)continue;
            rows.add(new Row(id,(line.equals(frame)?"框架用 ":"配套 ")+label(id),qty(id,n),id,n,List.of("§6"+label(line)+" 用 "+label(id)+" × "+fmt(n),
                "配套用量已含在工序内，勿重复备料。","§7点开按这项用量单独估算，不计现有库存。")));
        }
    }
    private void copyBill(){
        // Copy public base requirements only. Never include player's inventory or paid progress.
        var out=new StringBuilder(projection()?FieldPlan.title():label(target));
        if(this.study!=null){
            var study=new Study(this.study.node,this.study.throughLast,Map.of());
            if(study.throughLast)out.append(" 至本组末档");
            out.append("\n整单基准，未扣库存与已交进度");
            study.goods.forEach((id,n)->out.append("\n直交 ").append(label(id)).append(" × ").append(n));
            study.samples.forEach((key,n)->out.append("\n制读 ").append(ResearchRules.SAMPLES.get(key).name()).append(" × ").append(n));
            study.feeds.forEach((id,n)->out.append("\n制样 ").append(label(id)).append(" × ").append(n));
            study.reserve.forEach((id,n)->out.append("\n另留 ").append(label(id)).append(" × ").append(n));
            if(!study.node.witness().isEmpty())out.append("\n见证 ").append(label(study.node.witness()));
            for(String id:study.equipment)out.append("\n夹具 ").append(label(id));
        }else construction.forEach((id,n)->out.append("\n").append(label(id)).append(" × ").append(n));
        minecraft.keyboardHandler.setClipboard(out.toString());
        copiedUntil=net.minecraft.Util.getMillis()+1400;
    }
    private void refresh(){
        rows.clear();start=0;peak=0;
        layout=new Layout(lane,wide,h,ship(),tab==MANIFEST);
        rowsVisible=bill()?Math.max(1,(layout.rowSpace()-15)/layout.stride()):layout.visibleRows();
        long span=period();
        if(order()!=null)peak+=order().energy()/Charter.PERIOD;
        if(sky())peak+=Math.ceilDiv(plan.deliveryEnergy,span);
        if(study!=null)peak+=Math.ceilDiv(study.ticks,span)*study.power;
        for(var e:plan.loads.entrySet())peak+=Math.ceilDiv(e.getValue(),span)*e.getKey().watts();
        switch(tab){
            case 0->plan.raw.forEach((id,n)->{
                String note=ORES.containsKey(id)?(ORES.get(id).required==dev.frontier.field.Seam.Tool.TURBO?
                    "普通品位 · 涡轮钻机 · "+Technology.drillRequired(true,ORES.get(id)):"普通品位 · 可用地脉钻机"):id.equals(WATER)?"取水泵 · 正下方需要水源":id.equals("minecraft:cobblestone")?"可用淬石床自动供料，另计电耗与供水。":"外部供应 · 自行采集或接入原版产线";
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
                plan.used.forEach((id,n)->rows.add(new Row(id,creditLabel()+" · "+label(id),qty(id,n),null,n,List.of("§6已抵扣 · "+label(id),
                    storeSource==0?"仅按背包内普通物品估算，不移动物品。":"按获准直交量估算，未预约或扣款。"))));
            }
            case MANIFEST->{if(bill())billRows();else if(bay())bayInputs();else partsRows();}
        }
        if(tab==2&&study!=null&&study.ticks>0){
            rows.add(new Row("frontier:trial_bench","试验台","× "+Math.ceilDiv(study.ticks,span),null,0,
                List.of("§6制样与读数 · "+time(study.ticks),benchMode()+" · 峰值 "+study.power+" FE/t",
                    "§7按计划时长估算，未计接带和待料。")));
        }
        if(tab==2&&(!plan.loads.isEmpty()||study!=null&&study.ticks>0)){
            if(study!=null&&(plan.loads.isEmpty()||study.ticks>Collections.max(plan.loads.values()))){
                rows.addFirst(new Row("frontier:trial_bench","优先扩 试验台",time(study.ticks),null,0,
                    List.of("§6单台"+benchMode()+"最忙 · 试验台","按连续供料估算制样与读数。")));
                return;
            }
            var busiest=Collections.max(plan.loads.entrySet(),Map.Entry.comparingByValue());
            String id="frontier:"+busiest.getKey().machine();
            String name=busiest.getKey().source().isBlank()?label(id):label(busiest.getKey().source());
            rows.addFirst(new Row(id,"优先扩 "+name,time(busiest.getValue()),null,0,List.of("§6单机最忙 · "+name,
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
        if(inside(mx,my,left,top,36,16))tip=List.of("§7暂无有效的本队数据，已禁用切换。",help[0]);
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
        for(String note:List.of(requirement(study.node),reserveNote(),"点科研查已交进度，到试验台交货。")){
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
            research?"查看科研需求和上游用量":!online()?"进入世界后可查询":vault?"入仓与解锁条件":"查看配方和用途 · 非生产目标");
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
        chip(g,mx,my,x+5,y+4,27,"科研",false,online()?"查看本队科研 "+code:"进入世界后查看本队进度",
            "只读导航 · 交货请到本队试验台");
        chip(g,mx,my,x+33,y+4,37,"材料仓",false,online()?"请求打开材料仓":"进入世界后使用材料仓",
            "D01 开我的储备和 3×3 合成终端","D01 和 M1 都完成后开团队公仓");
        tabButton(g,mx,my,x+71,y+4,aside-69,"备料",studyList,"查试样、订单、主业留料或当前投影",
            "§7按短码、名称或材料搜索。");
        tabButton(g,mx,my,x+aside-39,stockY(),35,"天穹",sky(),"八港全程备货 · 含 24 轮联试","§7不含联运凭证和基建。");
        tabButton(g,mx,my,x+aside-76,stockY(),35,"快照",false,"S3 八港备产 · 本队八张缺口快照",
            "成员可比较，管理员可保存，每张最多 40 项。",
            online()?"§7科研含已交，不计背包或仓库，不代交。":"§7进入世界后查看。");
        if(!trail.isEmpty())chip(g,mx,my,lane,y+4,57,"< 返回",true);
        else{
            tabButton(g,mx,my,lane,y+4,layout.orderLeft()-2,"产物",!orderList&&!sky()&&!studyList,"显示可生产的物品和流体");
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
            if(hover){
                if(!studyList)pointed=id;
                tip=studyList?billHelp(STUDIES.get(id)):order==null?List.of(label(id),"§7"+OPTIONS.get(id).size()+" 条可选工艺"):invoice(order,order.rounds());
            }
        }
        if(products.isEmpty())text(g,studyList?"无匹配清单":orderList?"无匹配合同":"无匹配产物",x+12,y+59,SOFT);
        searchHint(g,mx,my);
        studyHint(g);
        scroll(g,offset,visible,products.size(),x+aside-4,y+51,visible*20);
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
            if(study!=null)teamChip(g,mx,my,end-78,y+29,unpaid?"未付":"整单",unpaid,
                "整单含已交 · 点击切换本队未付","未付扣除已交和已读，共享进度只计一次。",
                "§7不扣未读试样。复制与快照仍为整单。");
            chip(g,mx,my,end-40,y+29,40,net.minecraft.Util.getMillis()<copiedUntil?"已复制":"复制",false,
                "复制公开整单 · 含已交，不扣背包或仓库");
        }else if(sky()){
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
        if(bill())chip(g,mx,my,lane,y+49,col-2,study!=null&&study.throughLast?"至满档":"清单",tab==MANIFEST,
            "列出本次备料 · 点可生产材料展开",study!=null&&study.node.scale()?"再次点击切换本档与本档至满档合计":"右键返回上层");
        else if(sky())chip(g,mx,my,lane,y+49,col-2,"交付单",tab==MANIFEST,"列出合并后的港口用量","单击有工艺的材料可展开。");
        else if(bay())chip(g,mx,my,lane,y+49,col-2,"备件",tab==MANIFEST,"列出框架、母排和框架线铁板用量","§7D11 可预制，D15 只交舱段成品。");
        else if(ship())chip(g,mx,my,lane,y+49,col-2,"配件单",tab==MANIFEST,
            "按 H 第 16 节从北往南分装。","单击列出六路配件，点一行展开。","§7右键返回，队员可分别负责各路。");
        else if(order!=null)chip(g,mx,my,lane,y+49,col-2,amount==order.rounds()?"整单":amount==1?"一轮":amount+"轮",true,
            "单击切换一轮与整单","上方加减按钮调节轮数。","§7悬停名称查看合计交付清单。");
        else chip(g,mx,my,lane,y+49,col-2,(opts.indexOf(recipe())+1)+" / "+opts.size(),false,
            "目标工艺 · 单击切换","悬停上方产物查看单批配方。");
        chip(g,mx,my,lane+col,y+49,col-2,leach?"盐浸":"干炼",leach,"切换上游铁、铜、金的冶炼方式","§7干炼直接入电热窑，盐浸以盐水和石墨增产。");
        if(trail.isEmpty())chip(g,mx,my,lane+2*col,y+49,col-2,creditLabel(),useInventory||storeSource!=0,
            !online()?"进入世界后可抵扣背包物品":canEstimateStore()?"切换估算来源 · 无 / 背包 / 私仓 / 公仓":"用背包普通物品抵扣需求，包括成品",
            storeSource==0?"§7不消耗物品，改名等特殊物品不计入。":"§7只计算已获准的直交物，不抵制样或上游。",
            storeSource==0?"§7未计仓库。":"§7本地核对刻 "+checkedAt+" · 不预约，不扣款。");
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
            if(hover){tip=r.detail;pointed=r.icon;}
        }
        if(rows.isEmpty())text(g,switch(tab){
            case 1->"本批无需工业加工";case 2->"本批无需设备";case 3->"本批没有结余或抵扣";
            default->"本批无需另备原料";
        },lane+5,y+98,SOFT);
        scroll(g,start,rowsVisible,rows.size(),end-2,y+90,rowsVisible*stride);
        int foot=y+h-37;
        if(ship()||bill()){
            String note=projection()?"投影 · 新接一跨用 1 线 · 未计仓库":bill()?
                (unpaid?"本队未付":"整单含已交")+" · "+(storeSource==0?"未计仓库":creditLabel()+"直交估算"):shipNote();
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
            if(order!=null)bill.add("§b验收 "+fmt(plan.deliveryEnergy)+" FE · 同时交电预留 "+fmt(order.energy()/Charter.PERIOD)+" FE/t");
            if(sky())bill.add("§b交付 "+fmt(plan.deliveryEnergy)+" FE · 无计时部分按计划时长均摊");
            if(study!=null)bill.add("§b试验台 "+fmt(study.fee)+" FE · "+benchMode()+" "+time(study.ticks));
            if(parts())bill.add("§b备件不含最后总装与总装用水。");
            bill.add("功率按 "+periodName()+" 的设备数全部开机估算");
            bill.add("§7时间为各机器累计工时，可并行。");
            bill.add("§7未包含基建、长程中继、外部供料与发射场。");
            if(teamRates)bill.add("§b按本队已授权改良和最高档估算，未查询机台档位。");
            bill.add("§7按普通品位、原速、无模块计算。");tip=bill;
        }
        teamChip(g,mx,my,end-94,foot+16,teamRates?"本队":"基础",teamRates,
            "切换基础与本队估算 · 未查询机台档位","按本队可用改良与最高规模档，假设领地内开机。",
            "试验台取最高并行档，钻机计 B3，均无模块。",
            "§7仅估算工时和电耗，不校验开工资格。");
        if(tip!=null&&moved)g.renderComponentTooltip(font,tip.stream().map(s->(Component)Component.literal(s)).toList(),mx,my);
    }
    @Override public boolean mouseScrolled(double mx,double my,double h,double v){
        int inc=-(int)Math.signum(v)*2;
        if(mx<lane)offset=Math.clamp(offset+inc,0,Math.max(0,products.size()-visible));
        else start=Math.clamp(start+inc,0,Math.max(0,rows.size()-rowsVisible));
        return true;
    }
    private void finishEditing(){
        if(filter.isFocused())filter.setHighlightPos(filter.getCursorPosition());
        setFocused(null);
    }
    @Override public boolean mouseClicked(double mx,double my,int button){
        if(filter.isMouseOver(mx,my)){
            if(button==1){filter.setValue("");setFocused(filter);return true;}
            return super.mouseClicked(mx,my,button);
        }
        finishEditing();
        if(button==1&&!trail.isEmpty()){pop();return true;}
        if(button!=0)return super.mouseClicked(mx,my,button);
        if(inside(mx,my,x+w-26,y+4,19,16)){onClose();return true;}
        if(inside(mx,my,x+5,y+4,27,16)){
            if(online())ResearchClient.open(researchCode());else list(2);
            return true;
        }
        if(inside(mx,my,x+33,y+4,37,16)){
            if(online())VaultClient.open();
            return true;
        }
        if(inside(mx,my,x+71,y+4,aside-69,16)){list(2);return true;}
        if(inside(mx,my,x+aside-76,stockY(),35,16)){
            if(online())minecraft.setScreen(new PlanArchiveScreen(this,archiveSpec()));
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
        if(inside(mx,my,x+7,y+51,aside-12,visible*20)){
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
            int delta=hasShiftDown()?16:1;
            if(FLUIDS.contains(target))delta=hasControlDown()?8000:hasShiftDown()?1000:100;
            if(mx<lane+wide-54)amount=Math.max(1,amount-delta);
            if(mx>=lane+wide-16)amount=Math.min(order()!=null?order().rounds():trail.isEmpty()?(FLUIDS.contains(target)?100_000_000L:4096L):8_000_000_000L,amount+delta);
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
                    else{var list=OPTIONS.get(target);option=(list.indexOf(recipe())+1)%list.size();}
                }
                case 1->leach=!leach;
                case 2->{
                    if(trail.isEmpty()&&online()){
                        if(storeSource!=0)storeSource=storeSource==1&&canEstimateStore()?2:0;
                        else if(useInventory){useInventory=false;storeSource=canEstimateStore()?1:0;}
                        else useInventory=true;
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
    private boolean showRecipe(String id,boolean uses){
        if(id==null||lookup==null||!online())return false;
        if(FLUIDS.contains(id))lookup.accept(new FluidStack(BuiltInRegistries.FLUID.get(ResourceLocation.parse(id)),1000),uses);
        else if(!icon(id).isEmpty())lookup.accept(icon(id),uses);
        return true;
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(filter.isFocused()){
            if(key==GLFW.GLFW_KEY_ESCAPE||key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER){
                finishEditing();return true;
            }
            return super.keyPressed(key,scan,mods);
        }
        if(key==GLFW.GLFW_KEY_ESCAPE&&!trail.isEmpty()){pop();return true;}
        if(IndustryClient.PLAN.matches(key,scan)){onClose();return true;}
        if(pointed!=null&&lookupKey!=null){
            Boolean uses=lookupKey.apply(key,scan);
            if(uses!=null&&showRecipe(pointed,uses))return true;
        }
        return super.keyPressed(key,scan,mods);
    }
}
