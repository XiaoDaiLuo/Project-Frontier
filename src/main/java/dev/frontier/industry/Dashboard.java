package dev.frontier.industry;

import java.util.*;
import dev.frontier.client.FrontierUi;
import dev.frontier.client.InventoryScroll;
import dev.frontier.tech.BatchReading;
import dev.frontier.tech.TrialPage;
import dev.frontier.tech.TrialTab;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import net.minecraft.util.Mth;

/** The recipe picker is modal so a choice never transfers items from the inventory behind it. */
final class Dashboard extends AbstractContainerScreen<PanelMenu> {
    static final int INK=0xff10202a,BAND=0xff1c3542,GOLD=0xfff1a252,MINT=0xff5ae0c3,
        LIGHT=0xffedf6f7,SUB=0xff93b2bd,BLACK=0xff07141d,EDGE=0xff31515e,ALERT=0xffff987a;
    private final List<Catalog.Process> jobs;
    private final ContainerData d;
    private final DockProgress dock;
    private boolean picker;
    private StockPage stock;
    private TrialPage trial;
    // A button-up or drag may reach vanilla slots only if its button-down did.
    private final Set<Integer> inventoryButtons=new HashSet<>();
    private static final int ROWS=7;
    private final InventoryScroll recipes=new InventoryScroll(210,42,ROWS*23-1,ROWS);
    Dashboard(PanelMenu menu,Inventory inv,Component name){
        super(menu,inv,name);
        jobs=Catalog.list(menu.key);d=menu.data;
        recipes.rows(jobs.size());
        dock=DockProgress.create(menu,jobs);
        imageWidth=228;imageHeight=224;
    }
    private int val(int i){return d.get(i);}
    private int combined(int i){return (val(i)&65535)|((val(i+1)&65535)<<16);}
    private void text(GuiGraphics g,String s,int x,int y,int c){g.drawString(font,s,x,y,c,false);}
    static void area(GuiGraphics g,int x,int y,int w,int h,int c){g.fill(x,y,x+w,y+h,c);}
    static boolean in(double mx,double my,int x,int y,int w,int h){return mx>=x&&mx<x+w&&my>=y&&my<y+h;}
    private boolean hasStock(){return selected()!=null||dock!=null&&dock.visible(null);}
    private boolean stockButton(double x,double y){return hasStock()&&in(x,y,94,97,40,15);}
    private boolean dockButton(double x,double y){
        return dock!=null&&dock.visible(selected())&&in(x,y,137,97,81,15);
    }
    private boolean modal(){return stock!=null||picker||trial!=null;}
    private boolean advanced(){
        return val(0)>=0&&selected()!=null&&(val(19)>0||val(20)>0||val(22)>0||val(16)>0||val(17)>0||val(18)>0);
    }
    private void enterPage(){
        inventoryButtons.clear();
        hoveredSlot=null;
        isQuickCrafting=false;
        quickCraftSlots.clear();
        clearDraggingState();
    }
    @Override protected void containerTick(){
        super.containerTick();
        if(dock!=null)dock.update(selected());
        if(stock!=null)stock.refresh(selected());
    }
    @Override protected boolean isHovering(int x,int y,int w,int h,double mouseX,double mouseY){
        return !modal()&&super.isHovering(x,y,w,h,mouseX,mouseY);
    }
    @Override protected void renderSlot(GuiGraphics g,Slot slot){
        if(!modal())super.renderSlot(g,slot);
    }
    @Override protected void slotClicked(Slot slot,int id,int button,ClickType type){
        if(!modal())super.slotClicked(slot,id,button,type);
    }
    private Catalog.Process job(int idx){return idx<0||idx>=jobs.size()?null:jobs.get(idx);}
    // Recipes, stock and supply concern the next batch. The paid batch has its own quote and identity.
    private Catalog.Process selected(){return job(val(0)>=0?val(0):val(1));}
    private boolean started(){return val(24)>0&&job(val(1))!=null;}
    private Catalog.Process current(){return started()?job(val(1)):selected();}
    private boolean dry(){return switch(menu.key){case "roller","kiln","loom"->true;default->false;};}
    private void frame(GuiGraphics g){
        dev.frontier.client.FrontierUi.panel(g,0,0,228,224);
        dev.frontier.client.FrontierUi.header(g,3,3,222,16);
    }
    private String fluid(int amount,int id){
        var fluid=BuiltInRegistries.FLUID.byId(val(id));
        return val(amount)<=0||fluid==null?"空":new FluidStack(fluid,val(amount)).getHoverName().getString()+" "+val(amount);
    }
    @Override protected void renderLabels(GuiGraphics g,int mx,int my){}
    private int nextGate(){return val(BatchReading.NEXT_REASON);}
    private static String gate(int id){return String.format(Locale.ROOT,"D%02d",id);}
    private int stored(Catalog.Amount part){
        int count=0;
        for(int i=0;i<BatchStock.SLOTS;i++){
            var stack=menu.getSlot(i).getItem();
            if(stack.is(part.item()))count+=stack.getCount();
        }
        return count;
    }
    // The supply reply reports how much the last click staged. The machine can spend
    // that stock before the reply disappears, so count only the currently synced items.
    private int ready(Catalog.Process job){
        int batches=Integer.MAX_VALUE;
        for(var part:job.inputs){
            int have=stored(part);
            if(have<part.count)return 0;
            if(!job.retains(part))batches=Math.min(batches,have/part.count);
        }
        for(var part:job.consume){
            if(val(9)!=BuiltInRegistries.FLUID.getId(part.fluid()))return 0;
            batches=Math.min(batches,val(7)/part.count);
        }
        return batches==Integer.MAX_VALUE?0:batches;
    }
    private String status(Catalog.Process job){
        int state=val(2);
        if(state==9&&val(21)>0)return "需解锁 "+gate(val(21));
        if(state==10)return "检查队伍权限";
        if(job!=null&&state==0&&!started()){
            for(var part:job.inputs){
                int need=part.count-stored(part);
                if(need>0)return "缺 "+part.item().getDescription().getString()+" ×"+need;
            }
        }
        if(job!=null&&state==6&&job.consume.length>0){
            var part=job.consume[0];
            if(val(7)>0&&val(9)!=BuiltInRegistries.FLUID.getId(part.fluid()))return "进液种类不对";
            return "缺 "+part.volume().getHoverName().getString()+" "+Math.max(0,part.count-val(7))+" mB";
        }
        if(job!=null&&state==3){
            for(int i=0;i<job.outputs.length;i++){
                var stack=menu.getSlot(6+i).getItem();
                var part=job.outputs[i];
                if(!stack.isEmpty()&&(!stack.is(part.item())||!stack.getComponentsPatch().isEmpty()
                        ||stack.getCount()+part.count>stack.getMaxStackSize()))
                    return "请取走 "+stack.getHoverName().getString();
            }
            if(job.produce.length>0)return "请排空出液槽";
        }
        return PlantEntity.STATES[Mth.clamp(state,0,PlantEntity.STATES.length-1)];
    }
    private String statusHelp(){
        return switch(val(2)){
            case 0->selected()==null?"放入材料自动匹配，或点左上角选工艺。":"点「查用料」查看缺口，剩料随时可取。";
            case 2->started()?"本批进度已保留，恢复供电后继续。":"请检查电力接口和发电机。";
            case 3->"腾出产物槽或排走出液后自动继续。";
            case 4->"点「继续」恢复生产。";
            case 5->"移除红石信号后自动继续。";
            case 6->"用管道或便携液罐接入所需液体。";
            case 7->"机器正下方需要一个静止的熔岩源。";
            case 8->"检查机身是否完整、区块是否加载及领地权限。";
            case 9->"在本队试验台完成研究。";
            case 10->"请检查机器所在领地和队伍的使用权限。";
            case 11->"点左上角重新选择工艺。";
            default->"";
        };
    }
    private boolean canSupply(){return selected()!=null&&selected().inputs.length>0&&nextGate()==0;}
    private List<Component> restockHelp(){
        var lines=new ArrayList<Component>(List.of(Component.literal("§6从背包补齐 "+selected().title()),
            Component.literal("槽内余料够做 "+ready(selected())+" 批"),
            Component.literal("单击补至 1 批，Shift + 单击补至 8 批。")));
        if(val(0)<0)lines.add(Component.literal("§e补料后会固定此工艺。"));
        if(selected().consume.length>0)lines.add(Component.literal("§7液体需另行送入。"));
        lines.add(Component.literal("§7保留改名或带特殊数据的物品。"));
        String reason=switch(menu.response.get()){
            case -3->"§e进料槽放不下了，先拿走里面用不到的物品。";
            case -5->"§e液罐空了或满了，或液体种类和机器里的不一样。";
            case -7->"§e原因看面板右上角的机器状态。";
            default->"";
        };
        if(!reason.isEmpty())lines.add(Component.literal(reason));
        return lines;
    }
    @Override protected void renderBg(GuiGraphics g,float partial,int x,int y){
        if(modal())return;
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        int mx=x-leftPos,my=y-topPos;
        frame(g);
        String machine=font.plainSubstrByWidth(title.getString(),86);
        text(g,machine,11,7,LIGHT);
        var job=current();
        String status=font.plainSubstrByWidth(status(job),199-font.width(machine));
        text(g,status,216-font.width(status),7,val(2)==1?MINT:val(2)==0&&job==null?SUB:ALERT);
        FrontierUi.button(g,10,23,154,15,in(mx,my,10,23,154,15)?1:0);
        text(g,started()?"下批":val(0)<0?"自动":"固定",14,26,started()||val(0)>=0?GOLD:SUB);
        String selection=started()&&val(0)<0?"自动匹配":selected()==null?"选择工艺":selected().title();
        text(g,font.plainSubstrByWidth(selection,106),43,26,nextGate()!=0?ALERT:LIGHT);
        text(g,"v",153,26,MINT);
        dev.frontier.client.FrontierUi.button(g,169,23,49,15,in(mx,my,169,23,49,15)?1:val(13)>0?2:0);
        text(g,val(13)>0?"继续":"暂停",183,26,val(13)>0?MINT:LIGHT);
        for(int i=0;i<menu.slots.size();i++){
            var slot=menu.slots.get(i);
            dev.frontier.client.FrontierUi.slot(g,slot.x-1,slot.y-1,i==8?2:(i==6||i==7)?1:0);
        }
        text(g,"产物",153,45,SUB);text(g,"模块",196,45,GOLD);
        var batch=BatchReading.read(job,d);
        int pct=batch.percent();
        boolean jei=IndustryClient.recipeBook!=null&&in(mx,my,73,42,72,32);
        if(jei)FrontierUi.button(g,73,42,72,32,1);
        String running=started()?"本批 "+job.title():jei?"查配方":job==null?"放入原料":"进度";
        running=font.plainSubstrByWidth(running,69);
        text(g,running,109-font.width(running)/2,45,started()?LIGHT:SUB);
        int progressColor=val(2)==2||val(2)==3?GOLD:MINT;
        text(g,pct+"%",109-font.width(pct+"%")/2,56,progressColor);
        FrontierUi.bar(g,76,67,60,6,pct/100f,progressColor==GOLD?1:0);
        text(g,">",137,65,SUB);
        String watts=batch.rate().watts()+" FE/t";
        text(g,watts,109-font.width(watts)/2,78,val(2)==2?GOLD:SUB);
        int response=menu.response.get();
        String restock=switch(response){
            case -1->"先固定工艺";case -2->"背包缺料";case -3->"料槽已满";
            case -5->"液体没转移";case -6->"只需液体";case -7->"工艺不可用";
            default->response>9000?(response-9000)+" mB":started()?"补下批 +":"补料 +";
        };
        if(nextGate()>0){
            String check="查解锁 "+gate(nextGate());
            FrontierUi.button(g,147,76,69,13,in(mx,my,147,76,69,13)?1:0);
            text(g,check,181-font.width(check)/2,78,GOLD);
        }else if(canSupply()||response>9000||response==-5||response==-6||response==-7){
            boolean enough=canSupply()&&ready(selected())>0;
            if(canSupply())FrontierUi.button(g,147,76,69,13,in(mx,my,147,76,69,13)?1:enough?2:0);
            text(g,restock,181-font.width(restock)/2,78,response<0&&response!=-4?ALERT:enough?MINT:LIGHT);
        }
        int stored=combined(4),capacity=Math.max(16000,Catalog.DATA.machines.get(menu.key)*300);
        dev.frontier.client.FrontierUi.bar(g,11,91,205,5,stored/(float)capacity,1);
        String charge=stored+" FE";
        if(font.width("电量 "+charge)<=80)charge="电量 "+charge;
        text(g,charge,11,100,GOLD);
        if(hasStock()){
            boolean detail=stockButton(mx,my);
            FrontierUi.button(g,94,97,40,15,detail?1:0);
            area(g,94,97,2,15,GOLD);
            text(g,"查用料",114-font.width("查用料")/2,100,detail?LIGHT:GOLD);
        }
        if(dock!=null&&dock.visible(selected()))dock.badge(g,font,dockButton(mx,my));
        else{
            String total=Integer.toUnsignedString(combined(11))+" 批";
            String done="已完成 "+total;
            if(font.width(done)>79)done=font.width("完成 "+total)<=79?"完成 "+total:total;
            text(g,done,216-font.width(done),100,SUB);
        }
        if(dry()){
            dev.frontier.client.FrontierUi.card(g,10,113,208,16);
            int duration=batch.rate().duration();
            if(job==null||duration<=0||job.outputs.length==0)text(g,"先点选择工艺，或直接放入材料",16,117,SUB);
            else{
                text(g,BatchReading.seconds(duration)+" 秒/批",15,117,LIGHT);
                String rate=String.format(Locale.ROOT,"%.1f 件/分",batch.unitsPerMinute(job.outputs[0].count));
                text(g,rate,212-font.width(rate),117,MINT);
            }
        }else{
            dev.frontier.client.FrontierUi.card(g,10,113,102,16);
            dev.frontier.client.FrontierUi.card(g,115,113,103,16);
            area(g,10,127,102*val(7)/PlantEntity.VOLUME,2,MINT);
            area(g,115,127,103*val(8)/PlantEntity.VOLUME,2,GOLD);
            text(g,"进 "+font.plainSubstrByWidth(fluid(7,9),82),14,117,val(7)>0?MINT:SUB);
            text(g,"出 "+font.plainSubstrByWidth(fluid(8,10),82),119,117,val(8)>0?MINT:SUB);
        }
        dev.frontier.client.FrontierUi.divider(g,12,133,204);
        if(advanced())TrialTab.draw(g,font,leftPos,mx,my);
        g.pose().popPose();
    }
    private static String baseSeconds(int ticks){
        return ticks%20==0?Integer.toString(ticks/20):BatchReading.seconds(ticks);
    }
    private static String recipeLine(Catalog.Process job){
        StringJoiner s=new StringJoiner(" + ");
        for(var a:job.inputs)s.add(a.stack().getHoverName().getString()+"×"+a.count+(job.retains(a)?"（保留）":""));
        for(var a:job.consume)s.add(a.volume().getHoverName().getString()+" "+a.count+"mB");
        return s.toString();
    }
    private void detail(GuiGraphics g,Catalog.Process job,int x,int y){
        var rows=new ArrayList<Component>();
        rows.add(Component.literal("§6"+job.title()+" · 每批投入"));
        for(var a:job.inputs)rows.add(Component.literal("  "+a.stack().getHoverName().getString()+" × "+a.count+(job.retains(a)?" §a种苗不消耗":"")));
        for(var a:job.consume)rows.add(Component.literal("§b  "+a.volume().getHoverName().getString()+" "+a.count+" mB"));
        rows.add(Component.literal("§a每批产出"));
        for(var a:job.outputs)rows.add(Component.literal("  "+a.stack().getHoverName().getString()+" × "+a.count));
        for(var a:job.produce)rows.add(Component.literal("§b  "+a.volume().getHoverName().getString()+" "+a.count+" mB"));
        if(job.machine.equals("quench"))rows.add(Component.literal("§6正下方要放一个熔岩源，熔岩不会被用掉。"));
        rows.add(Component.literal("§7基础 "+baseSeconds(job.ticks)+" 秒 · "+job.basePower()+" FE/t"));
        if(job==current()){
            var batch=BatchReading.read(job,d);
            var active=batch.rate();
            if(active.ticks()!=job.ticks||active.watts()!=job.basePower()||active.step()!=1)
                rows.add(Component.literal("§b"+(batch.progress()>0?"本批 ":"当前 ")+BatchReading.seconds(active.duration())
                        +" 秒 · "+active.watts()+" FE/t · "+batch.cost()+" FE"));
        }
        if(!picker&&started())rows.add(Component.literal("§7换工艺从下批生效，余料随时可取。"));
        g.renderComponentTooltip(font,rows,x,y);
    }
    private void tip(GuiGraphics g,String s,int x,int y){g.renderTooltip(font,Component.literal(s),x,y);}
    private void list(GuiGraphics g,int x,int y){
        int mx=x-leftPos,my=y-topPos,hover=-1,offset=recipes.first();
        g.pose().pushPose();g.pose().translate(leftPos,topPos,450);
        frame(g);text(g,(started()?"下批工艺":"生产工艺")+"  /  "+title.getString(),12,7,LIGHT);
        text(g,"×",210,7,LIGHT);
        area(g,10,23,208,15,in(mx,my,10,23,208,15)?EDGE:BAND);
        if(val(0)<0)area(g,10,23,2,15,MINT);
        text(g,"自动匹配  ·  按放入的原料生产",15,26,MINT);
        for(int i=0;i<ROWS&&i+offset<jobs.size();i++){
            int row=i+offset,top=42+i*23;var r=jobs.get(row);
            boolean hit=!recipes.dragging()&&in(mx,my,10,top,197,22);
            if(hit)hover=row;
            area(g,10,top,197,22,hit?EDGE:row==val(0)?0xff215252:BAND);
            if(row==val(0))area(g,10,top,2,22,MINT);
            String summary=r.title();
            if(r.produce.length>0){
                g.renderItem(new ItemStack(Industry.item("fluid_canister")),14,top+3);
                if(r.outputs.length>0)summary+=" §7+ "+r.outputs[0].stack().getHoverName().getString();
            }else g.renderItem(r.outputs[0].stack(),14,top+3);
            String secs=baseSeconds(r.ticks)+"s";
            text(g,font.plainSubstrByWidth(summary,164-font.width(secs)),35,top+2,r.produce.length>0?MINT:LIGHT);
            text(g,secs,203-font.width(secs),top+2,GOLD);
            text(g,font.plainSubstrByWidth(recipeLine(r),168),35,top+12,SUB);
        }
        if(jobs.size()>ROWS)recipes.draw(g,mx,my);
        text(g,started()?"本批继续，选好后下批生效":"单击选择工艺",11,208,SUB);
        String range=(offset+1)+"–"+Math.min(jobs.size(),offset+ROWS)+" / "+jobs.size();
        text(g,range,217-font.width(range),208,GOLD);
        g.pose().popPose();
        if(hover>=0){g.pose().pushPose();g.pose().translate(0,0,480);detail(g,jobs.get(hover),x,y);g.pose().popPose();}
    }
    @Override public void render(GuiGraphics g,int x,int y,float delta){
        super.render(g,x,y,delta);
        if(picker){list(g,x,y);return;}
        int mx=x-leftPos,my=y-topPos;
        if(trial!=null){
            g.pose().pushPose();g.pose().translate(leftPos,topPos,450);
            trial.draw(g,mx,my);
            g.pose().popPose();
            trial.tooltip(g,x,y);
            return;
        }
        if(stock!=null){
            g.pose().pushPose();g.pose().translate(leftPos,topPos,450);
            frame(g);stock.draw(g,mx,my);
            g.pose().popPose();
            stock.tooltip(g,x,y);
            return;
        }
        if(advanced()&&TrialTab.hit(leftPos,mx,my)){
            tip(g,"调整下批工艺和生产设置",x,y);
        }else if(in(mx,my,100,5,118,12)&&!statusHelp().isEmpty()){
            g.renderComponentTooltip(font,List.of(Component.literal("§6"+status(current())),Component.literal(statusHelp())),x,y);
        }else if(in(mx,my,10,23,154,15)){
            if(started()&&val(0)<0)tip(g,"本批继续，下批按原料自动匹配。点击指定下批工艺。",x,y);
            else if(selected()==null)tip(g,"点击选择工艺，也可直接放入原料自动匹配。",x,y);
            else detail(g,selected(),x,y);
        }else if(in(mx,my,73,42,72,45)){
            var lines=new ArrayList<Component>();
            if(started()){
                var batch=BatchReading.read(current(),d);
                lines.add(Component.literal("§b本批 "+current().title()+" · "+batch.percent()+"% · 还需 "+batch.remaining()+" FE"));
                lines.add(Component.literal("§7已扣本批原料，剩料随时可取。"));
            }else if(current()!=null)lines.add(Component.literal("§7开始生产时才扣一批原料。"));
            if(IndustryClient.recipeBook!=null&&my<74){
                lines.add(Component.literal("§6点击查看 JEI 配方"));
                lines.add(Component.literal("配方旁的 + 可选工艺并补料，Shift 最多补 8 批。"));
            }
            if(!lines.isEmpty())g.renderComponentTooltip(font,lines,x,y);
        }else if(in(mx,my,147,76,69,13)){
            if(nextGate()>0)tip(g,"查看"+(started()?"下批":"此")+"工艺所需的研究",x,y);
            else if(canSupply())g.renderComponentTooltip(font,restockHelp(),x,y);
        }else if(in(mx,my,10,113,208,16)&&dry())tip(g,"主产物的理论速度，要电够用、进出料不堵才能达到",x,y);
        else if(in(mx,my,10,113,208,16)){
            boolean input=mx<114;
            g.renderComponentTooltip(font,List.of(
                Component.literal("§b"+(input?"进液":"出液")+"   "+val(input?7:8)+" / 16,000 mB"),
                Component.literal("鼠标拿起便携液罐，左键点液槽，把液体抽进罐里。"),
                Component.literal(input?"右键点进液槽，把罐里的液体灌进去。":"§7出液槽只能往外抽。"),
                Component.literal("§6光标上没拿东西时，Shift + 右键可倒掉槽里液体")),x,y);
        }
        else if(in(mx,my,197,57,19,19)&&!menu.slots.get(8).hasItem())tip(g,"超频速度翻倍，节能省电 40%。换模块从下批生效。",x,y);
        else if(dockButton(mx,my)||(stockButton(mx,my)&&dock!=null&&dock.visible(selected()))){
            g.renderComponentTooltip(font,dock.hints(),x,y);
        }
        else if(stockButton(mx,my)){
            tip(g,started()?"查看剩料和下批缺口":"查看库存和缺料",x,y);
        }
        else if(in(mx,my,137,97,81,15))tip(g,"本机累计完成 "+Integer.toUnsignedString(combined(11))+" 批",x,y);
        else if(in(mx,my,9,90,208,22))tip(g,"把发电设备或配电端子贴着机器放就能供电。红石信号可停机",x,y);
        else renderTooltip(g,x,y);
    }
    private void send(int k){if(minecraft!=null&&minecraft.gameMode!=null)minecraft.gameMode.handleInventoryButtonClick(menu.containerId,k);}
    @Override public boolean mouseClicked(double x,double y,int button){
        double mx=x-leftPos,my=y-topPos;
        inventoryButtons.remove(button);
        if(trial!=null){
            if(button==0&&!trial.click(mx,my,hasShiftDown()))trial=null;
            return true;
        }
        if(stock!=null){
            if(button==0&&StockPage.back(mx,my))stock=null;
            return true;
        }
        if(picker){
            if(button==0&&jobs.size()>ROWS&&recipes.press(mx,my))return true;
            if(button==0&&in(mx,my,10,23,208,15))send(1);
            else if(button==0&&in(mx,my,10,42,197,23*ROWS)){
                int idx=recipes.first()+(int)((my-42)/23);
                if(idx>=jobs.size()||(int)(my-42)%23==22)return true;
                send(idx+10);
            }else if(button!=1&&in(mx,my,0,0,imageWidth,imageHeight)&&!in(mx,my,202,3,21,16))return true;
            picker=false;recipes.release();return true;
        }
        if(advanced()&&TrialTab.hit(leftPos,mx,my)){
            if(button==0&&menu.getCarried().isEmpty()){
                enterPage();
                trial=new TrialPage(menu,font,this::send);
            }
            return true;
        }
        if(stockButton(mx,my)||dockButton(mx,my)){
            if(button==0&&menu.getCarried().isEmpty()){enterPage();stock=new StockPage(font,menu,selected(),dock);}
            return true;
        }
        if(in(mx,my,10,23,154,15)){
            if(button==0&&menu.getCarried().isEmpty()){
                enterPage();picker=true;recipes.reset(val(0)-2);
            }
            return true;
        }
        if(in(mx,my,169,23,49,15)){if(button==0)send(0);return true;}
        if(button==0&&IndustryClient.recipeBook!=null&&in(mx,my,73,42,72,32)){
            if(menu.getCarried().isEmpty())IndustryClient.recipeBook.accept(menu.key);
            return true;
        }
        if(button==0&&in(mx,my,147,76,69,13)){
            if(menu.getCarried().isEmpty()){
                if(nextGate()>0)send(PanelMenu.ORDER);
                else if(canSupply())send((val(0)<0?200+val(1)*2:4)+(hasShiftDown()?1:0));
            }
            return true;
        }
        if(!dry()&&in(mx,my,10,113,208,16)){
            if(menu.getCarried().getItem() instanceof Canister){
                if(button==0)send(mx<114?6:7);
                else if(button==1&&mx<114)send(8);
            }else if(menu.getCarried().isEmpty()&&button==1&&hasShiftDown())send(mx<114?2:3);
            return true;
        }
        inventoryButtons.add(button);
        return super.mouseClicked(x,y,button);
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy){
        if(button==0&&picker){recipes.drag(y-topPos);return true;}
        if(button==0&&trial!=null){trial.drag(y-topPos);return true;}
        if(modal()||!inventoryButtons.contains(button))return true;
        return super.mouseDragged(x,y,button,dx,dy);
    }
    @Override public boolean mouseReleased(double x,double y,int button){
        if(button==0){
            recipes.release();
            if(trial!=null)trial.release();
        }
        if(!inventoryButtons.remove(button)||modal())return true;
        return super.mouseReleased(x,y,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double h,double v){
        if(trial!=null){trial.wheel(v);return true;}
        if(stock!=null)return true;
        if(!picker)return super.mouseScrolled(x,y,h,v);
        recipes.wheel(v);
        return true;
    }
    @Override public boolean keyPressed(int key,int code,int mods){
        if(modal()){
            if(key==256||minecraft.options.keyInventory.matches(key,code)){picker=false;recipes.release();stock=null;trial=null;}
            return true;
        }
        return super.keyPressed(key,code,mods);
    }
}
