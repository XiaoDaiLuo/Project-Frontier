package dev.frontier.industry;

import java.util.*;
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
    private int offset;
    private static final int ROWS=7;
    Dashboard(PanelMenu menu,Inventory inv,Component name){
        super(menu,inv,name);
        jobs=Catalog.list(menu.key);d=menu.data;
        dock=DockProgress.create(menu,jobs);
        imageWidth=228;imageHeight=224;
    }
    private int val(int i){return d.get(i);}
    private int combined(int i){return (val(i)&65535)|((val(i+1)&65535)<<16);}
    private void text(GuiGraphics g,String s,int x,int y,int c){g.drawString(font,s,x,y,c,false);}
    static void area(GuiGraphics g,int x,int y,int w,int h,int c){g.fill(x,y,x+w,y+h,c);}
    static boolean in(double mx,double my,int x,int y,int w,int h){return mx>=x&&mx<x+w&&my>=y&&my<y+h;}
    private static boolean stockButton(double x,double y){return in(x,y,94,97,40,15);}
    private boolean dockButton(double x,double y){
        return dock!=null&&dock.visible(selected())&&in(x,y,137,97,81,15);
    }
    private boolean modal(){return stock!=null||picker||trial!=null;}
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
    private Catalog.Process selected(){int idx=val(0)>=0?val(0):val(1);return idx<0||idx>=jobs.size()?null:jobs.get(idx);}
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
    @Override protected void renderBg(GuiGraphics g,float partial,int x,int y){
        if(modal())return;
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        int mx=x-leftPos,my=y-topPos;
        frame(g);
        text(g,title.getString(),11,7,LIGHT);
        String status=PlantEntity.STATES[Mth.clamp(val(2),0,PlantEntity.STATES.length-1)];
        text(g,status,216-font.width(status),7,val(2)==1?MINT:val(2)==0?SUB:ALERT);
        var job=selected();
        dev.frontier.client.FrontierUi.button(g,10,23,154,15,in(mx,my,10,23,154,15)?1:0);
        text(g,val(0)<0?"自动":"固定",14,26,val(0)<0?SUB:GOLD);
        text(g,job==null?"选择工艺":font.plainSubstrByWidth(job.title(),102),43,26,LIGHT);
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
        if(IndustryClient.recipeBook!=null&&in(mx,my,73,45,72,23)){
            dev.frontier.client.FrontierUi.button(g,73,45,72,23,2);text(g,"查工艺",95,49,MINT);
        }else text(g,pct+"%",96,49,MINT);
        dev.frontier.client.FrontierUi.bar(g,76,62,60,6,pct/100f,0);
        text(g,">",137,60,SUB);
        text(g,batch.rate().watts()+" FE/t",80,73,SUB);
        int response=menu.response.get();
        String restock=switch(response){
            case -1->"先固定工艺";case -2->"缺少原料";case -3->"空间不足";case -4->"已满足";
            case -5->"未转移";case -6->"只需送液";case -7->"查看许可";
            default->response>9000?(response-9000)+" mB":response>0?"已备 "+response+" 批":"补料 +";
        };
        dev.frontier.client.FrontierUi.button(g,147,76,69,13,in(mx,my,147,76,69,13)?1:response>0?2:0);
        text(g,restock,181-font.width(restock)/2,78,response<0?ALERT:response>0?MINT:LIGHT);
        int stored=combined(4),capacity=Math.max(16000,Catalog.DATA.machines.get(menu.key)*300);
        dev.frontier.client.FrontierUi.bar(g,11,91,205,5,stored/(float)capacity,1);
        String charge=stored+" FE";
        if(font.width("电量 "+charge)<=80)charge="电量 "+charge;
        text(g,charge,11,100,GOLD);
        boolean detail=stockButton(mx,my);
        dev.frontier.client.FrontierUi.button(g,94,97,40,15,detail?1:0);
        area(g,94,97,2,15,GOLD);
        text(g,"查用料",114-font.width("查用料")/2,100,detail?LIGHT:GOLD);
        if(dock!=null&&dock.visible(job))dock.badge(g,font,dockButton(mx,my));
        else{
            String total=Integer.toUnsignedString(combined(11))+" 批";
            String done="已完成 "+total;
            if(font.width(done)>79)done=font.width("完成 "+total)<=79?"完成 "+total:total;
            text(g,done,216-font.width(done),100,SUB);
        }
        if(dry()){
            dev.frontier.client.FrontierUi.card(g,10,113,208,16);
            int duration=batch.rate().duration();
            if(job==null||duration<=0||job.outputs.length==0)text(g,"选择工艺后可从背包补料",16,117,SUB);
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
        TrialTab.draw(g,font,leftPos,mx,my,val(21));
        g.pose().popPose();
    }
    private static String baseSeconds(int ticks){
        return ticks%20==0?Integer.toString(ticks/20):BatchReading.seconds(ticks);
    }
    private static String recipeLine(Catalog.Process job){
        StringJoiner s=new StringJoiner(" + ");
        for(var a:job.inputs)s.add(a.stack().getHoverName().getString()+"×"+a.count);
        for(var a:job.consume)s.add(a.volume().getHoverName().getString()+" "+a.count+"mB");
        return s.toString();
    }
    private void detail(GuiGraphics g,Catalog.Process job,int x,int y){
        var rows=new ArrayList<Component>();
        rows.add(Component.literal("§6每批投入"));
        for(var a:job.inputs)rows.add(Component.literal("  "+a.stack().getHoverName().getString()+" × "+a.count));
        for(var a:job.consume)rows.add(Component.literal("§b  "+a.volume().getHoverName().getString()+" "+a.count+" mB"));
        rows.add(Component.literal("§a每批产出"));
        for(var a:job.outputs)rows.add(Component.literal("  "+a.stack().getHoverName().getString()+" × "+a.count));
        for(var a:job.produce)rows.add(Component.literal("§b  "+a.volume().getHoverName().getString()+" "+a.count+" mB"));
        if(job.machine.equals("quench"))rows.add(Component.literal("§6正下方需要完整熔岩源，不消耗。"));
        rows.add(Component.literal("§7基础 "+baseSeconds(job.ticks)+" 秒 · "+job.basePower()+" FE/t"));
        if(job==selected()){
            var batch=BatchReading.read(job,d);
            var active=batch.rate();
            if(active.ticks()!=job.ticks||active.watts()!=job.basePower()||active.step()!=1)
                rows.add(Component.literal("§b"+(batch.progress()>0?"本批 ":"当前 ")+BatchReading.seconds(active.duration())
                        +" 秒 · "+active.watts()+" FE/t · "+batch.cost()+" FE"));
        }
        g.renderComponentTooltip(font,rows,x,y);
    }
    private void tip(GuiGraphics g,String s,int x,int y){g.renderTooltip(font,Component.literal(s),x,y);}
    private void list(GuiGraphics g,int x,int y){
        int mx=x-leftPos,my=y-topPos,hover=-1;
        g.pose().pushPose();g.pose().translate(leftPos,topPos,450);
        frame(g);text(g,"生产工艺  /  "+title.getString(),12,7,LIGHT);
        text(g,"×",210,7,LIGHT);
        area(g,10,23,208,15,in(mx,my,10,23,208,15)?EDGE:BAND);
        text(g,"自动匹配  ·  依原料选取",15,26,MINT);
        for(int i=0;i<ROWS&&i+offset<jobs.size();i++){
            int row=i+offset,top=42+i*23;var r=jobs.get(row);
            boolean hit=in(mx,my,10,top,201,22);
            if(hit)hover=row;
            area(g,10,top,201,22,hit?EDGE:row==val(0)?0xff215252:BAND);
            if(row==val(0))area(g,10,top,2,22,MINT);
            String summary=r.title();
            if(r.produce.length>0){
                g.renderItem(new ItemStack(Industry.item("fluid_canister")),14,top+3);
                if(r.outputs.length>0)summary+=" §7+ "+r.outputs[0].stack().getHoverName().getString();
            }else g.renderItem(r.outputs[0].stack(),14,top+3);
            text(g,font.plainSubstrByWidth(summary,137),35,top+2,r.produce.length>0?MINT:LIGHT);
            String secs=baseSeconds(r.ticks)+"s";
            text(g,secs,205-font.width(secs),top+2,GOLD);
            text(g,font.plainSubstrByWidth(recipeLine(r),171),35,top+12,SUB);
        }
        area(g,214,42,3,160,BLACK);int h=160*ROWS/Math.max(ROWS,jobs.size());
        area(g,214,42+(160-h)*offset/Math.max(1,jobs.size()-ROWS),3,h,MINT);
        text(g,"滚轮翻页  ·  单击固定工艺",11,208,SUB);
        text(g,(offset+1)+" / "+jobs.size(),171,208,GOLD);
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
        if(TrialTab.hit(leftPos,mx,my)){
            tip(g,"试制 · 查投产许可、改良工艺和限制批数",x,y);
        }else if(in(mx,my,10,23,154,15)){
            if(selected()==null)tip(g,"选择并固定工艺，防止混线",x,y);
            else detail(g,selected(),x,y);
        }else if(IndustryClient.recipeBook!=null&&in(mx,my,73,45,72,23)){
            g.renderComponentTooltip(font,List.of(Component.literal("§6查看这台机器的全部 JEI 工艺"),
                Component.literal("点配方旁的 + 固定工艺并补料。"),
                Component.literal("§7Shift 最多补 8 批，流体另送。")),x,y);
        }else if(in(mx,my,147,76,69,13)){
            g.renderComponentTooltip(font,List.of(Component.literal("§6从背包补足原料"),
                Component.literal("单击补至 1 批，Shift 补至最多 8 批。"),
                Component.literal("§7先固定工艺，液体通过管网另送。"),
                Component.literal("§7不使用带自定义数据的物品。")),x,y);
        }else if(in(mx,my,10,113,208,16)&&dry())tip(g,"主产物理论速度 · 供电充足且输入输出畅通",x,y);
        else if(in(mx,my,10,113,208,16)){
            boolean input=mx<114;
            g.renderComponentTooltip(font,List.of(
                Component.literal("§b"+(input?"进液":"出液")+"   "+val(input?7:8)+" / 16,000 mB"),
                Component.literal("拿起便携液罐，左击液槽抽出。"),
                Component.literal(input?"右击进液槽可将液体灌入。":"§7出液槽只能抽取。"),
                Component.literal("§6空光标 Shift + 右键丢弃余液")),x,y);
        }
        else if(in(mx,my,197,57,19,19)&&!menu.slots.get(8).hasItem())tip(g,"超频模块 2 倍速度 / 节能模块节电 40%",x,y);
        else if(dockButton(mx,my)||(stockButton(mx,my)&&dock!=null&&dock.visible(selected()))){
            g.renderComponentTooltip(font,dock.hints(),x,y);
        }
        else if(stockButton(mx,my)){
            g.renderComponentTooltip(font,List.of(Component.literal("§6查用料 · 本机原料与缺口"),
                Component.literal("六个进料槽、进液、每批缺口和出口余量"),
                Component.literal(selected()==null?"§e左上角固定工艺，或投入材料自动匹配。":"§7仅供查看，不会移动物品。")),x,y);
        }
        else if(in(mx,my,137,97,81,15))tip(g,"本机累计完成 "+Integer.toUnsignedString(combined(11))+" 批",x,y);
        else if(in(mx,my,9,90,208,22))tip(g,"能量由相邻电源或配电端子输入，红石信号可停机",x,y);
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
            if(button==0&&in(mx,my,10,23,208,15))send(1);
            else if(button==0&&in(mx,my,10,42,201,23*ROWS)){
                int idx=offset+(int)((my-42)/23);
                if(idx<jobs.size())send(idx+10);
            }
            picker=false;return true;
        }
        if(TrialTab.hit(leftPos,mx,my)){
            if(button==0&&menu.getCarried().isEmpty()){
                enterPage();
                trial=new TrialPage(menu,font,this::send);
            }
            return true;
        }
        if(stockButton(mx,my)||dockButton(mx,my)){
            if(button==0){enterPage();stock=new StockPage(font,menu,selected(),dock);}
            return true;
        }
        if(in(mx,my,10,23,154,15)){enterPage();picker=true;offset=Mth.clamp(val(0)-2,0,Math.max(0,jobs.size()-ROWS));return true;}
        if(in(mx,my,169,23,49,15)){send(0);return true;}
        if(button==0&&IndustryClient.recipeBook!=null&&in(mx,my,73,45,72,23)){
            IndustryClient.recipeBook.accept(menu.key);return true;
        }
        if(button==0&&in(mx,my,147,76,69,13)){send(hasShiftDown()?5:4);return true;}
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
        if(modal()||!inventoryButtons.contains(button))return true;
        return super.mouseDragged(x,y,button,dx,dy);
    }
    @Override public boolean mouseReleased(double x,double y,int button){
        if(!inventoryButtons.remove(button)||modal())return true;
        return super.mouseReleased(x,y,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double h,double v){
        if(stock!=null||trial!=null)return true;
        if(!picker)return super.mouseScrolled(x,y,h,v);
        offset=Mth.clamp(offset-(int)Math.signum(v),0,Math.max(0,jobs.size()-ROWS));return true;
    }
    @Override public boolean keyPressed(int key,int code,int mods){
        if(modal()){
            if(key==256||minecraft.options.keyInventory.matches(key,code)){picker=false;stock=null;trial=null;}
            return true;
        }
        return super.keyPressed(key,code,mods);
    }
}
