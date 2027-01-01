package dev.frontier.industry;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.Item;
import static dev.frontier.industry.Dashboard.*;
import static dev.frontier.industry.ProductionPlan.ARK_LOTS;

/**
 * A projection of the open menu. The four marks measure unspent stock.
 * The current ship has already consumed its parts at the first powered step.
 * Nothing here reserves items, changes a recipe or looks through an unloaded hatch.
 */
final class DockProgress {
    private final PanelMenu menu;
    private final Catalog.Process recipe;
    private final Set<Item> exclusive=new HashSet<>();
    private StockReadout view;
    private boolean preview;
    private int batches,completeFor,changedFor,oldLots;

    static DockProgress create(PanelMenu menu,List<Catalog.Process> choices){
        if(!"uplink".equals(menu.key))return null;
        for(var r:choices)if(r.outputs.length==1&&ProductionPlan.ARK.equals(r.outputs[0].key))
            return new DockProgress(menu,r,choices);
        return null;
    }
    private DockProgress(PanelMenu menu,Catalog.Process recipe,List<Catalog.Process> choices){
        this.menu=menu;
        this.recipe=recipe;
        for(var part:recipe.inputs)exclusive.add(part.item());
        for(var r:choices)if(r!=recipe)for(var part:r.inputs)exclusive.remove(part.item());
    }
    private boolean identifiable(){
        if(menu.getSlot(6).getItem().is(recipe.outputs[0].item()))return true;
        for(int i=0;i<BatchStock.SLOTS;i++)if(exclusive.contains(menu.getSlot(i).getItem().getItem()))return true;
        return false;
    }

    /** Called once per client tick, even while the user is directly filling slots.
     * Only announce a commit seen in this open menu, never infer a historical
     * ship count from the shared counter for all four processes. */
    void update(Catalog.Process selected){
        var data=menu.data;
        int total=(data.get(11)&65535)|((data.get(12)&65535)<<16);
        boolean committed=view!=null&&!preview&&view.progress>0&&total==batches+1
                &&data.get(3)<view.progress&&(selected==recipe||selected==null);
        batches=total;
        if(completeFor>0)completeFor--;
        if(changedFor>0)changedFor--;
        preview=selected==null;
        if((!preview&&selected!=recipe)||(preview&&!committed&&completeFor==0&&!identifiable())){
            view=null;
            completeFor=changedFor=0;
            return;
        }
        var next=new StockReadout(menu,recipe);
        if(committed){
            completeFor=90;
            changedFor=0;
        }else if(view!=null&&view.lots!=next.lots){
            oldLots=view.lots;
            changedFor=45;
        }
        view=next;
    }
    boolean visible(Catalog.Process selected){return view!=null&&(preview?selected==null:selected==recipe);}
    StockReadout current(){return view;}
    boolean preview(){return preview;}
    boolean reached(int lot){return changedFor>0&&oldLots<lot&&view.lots>=lot;}
    int missing(int row){return view.needs[row].missingAt(view.perLot[row]*view.next);}
    int waterDeficit(){return view.needs[view.perLot.length].missing();}
    int productCount(){return view.outlets[0].mismatch()?0:view.outlets[0].occupied();}
    int percent(){return view.percent;}
    int seconds(){return view.seconds;}
    boolean inFlight(){return !preview&&view.progress>0;}
    boolean completed(){return completeFor>0&&!inFlight();}
    /** Number of solid types short of the next shared threshold, not units. */
    int missingTypes(){
        int count=0;
        for(int i=0;i<view.perLot.length;i++)if(missing(i)>0)count++;
        return count;
    }
    boolean jammed(){
        if(view.occupied<BatchStock.SLOTS)return false;
        for(int i=0;i<view.perLot.length;i++)if(view.needs[i].have()==0)return true;
        return false;
    }

    String headline(){
        if(completed())return "方舟完工";
        if(inFlight())return "总装 "+percent()+"%";
        if(changedFor>0&&oldLots<view.lots)return "第 "+view.lots+" 轮备齐";
        if(changedFor>0&&view.lots<oldLots)return "剩料 "+view.lots+"/"+ARK_LOTS;
        if(productCount()>0&&view.lots<ARK_LOTS)return "方舟待取 ×"+productCount();
        if(preview)return "方舟预览";
        if(view.lots==ARK_LOTS)return "四轮备齐";
        return "备件 "+view.lots+"/"+ARK_LOTS;
    }
    String activity(){
        if(completed())return productCount()>0?"完工，请取成品":"完工，成品已取走";
        if(inFlight())return "总装 "+percent()+"%"+(view.state==1?" · 还剩 "+seconds()+" 秒":"");
        if(changedFor>0||view.lots==ARK_LOTS)return headline();
        return "第 "+view.next+"/"+ARK_LOTS+" 轮缺 "+missingTypes()+" 种零件";
    }
    String state(){
        if(inFlight())return PlantEntity.STATES[view.state];
        if(view.state==4||view.state==5||view.state==8)return PlantEntity.STATES[view.state];
        if(jammed())return view.extra>0?"清掉多余材料":"把同类叠一起";
        if(view.blocked)return "请取走产物";
        if(completed())return "剩料 "+view.lots+"/"+ARK_LOTS;
        if(preview)return "没选工艺，仅预览";
        if(view.wrongLiquid)return "请放掉错误液体";
        if(view.lots==ARK_LOTS&&waterDeficit()>0)return "缺水 "+waterDeficit()+" mB";
        return PlantEntity.STATES[view.state];
    }
    int stateColor(){
        if(view.state>=2||!inFlight()&&(jammed()||view.blocked||view.wrongLiquid))return ALERT;
        if(completed()||view.state==1)return MINT;
        return preview?GOLD:SUB;
    }
    void badge(GuiGraphics g,Font font,boolean over){
        area(g,137,97,81,15,over?EDGE:BAND);
        String label=font.plainSubstrByWidth(headline(),77);
        int tone=completed()||inFlight()||view.lots==ARK_LOTS?MINT:GOLD;
        g.drawString(font,label,177-font.width(label)/2,98,over?LIGHT:tone,false);
        for(int i=1;i<=ARK_LOTS;i++)
            area(g,139+(i-1)*19,109,18,2,reached(i)?LIGHT:i<=view.lots?MINT:i==view.next?GOLD:BLACK);
    }
    List<Component> hints(){
        var lines=new ArrayList<Component>();
        lines.add(Component.literal("§6方舟备料 · "+activity()));
        if(preview)lines.add(Component.literal("§e现在只是预览。请点左上角选方舟工艺。"));
        lines.add(Component.literal((inFlight()?"下批备件 ":"备件 ")+view.lots+"/"+ARK_LOTS+"  ·  "+state()));
        if(view.lots<ARK_LOTS){
            for(int r=0;r<view.perLot.length;r++)if(missing(r)>0)
                lines.add(Component.literal("  "+view.parts[r].name()+"  §e+"+missing(r)));
        }
        lines.add(Component.literal("§b还缺水 "+waterDeficit()+" mB  ·  "+view.watts+" FE/t"));
        lines.add(Component.literal("§7开工时扣除零件和水，余料随时可取。"));
        lines.add(Component.literal("§7本机全部工艺共完成 "+Integer.toUnsignedString(batches)+" 批"));
        lines.add(Component.literal("§a点击查看六种零件明细"));
        return lines;
    }
}
