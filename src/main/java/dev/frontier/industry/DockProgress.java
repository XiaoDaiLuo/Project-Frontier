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
 * A projection of the open menu. The four marks are existing stock, not four
 * transfers: PlantEntity leaves the inputs intact until the one final commit.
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
    int percent(){return Math.clamp(100*view.progress/recipe.ticks,0,100);}
    int seconds(){
        int rate=view.module==1?2:1;
        return Math.ceilDiv(Math.max(0,recipe.ticks-view.progress),rate*20);
    }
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
        if(changedFor>0&&oldLots<view.lots)return "第 "+view.lots+" 轮齐套";
        if(changedFor>0&&view.lots<oldLots)return "余料 "+view.lots+"/"+ARK_LOTS;
        if(productCount()>0&&view.lots<ARK_LOTS)return "方舟在槽 ×"+productCount();
        if(preview)return "船坞预览";
        if(view.lots==ARK_LOTS)return "四轮齐套";
        return "备件 "+view.lots+"/"+ARK_LOTS;
    }
    String activity(){
        if(completed())return productCount()>0?"完工 · 成品在槽":"完工 · 出口已空";
        if(inFlight())return "在制 "+percent()+"% · 余 "+seconds()+" 秒";
        if(changedFor>0||view.lots==ARK_LOTS)return headline();
        return "至 "+view.next+"/"+ARK_LOTS+" 缺 "+missingTypes()+" 种";
    }
    String state(){
        if(view.state==4||view.state==5||view.state==8)return PlantEntity.STATES[view.state];
        if(jammed())return view.extra>0?"清理无关物料":"合并同类堆";
        if(view.blocked)return "请腾空产物槽";
        if(completed())return "余料 "+view.lots+"/"+ARK_LOTS;
        if(preview)return "未匹配 · 仅预览";
        if(view.wrongLiquid)return "请先排错液";
        if(view.lots==ARK_LOTS&&waterDeficit()>0)return "缺水 "+waterDeficit()+" mB";
        return PlantEntity.STATES[view.state];
    }
    int stateColor(){
        if(jammed()||view.blocked||view.wrongLiquid||view.state>=2)return ALERT;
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
        lines.add(Component.literal("§6船坞备料 · "+activity()));
        if(preview)lines.add(Component.literal("§e仅预览。请在左上角固定方舟工艺。"));
        lines.add(Component.literal("六种备件齐套 "+view.lots+"/"+ARK_LOTS+"  ·  "+state()));
        if(view.lots<ARK_LOTS){
            for(int r=0;r<view.perLot.length;r++)if(missing(r)>0)
                lines.add(Component.literal("  "+view.parts[r].name()+"  §e+"+missing(r)));
        }
        lines.add(Component.literal("§b尚缺水 "+waterDeficit()+" mB  ·  "+view.watts+" FE/t"));
        lines.add(Component.literal("§7四轮按机内现存量计算，完工才扣料。"));
        lines.add(Component.literal("§7本机全部工艺共完成 "+Integer.toUnsignedString(batches)+" 批"));
        lines.add(Component.literal("§a点击查看六路明细"));
        return lines;
    }
}
