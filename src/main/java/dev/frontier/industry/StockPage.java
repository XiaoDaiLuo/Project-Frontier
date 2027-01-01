package dev.frontier.industry;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import static dev.frontier.industry.Dashboard.*;

/** Read-only view inside the existing container rectangle. No extra slots,
 * screen replacement, recipe transfer, packet or client-side world query. */
final class StockPage {
    private final Font font;
    private final PanelMenu menu;
    private final DockProgress dock;
    private final List<Component> tips=new ArrayList<>();
    private StockReadout s;
    private int pointerX=Integer.MIN_VALUE,pointerY;
    private boolean moved;

    StockPage(Font font,PanelMenu menu,Catalog.Process selected,DockProgress dock){
        this.font=font;this.menu=menu;this.dock=dock;
        if(dock!=null&&!dock.visible(selected))dock.update(selected);
        refresh(selected);
    }
    void refresh(Catalog.Process selected){
        s=dock!=null&&dock.visible(selected)?dock.current():new StockReadout(menu,selected);
    }
    private boolean assembly(){return dock!=null&&dock.current()==s;}
    static boolean back(double x,double y){return in(x,y,177,4,41,14);}
    private void text(GuiGraphics g,String value,int x,int y,int c){g.drawString(font,value,x,y,c,false);}
    private void right(GuiGraphics g,String value,int edge,int y,int c){text(g,value,edge-font.width(value),y,c);}
    private void center(GuiGraphics g,String value,int x,int y,int c){text(g,value,x-font.width(value)/2,y,c);}
    private void explain(String... lines){
        for(String line:lines)if(!line.isEmpty())tips.add(Component.literal(line));
    }
    void tooltip(GuiGraphics g,int x,int y){
        if(!moved||tips.isEmpty())return;
        g.pose().pushPose();g.pose().translate(0,0,480);
        g.renderComponentTooltip(font,tips,x,y);
        g.pose().popPose();
    }
    private static String level(int n){return n==ProductionPlan.ARK_LOTS?"整船":n+"/"+ProductionPlan.ARK_LOTS;}

    void draw(GuiGraphics g,int x,int y){
        // Opening click lands on an ingredient row. Let players read the
        // complete table first, then show details on deliberate movement.
        if(pointerX==Integer.MIN_VALUE){pointerX=x;pointerY=y;}
        if(Math.abs(pointerX-x)>1||Math.abs(pointerY-y)>1)moved=true;
        tips.clear();
        center(g,"查用料",22,7,MINT);
        area(g,40,6,1,10,EDGE);
        boolean preview=assembly()&&dock.preview();
        text(g,preview?"预览":s.queued?"下批":s.fixed?"固定":"自动",46,7,preview||s.fixed?GOLD:SUB);
        text(g,s.job==null?"等待匹配":font.plainSubstrByWidth(s.job.title(),99),71,7,LIGHT);
        if(preview&&in(x,y,43,4,127,15))explain("§6只是预览方舟用料，还没选定工艺。",
                "返回后点左上角，固定为「拓境号方舟」。","§7此页不会切换工艺或移动物品。");
        area(g,177,4,41,14,back(x,y)?EDGE:INK);
        dev.frontier.client.FrontierUi.button(g,177,4,41,14,back(x,y)?1:0);
        center(g,"返回",197,7,back(x,y)?GOLD:LIGHT);
        if(back(x,y))explain("返回机器面板","§7也可按 Esc 或背包键");
        if(s.job==null){
            empty(g,x,y);
            return;
        }
        if(s.ark())stages(g,x,y);
        else{
            dev.frontier.client.FrontierUi.card(g,10,23,208,16);
            text(g,(s.started?"余料占 ":"进料槽 ")+s.occupied+" / 6",15,27,LIGHT);
            String info=s.wrongLiquid?"液体不对":s.extra!=0?"用不到的物品占 "+s.extra+" 槽":
                    s.job.consume.length>0?"进液 "+s.tank+" mB":s.job.machine.equals("quench")?"需要熔岩源":"只需固体原料";
            right(g,info,213,27,s.extra>0||s.wrongLiquid?ALERT:SUB);
            if(in(x,y,10,23,208,16)){
                explain("§6只算本机的六个进料槽和进液罐");
                for(int i=0;i<s.slots.length;i++)if(s.unrelated[i])
                    explain("§c"+(i+1)+" 号槽  "+s.slots[i].getHoverName().getString()+" ×"+s.slots[i].getCount());
                if(s.tank>0)explain("进液  "+s.liquid+" "+s.tank+" mB");
            }
        }
        text(g,"原料",12,43,SUB);
        right(g,"现有",117,43,SUB);
        right(g,s.ark()?"整船":"每批",146,43,SUB);
        right(g,s.ark()?"总差":"还差",176,43,SUB);
        right(g,s.ark()?(s.lots==ProductionPlan.ARK_LOTS?"备齐":"到"+level(s.next)):"可做",215,43,s.ark()?GOLD:SUB);
        if(in(x,y,10,40,208,13)){
            explain("§6现有数把六个槽里的同种物品加在一起","还差是按做一整批来算的。");
            if(s.ark())explain("§e最后一列是下一轮还要补进的件数。","§7每行的四段小条表示现有量够几轮。","§7水按整艘船算，不影响配件进度条。");
            else explain("§7可做是指这项材料够做几批。");
        }
        for(int i=0;i<s.parts.length;i++)ingredient(g,i,x,y);
        if(s.layout.previewAt()>=0)preview(g,s.layout.previewAt(),x,y);
        for(int i=0;i<s.products.length;i++)output(g,i,x,y);

        dev.frontier.client.FrontierUi.card(g,10,178,208,16);
        text(g,s.queued?"下批":s.progress>0?"本批":s.ark()?"总装":"耗电",13,182,GOLD);
        text(g,s.watts+" FE/t",41,182,LIGHT);
        right(g,assembly()&&dock.inFlight()?"还需 "+s.remaining+" FE":s.cost+" FE/批",214,182,GOLD);
        if(in(x,y,10,178,208,16)){
            explain("§6"+switch(s.module){case 1->"超频模块";case 2->"节能模块";default->"常规功率";},
                    "机内储能  "+s.stored+" FE",(s.progress>0?"本批还需 ":"每批需要 ")+s.remaining+" FE",
                    s.progress>0?"§7换模块从下批生效。":"§7可以边供电边生产。");
            if(s.ark())explain("整船总装耗电 "+s.cost+" FE","§7发射所需电量另计。");
        }
        if(assembly()){
            dockStatus(g,x,y);
            return;
        }
        dev.frontier.client.FrontierUi.card(g,10,197,208,18);
        area(g,12,199,2,14,s.batches>0?MINT:GOLD);
        text(g,(s.started?"余料够做 ":"原料够做 ")+s.batches+" 批",16,202,s.batches>0?MINT:LIGHT);
        right(g,(s.queued?"本批 · ":"")+PlantEntity.STATES[s.state],214,202,s.state==1?MINT:s.state==0?SUB:ALERT);
        if(in(x,y,10,197,208,18)){
            explain("§6只计算槽内剩余原料和液体。","§7每批开工时扣料，余料随时可取。","机器状态  "+PlantEntity.STATES[s.state]);
            if(s.job.machine.equals("quench"))explain("§e正下方要有熔岩源，熔岩不会被用掉。");
            if(s.blocked)explain("§c请检查标红的出口。");
            if(s.wrongLiquid)explain("§c进液罐里是"+s.liquid+"，先抽空再供液。");
        }
    }

    private void dockStatus(GuiGraphics g,int x,int y){
        area(g,10,197,208,18,BLACK);
        int tone=dock.stateColor();
        String status=font.plainSubstrByWidth(dock.state(),88);
        int room=214-font.width(status)-21;
        area(g,10,197,2,18,tone);
        text(g,font.plainSubstrByWidth(dock.activity(),room),16,201,dock.completed()?MINT:LIGHT);
        right(g,status,214,201,tone);
        if(dock.inFlight()){
            area(g,13,213,204,2,EDGE);
            area(g,13,213,204*dock.percent()/100,2,MINT);
        }
        if(!in(x,y,10,196,208,20))return;
        explain("§6本机状态 · "+PlantEntity.STATES[s.state],
                "余料够做 "+s.batches+" 批。",
                "进液 "+s.liquid+" "+s.tank+" mB  ·  缺水 "+dock.waterDeficit()+" mB",
                "产物槽内  "+dock.productCount()+" 艘方舟");
        if(dock.inFlight())explain("§b总装 "+dock.percent()+"%  ·  约剩 "+dock.seconds()+" 秒",
                "§7按本批模块连续运转估算。","§a本批已扣料，剩余配件可取。");
        else if(dock.completed())explain("§a刚造好一艘，进度条已按剩余材料更新。");
        if(dock.preview())explain("§e现在只是预览。返回后在左上角固定方舟工艺。");
        if(dock.jammed())explain("§c六个槽都满了，有一种材料放不进来。","请拿走用不到的物品，或把同种物品叠在一起。");
        for(int i=0;i<s.slots.length;i++)if(s.unrelated[i])
            explain("§c"+(i+1)+" 号槽  "+s.slots[i].getHoverName().getString()+" ×"+s.slots[i].getCount());
        if(s.blocked)explain("§c请清空产物槽，并检查出货传送带有没有堵。");
    }

    private void empty(GuiGraphics g,int x,int y){
        area(g,10,25,208,45,BAND);
        center(g,"还没选工艺",114,34,GOLD);
        center(g,"返回后点左上角，选择并固定工艺",114,52,LIGHT);
        preview(g,88,x,y);
        if(s.tank>0)center(g,"进液  "+s.liquid+" "+s.tank+" mB",114,115,MINT);
        area(g,10,139,208,1,EDGE);
        center(g,"自动模式会按放进去的原料挑工艺",114,151,LIGHT);
        center(g,"挑好后，这里会列出用量和还差多少",114,169,SUB);
    }
    private void stages(GuiGraphics g,int x,int y){
        text(g,"备齐 "+s.lots+"/"+ProductionPlan.ARK_LOTS,11,27,LIGHT);
        for(int i=1;i<=ProductionPlan.ARK_LOTS;i++){
            int a=54+41*(i-1);
            boolean done=i<=s.lots;
            boolean active=!done&&i==s.next;
            boolean justReached=assembly()&&dock.reached(i);
            int ink=justReached?LIGHT:done?MINT:active?GOLD:SUB;
            area(g,a,23,40,16,justReached?0xff177665:done?0xff215252:BAND);
            area(g,a,37,40,2,active||done?ink:EDGE);
            center(g,level(i),a+20,26,ink);
            if(in(x,y,a,23,40,16)){
                explain("§6"+level(i)+" · "+(done?"备件已齐":"还需备件"));
                for(int r=0;r<s.perLot.length;r++){
                    int goal=s.perLot[r]*i,missing=s.needs[r].missingAt(goal);
                    explain((missing>0?"§f":"§a")+s.parts[r].name()+"  "+goal+" 件  "+(missing>0?"缺 "+missing:"齐"));
                }
                explain("§7每轮是六种备件的四分之一。","§7总装开工时一次扣齐本批零件和水。");
            }
        }
        if(in(x,y,10,23,44,16))explain("§6本机已备齐 "+s.lots+" / "+ProductionPlan.ARK_LOTS+" 轮",
                "§7和生产规划（J）一致，用传送带直接送进来即可。","§7按剩余库存显示。");
    }

    private void icon(GuiGraphics g,StockReadout.Part p,int y,int height){
        if(p.fluid()){
            int mid=y+height/2;
            area(g,15,mid-3,7,7,MINT);area(g,17,mid-5,3,2,MINT);
            area(g,16,mid-2,2,3,LIGHT);area(g,16,mid+4,5,1,MINT);
        }else{
            g.pose().pushPose();g.pose().translate(13,y+(height-12)/2,0);g.pose().scale(.75f,.75f,1);
            g.renderItem(p.icon(),0,0);
            g.pose().popPose();
        }
    }
    private void ingredient(GuiGraphics g,int row,int x,int y){
        int h=s.layout.height(),top=s.layout.rowStart()+row*h,line=top+(h-8)/2;
        boolean over=in(x,y,10,top,208,h);
        var p=s.parts[row];var need=s.needs[row];
        boolean planting=!p.fluid()&&!s.ark()&&s.job.retains(s.job.inputs[row]);
        boolean wrong=p.fluid()&&s.wrongLiquid;
        area(g,10,top,208,h-1,over?EDGE:row%2==0?BAND:0xff172e39);
        boolean atLot=assembly()&&!p.fluid()&&dock.missing(row)==0;
        area(g,10,top,2,h-1,need.missing()==0?MINT:atLot?GOLD:ALERT);
        icon(g,p,top,h);
        String name=p.name()+(p.fluid()?" mB":"");
        text(g,font.plainSubstrByWidth(name,56),28,line,p.fluid()?MINT:LIGHT);
        right(g,wrong?"错液体":String.valueOf(need.have()),117,line,wrong?ALERT:LIGHT);
        right(g,String.valueOf(need.required()),146,line,SUB);
        right(g,need.missing()==0?"齐":String.valueOf(need.missing()),176,line,need.missing()==0?MINT:ALERT);
        if(!s.ark()){
            if(planting)right(g,"留种",215,line,MINT);
            else right(g,String.valueOf(need.batches()),215,line,need.batches()==s.batches?GOLD:SUB);
        }else if(!p.fluid()){
            int missing=need.missingAt(s.perLot[row]*s.next);
            right(g,missing==0?"齐":"+"+missing,215,line,missing==0?MINT:GOLD);
            // Four separate strokes keep the ratio legible even when just
            // one component has arrived for a distant production stage.
            int lot=s.perLot[row];
            for(int i=0;i<ProductionPlan.ARK_LOTS;i++){
                int left=28+i*14,have=Math.clamp(need.have()-i*lot,0,lot);
                area(g,left,top+h-3,12,1,BLACK);
                if(have>0)area(g,left,top+h-3,Math.max(1,12*have/lot),1,have==lot?MINT:GOLD);
            }
        }else right(g,"另计",215,line,SUB);
        if(!over)return;
        explain("§6"+p.name(),"现有 "+need.have()+" / "+need.required()+p.unit()+"    缺 "+need.missing()+p.unit());
        if(planting)explain("§a种苗可取出，每批不消耗。");
        if(p.fluid()){
            explain((wrong?"§c":"§b")+"进液罐  "+s.liquid+" "+s.tank+" mB");
            if(wrong)explain("§7先抽掉原来的液体，再送入需要的液体。");
            if(s.ark())explain("§7水按整艘船算，不影响配件进度条。");
        }else{
            explain("§7"+s.positions(row));
            if(s.ark()){
                int goal=s.perLot[row]*s.next;
                explain("§e到"+level(s.next)+"  目标 "+goal+" 件  还缺 "+need.missingAt(goal)+" 件",
                        "§b每轮 "+s.perLot[row]+" 件 · 图解中从北数第 "+(row+1)+" 只桶",
                        "§7六个进料口共用原料槽，可以随意分配。");
            }
        }
        if(!planting)explain("§7这项够做 "+need.batches()+" 批");
    }
    private void output(GuiGraphics g,int row,int x,int y){
        int h=s.layout.height(),top=s.layout.outputsAt()+row*h,line=top+(h-8)/2;
        var p=s.products[row];var out=s.outlets[row];
        boolean over=in(x,y,10,top,208,h);
        String unit=p.fluid()?" mB":"";
        String label=p.fluid()?"出液":s.job.outputs.length==1?"产物":"出"+(row+1);
        String status=out.mismatch()?(p.fluid()?"别的液体占着":"别的东西占着"):
                out.blocked()?"需腾出 "+out.missing()+unit:"可放 "+out.free()+unit;
        if(assembly()&&!out.mismatch())status="已有 "+out.occupied()+" · 余 "+out.free();
        area(g,10,top,208,h-1,over?EDGE:out.blocked()?0xff442a2a:BLACK);
        area(g,10,top,2,h-1,out.blocked()?ALERT:GOLD);
        icon(g,p,top,h);
        text(g,label,28,line,GOLD);
        String output=" ×"+out.produced()+unit;
        int room=205-50-font.width(status)-font.width(output);
        text(g,font.plainSubstrByWidth(p.name(),Math.max(0,room))+output,51,line,LIGHT);
        right(g,status,214,line,out.blocked()?ALERT:SUB);
        if(over){
            explain("§6"+(p.fluid()?"出液罐":"产物槽 "+(row+1))+" · "+p.name(),
                    "每批产出 "+out.produced()+p.unit(),
                    "当前  "+s.occupiedBy[row]+" "+out.occupied()+" / "+out.capacity()+p.unit());
            if(out.mismatch())explain("§c请先清空原有内容。");
            else if(out.blocked())explain("§c还需腾出 "+out.missing()+p.unit()+" 空间。");
            else explain("§7现在还能放 "+out.free()+p.unit()+"，没考虑后面运得走多快。");
        }
    }
    private void preview(GuiGraphics g,int top,int x,int y){
        text(g,"六个槽现有",12,top+5,SUB);
        for(int i=0;i<s.slots.length;i++){
            int x0=77+i*23;
            boolean over=in(x,y,x0,top,18,18);
            area(g,x0,top,18,18,s.unrelated[i]?ALERT:over?MINT:EDGE);
            area(g,x0+1,top+1,16,16,BLACK);
            ItemStack item=s.slots[i];
            if(!item.isEmpty()){
                g.renderItem(item,x0+1,top+1);
                g.renderItemDecorations(font,item,x0+1,top+1);
            }
            if(over)explain((i+1)+"号槽  "+(item.isEmpty()?"空":item.getHoverName().getString()+" ×"+item.getCount()),
                    s.unrelated[i]?"§c当前工艺用不到这件物品。":"§7仅供查看，请返回后操作。");
        }
    }
}
