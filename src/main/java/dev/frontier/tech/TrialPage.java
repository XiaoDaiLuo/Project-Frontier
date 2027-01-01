package dev.frontier.tech;

import dev.frontier.client.FrontierUi;
import dev.frontier.client.InventoryScroll;
import dev.frontier.industry.Catalog;
import dev.frontier.industry.PanelMenu;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import static dev.frontier.tech.Production.*;

/** A modal page of the machine console. All commands use the open, server-owned container ID. */
public final class TrialPage {
    private static final int TEXT=0xffedf6f7, SUB=0xffa6c0cb, GREEN=0xff77e9cf, GOLD=0xffffba62, WARN=0xffff997c;
    private final PanelMenu menu;
    private final Font font;
    private final ArrayList<Control> controls = new ArrayList<>();
    private final IntConsumer send;
    private int quantity;
    private boolean showBoard;
    private int forget=-1,drawnIndex=-1;
    private final InventoryScroll boardRows=new InventoryScroll(210,40,131,4);
    private CompoundTag drawn;
    private List<Component> tips=List.of();
    private static final int RETURN=-4,REMOVE=300;

    private record Control(int x, int y, int w, int action) {
        boolean contains(double mx, double my) { return mx>=x && mx<x+w && my>=y && my<y+16; }
    }
    public TrialPage(PanelMenu menu, Font font, IntConsumer send) {
        this.menu=menu;
        this.font=font;
        this.send=send;
        quantity=Math.max(1, val(18));
    }
    private int val(int i){ return menu.data.get(i); }
    private void text(GuiGraphics g, String label, int x, int y, int width, int color) {
        g.drawString(font, font.plainSubstrByWidth(label,width),x,y,color,false);
    }
    private void button(GuiGraphics g, int mx, int my, String label, int x, int y, int w, int action, boolean enabled, boolean active) {
        var c = new Control(x,y,w,action);
        if (enabled) controls.add(c);
        FrontierUi.button(g,x,y,w,16,enabled&&c.contains(mx,my)?1:active?2:0);
        String title=font.plainSubstrByWidth(label,w-4);
        text(g,title,x+(w-font.width(title))/2,y+4,w-4,!enabled?0xff728894:active?GREEN:TEXT);
    }
    public void draw(GuiGraphics g, int mx, int my) {
        controls.clear();
        tips=List.of();
        if(showBoard){drawBoard(g,mx,my);return;}
        int index=val(0);
        drawnIndex=index;
        var jobs=Catalog.list(menu.key);
        var job=index>=0 && index<jobs.size()?jobs.get(index):null;
        String node=job==null?"":Technology.improvement(job);
        String scale=Technology.scale(menu.key);
        boolean claimed=val(BatchReading.CLAIMED)>0, paid=val(24)>0, on=val(16)>0;
        int trial=val(23);
        FrontierUi.panel(g,0,0,228,224);
        FrontierUi.header(g,3,3,222,19);
        text(g,"工艺改良  /  "+(job==null?"请先固定工艺":job.title()),11,8,160,TEXT);
        button(g,mx,my,"返回",178,5,39,-1,true,false);
        if(job==null){
            text(g,"已切换为自动匹配。点返回后选择工艺。",11,30,205,GOLD);
            return;
        }
        int state=val(BatchReading.NEXT_REASON);
        String auth=switch(state){
            case 0 -> paid?"本批继续，设置从下批生效":"选好后自动生产";
            case -1 -> "请检查队伍和领地权限";
            case -2 -> "请返回并重新选择工艺";
            case -3 -> "检查改良、规模和限批权限";
            default -> String.format(Locale.ROOT,"下批需先解锁 D%02d",state);
        };
        text(g,auth,11,28,state>0?155:206,state==0?SUB:WARN);
        if(state>0)button(g,mx,my,"查解锁",169,24,48,PanelMenu.ORDER,true,false);
        FrontierUi.well(g,9,44,210,32);
        var quote=Technology.rates(job,val(14),on,val(17));
        var base=Technology.rates(job,val(14),false,0);
        text(g,"原始 "+BatchReading.seconds(base.duration())+" 秒 · "+base.watts()+" FE/t",15,49,194,SUB);
        text(g,"下批 "+BatchReading.seconds(quote.duration())+" 秒 · "+quote.watts()+" FE/t · "+quote.watts()*quote.duration()+" FE",15,62,194,GREEN);
        int y=80;
        if(!node.isEmpty()&&(val(19)>0||on)){
            text(g,node+("M0".equals(node)?" 定位挡尺":" 工艺改良"),11,y+4,89,GOLD);
            button(g,mx,my,trial>0?"常开":on?"停用":"启用",102,y,43,TUNE,val(19)>0,on&&trial==0);
            if("M0".equals(node)&&(val(22)==0||trial>0)){
                String label=trial>0?"剩 "+trial+" 批 +":"试跑 1 批";
                button(g,mx,my,label,149,y,68,TRIAL+(trial%4),val(19)>0,trial>0);
                if(mx>=149&&mx<217&&my>=y&&my<y+16)
                    tips=List.of(Component.literal("每点一次增加一批，最多四批，之后回到一批。"),
                            Component.literal("§7试跑结束会停机，选「常开」可持续改良。"));
            }else text(g,val(14)>0?"模块优先":on?"已启用":"未启用",151,y+4,66,SUB);
            y+=22;
        }
        if(!scale.isEmpty()&&(val(20)>0||val(17)>0)){
            text(g,scale+" 耗电",11,y+4,68,GOLD);
            for(int i=0;i<=Math.min(3,Math.max(val(20),val(17)));i++)
                button(g,mx,my,(100-i*10)+"%",81+i*35,y,32,SCALE+i,i<=val(20),val(17)==i);
            y+=22;
        }
        if(val(22)>0){
            text(g,val(18)==0?"批数不限":"剩 "+val(18)+" 批",11,y+4,62,GOLD);
            button(g,mx,my,"−",75,y,18,-2,quantity>1,false);
            text(g,""+quantity,99,y+4,20,TEXT);
            button(g,mx,my,"+",116,y,18,-3,quantity<64,false);
            button(g,mx,my,"设限",138,y,38,LIMIT+quantity,true,false);
            if(val(18)>0)button(g,mx,my,"不限",180,y,37,LIMIT,true,false);
            if(my>=y&&my<y+16&&mx>=75&&mx<217){
                String help=paid&&val(BatchReading.NEXT_LIMIT)==0?"含正在生产的这批，做够后暂停。":"从下批开始计数，做够后暂停。";
                tips=List.of(Component.literal(help),Component.literal("§7按住 Shift 一次加减 8 批。"));
            }
        }
        FrontierUi.divider(g,10,145,208);
        if(paid&&val(1)>=0&&val(1)<jobs.size()){
            var active=jobs.get(val(1));
            var batch=BatchReading.read(active,menu.data);
            text(g,"本批 "+batch.percent()+"% · "+batch.rate().watts()+" FE/t · 剩 "+batch.remaining()+" FE",11,152,206,GREEN);
            text(g,active.title()+" · 本批设置不变",11,164,206,SUB);
        }
        if(claimed&&val(20)>0)button(g,mx,my,"机组统计",10,179,54,PanelMenu.REPORT,true,false);
        if(on||val(17)>0){
            int ticks=base.duration()-quote.duration();
            long energy=(long)base.watts()*base.duration()-(long)quote.watts()*quote.duration();
            String comparison=energy==0&&ticks==0?"装有模块，改良没有额外增益":
                    "每批节省 "+(ticks>0?BatchReading.seconds(ticks)+" 秒 · ":"")+energy+" FE";
            text(g,comparison,11,203,206,SUB);
        }
    }

    private void drawBoard(GuiGraphics g,int mx,int my) {
        var report=menu.board.view();
        if(drawn!=report){forget=-1;drawn=report;}
        int size=report==null?0:report.getInt("Size");
        boardRows.rows(size);
        FrontierUi.panel(g,0,0,228,224);
        FrontierUi.header(g,3,3,222,19);
        String heading=Technology.scale(menu.key)+" 机组统计";
        if(report!=null)heading+="  "+size+"/"+report.getInt("Limit");
        text(g,heading,11,8,119,TEXT);
        button(g,mx,my,"刷新",134,5,39,PanelMenu.REPORT,true,false);
        button(g,mx,my,"返回",178,5,39,RETURN,true,false);
        if(report==null){
            text(g,"正在读取现场数据，没反应就点「刷新」",11,30,207,SUB);
            return;
        }
        String hint=report.getString("Message");
        if(forget>=0)hint="只是移出统计表，机器照常工作";
        else if(hint.isEmpty())hint="读数时间（刻） "+report.getLong("Tick")+" · 灰色的没计入";
        text(g,hint,11,27,207,forget>=0||report.getBoolean("Error")?WARN:SUB);
        boolean manager=report.hasUUID("Token");
        if(size==0)text(g,"管理员可将固定工艺的机器列入统计。",11,66,207,SUB);
        for(int i=0;i<4 && boardRows.first()+i<size;i++){
            int n=boardRows.first()+i, y=40+33*i;
            var row=report.getCompound(Integer.toString(n));
            boolean known=row.contains("At");
            int ink=!known?SUB:row.getBoolean("Running")?GREEN:GOLD;
            FrontierUi.well(g,9,y,198,31);
            String label="#"+row.getInt("Slot")+" ";
            if(known)label+=(row.getBoolean("Remote")?"托管 ":"")+BlockPos.of(row.getLong("At")).toShortString();
            else label+="读不到 · 上次读到（刻） "+row.getLong("Seen");
            text(g,label,13,y+3,manager?139:189,ink);
            if(known){
                String rate=String.format(Locale.ROOT,"%.2f 批/分  %d FE/t",row.getDouble("Rate"),row.getInt("Watts"));
                int width=font.width(rate);
                String product=row.getString("Product"),state=row.getString("State");
                text(g,state+" "+product,13,y+18,Math.max(0,185-width),TEXT);
                text(g,rate,202-width,y+18,width,ink);
                if(!boardRows.dragging()&&mx>=10&&mx<157&&my>=y&&my<y+31)
                    tips=List.of(Component.literal(label),Component.literal(product+" · "+state),Component.literal(rate));
            }else text(g,"无可用读数",13,y+18,195,SUB);
            if(manager)button(g,mx,my,forget==n?"确认":"移出",159,y+1,44,REMOVE+n,true,forget==n);
        }
        if(size>4)boardRows.draw(g,mx,my);
        String total=String.format(Locale.ROOT,"合计 %.2f 批/分  %d FE/t",report.getDouble("Rate"),report.getInt("Watts"));
        text(g,total,11,176,206,GREEN);
        text(g,report.contains("Slow")?"最慢 #"+report.getInt("Slow"):"没有在运行的机器",11,201,98,SUB);
        if(manager)button(g,mx,my,"列入 / 移出本机",110,196,106,PanelMenu.LIST,true,false);
    }

    private void scrolled(int first){
        if(first!=boardRows.first()){forget=-1;controls.clear();}
    }
    public void wheel(double amount){
        if(!showBoard)return;
        int first=boardRows.first();boardRows.wheel(amount);scrolled(first);
    }
    public void drag(double y){
        if(!showBoard)return;
        int first=boardRows.first();boardRows.drag(y);scrolled(first);
    }
    public void release(){boardRows.release();}

    public void tooltip(GuiGraphics g,int x,int y){
        if(tips.isEmpty())return;
        g.pose().pushPose();g.pose().translate(0,0,480);
        g.renderComponentTooltip(font,tips,x,y);
        g.pose().popPose();
    }

    /** False closes this page. No click may pass through to an inventory slot. */
    public boolean click(double x, double y, boolean shift) {
        if(showBoard&&drawn!=null&&drawn.getInt("Size")>4&&boardRows.press(x,y)){
            forget=-1;controls.clear();return true;
        }
        for (Control control:controls) if (control.contains(x,y)) {
            int action=control.action;
            if(action==-1)return false;
            if(!showBoard&&drawnIndex!=val(0))return true;
            if(action==RETURN){showBoard=false;forget=-1;controls.clear();return true;}
            if(action>=REMOVE){
                if(drawn!=menu.board.view()){forget=-1;return true;}
                int n=action-REMOVE;
                if(forget==n){menu.board.forget(menu.containerId,n);forget=-1;}
                else forget=n;
                return true;
            }
            if(action==PanelMenu.REPORT||action==PanelMenu.LIST){
                if(!showBoard){boardRows.reset(0);menu.board.clear();}
                showBoard=true;
                forget=-1;
                controls.clear();
                send.accept(action);
                return true;
            }
            if(action==-2||action==-3) quantity=Math.clamp(quantity+(action==-2?-1:1)*(shift?8:1),1,64);
            else send.accept(action);
            return true;
        }
        forget=-1;
        return true;
    }
}
