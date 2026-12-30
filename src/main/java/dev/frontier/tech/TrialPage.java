package dev.frontier.tech;

import dev.frontier.client.FrontierUi;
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
    private boolean confirm,showBoard;
    private int page,forget=-1;
    private CompoundTag drawn;
    private List<Component> tips=List.of();
    private static final int RETURN=-4,PREV=-5,NEXT=-6,REMOVE=300;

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
        var jobs=Catalog.list(menu.key);
        var job=index>=0 && index<jobs.size()?jobs.get(index):null;
        String node=job==null?"":Technology.improvement(job);
        String scale=Technology.scale(menu.key);
        boolean wild=val(23)>=0, paid=val(24)>0, on=val(16)>0;
        FrontierUi.panel(g,0,0,228,224);
        FrontierUi.header(g,3,3,222,19);
        text(g,"试制  /  "+(job==null?"请先固定工艺":job.title()),11,8,160,TEXT);
        button(g,mx,my,"返回",178,5,39,-1,true,false);
        String needed=job==null?Technology.machineRequired(menu.key):Technology.required(job);
        int state=val(21);
        String lock=state>0?String.format(Locale.ROOT,"D%02d",state):needed;
        String auth=switch(state){
            case 0 -> (needed.isEmpty()?"基础生产":needed+" 已授权")+(wild?"  ·  野外试制须在场":"  ·  本队领地");
            case -1 -> "请原队到场，右击机身复核占地";
            case -2 -> "工艺版本不符，保留原料";
            case -3 -> "请检查改良、联调与限批授权";
            default -> lock+" 未交齐 · 本队试验台交付";
        };
        text(g,auth,11,28,155,state==0?GREEN:WARN);
        button(g,mx,my,"查缺口",169,24,48,PanelMenu.ORDER,!lock.isEmpty()&&!"version".equals(lock),false);
        FrontierUi.well(g,9,44,210,32);
        String comparison=wild?"野外 M0 最多 4 批 · 其他改良 1 批":"常规改良让位于模块 · 节电只取最低";
        if(job!=null) {
            var quote=Technology.rates(job,val(14),on,val(17));
            var base=Technology.rates(job,val(14),false,0);
            if(on||val(17)>0){
                int ticks=base.duration()-quote.duration();
                int energy=base.watts()*base.duration()-quote.watts()*quote.duration();
                comparison=energy==0&&ticks==0?"模块已优先 · 本档无额外收益":
                        "每批节省 "+(ticks>0?BatchReading.seconds(ticks)+" 秒 · ":"")+energy+" FE";
            }
            text(g,"原档 "+BatchReading.seconds(base.duration())+" 秒 · "+base.watts()+" FE/t",15,49,194,SUB);
            text(g,"下批 "+BatchReading.seconds(quote.duration())+" 秒 · "+quote.watts()+" FE/t · "+quote.watts()*quote.duration()+" FE",15,62,194,GREEN);
        } else {
            text(g,"返回机台，点左上角工艺栏选择配方",15,49,195,GOLD);
            text(g,"自动匹配不会启用试制或高级部件",15,62,195,SUB);
        }
        String title=node.isEmpty()?"无改良":node+("M0".equals(node)?" 定位挡尺":" 工艺改良");
        text(g,title,11,84,92,GOLD);
        boolean adjustable=job!=null && val(19)>0 && !(wild&&paid);
        button(g,mx,my,node.isEmpty()?"—":val(19)==0?"未开":on?"已选":"启用",102,80,43,TUNE,adjustable,on);
        if(wild&&"M0".equals(node)) {
            int n=Math.max(1,val(23));
            button(g,mx,my,"试 "+n+" 批 +",149,80,68,TRIAL+(val(23)%4),adjustable,on);
        } else text(g,val(14)>0?"模块优先":wild?"单批试用":"持续运行",151,84,66,SUB);
        text(g,scale.isEmpty()?"无联调":scale+" 联调",11,106,70,GOLD);
        for (int i=0;i<=3;i++)
            button(g,mx,my,i==0?"原档":(100-i*10)+"%",81+i*35,102,32,SCALE+i,job!=null && i<=val(20) && !scale.isEmpty(),val(17)==i);
        boolean limit=job!=null && val(22)>0;
        text(g,val(22)==0?"A1 未开":val(18)==0?"A1 不限":"余 "+val(18)+" 批",11,128,64,GOLD);
        button(g,mx,my,"−",75,124,18,-2,limit&&quantity>1,false);
        text(g,""+quantity,99,128,20,TEXT);
        button(g,mx,my,"+",116,124,18,-3,limit&&quantity<64,false);
        button(g,mx,my,"设限",138,124,38,LIMIT+quantity,limit,false);
        button(g,mx,my,"不限",180,124,37,LIMIT,limit,false);
        FrontierUi.divider(g,10,145,208);
        var active=job==null&&val(1)>=0&&val(1)<jobs.size()?jobs.get(val(1)):job;
        var batch=BatchReading.read(active,menu.data);
        String actual=paid&&batch.rate().ticks()>0?"本批 "+batch.percent()+"% · "+batch.rate().watts()+" FE/t · 余 "
                +batch.remaining()+" FE":"完整产出后计一批 · 红石信号优先";
        text(g,actual,11,152,206,paid?GREEN:SUB);
        text(g,confirm?"放弃本批不退电，原料留槽并暂停":
                limit&&paid?"A1 含当前在制批 · 够数后停机":"Shift 调 8 批 · A1 每完一批扣一次",11,164,206,confirm?WARN:SUB);
        button(g,mx,my,"联调表",10,179,54,PanelMenu.REPORT,val(20)>0,false);
        button(g,mx,my,"列入 / 移出",68,179,75,PanelMenu.LIST,val(20)>0,false);
        button(g,mx,my,confirm?"确认放弃":"放弃本批",147,179,70,ABORT,paid,confirm);
        text(g,comparison,11,203,206,SUB);
    }

    private void drawBoard(GuiGraphics g,int mx,int my) {
        var report=menu.board.view();
        if(drawn!=report){forget=-1;drawn=report;}
        int size=report==null?0:report.getInt("Size");
        int pages=Math.max(1,Math.ceilDiv(size,4));
        page=Math.clamp(page,0,pages-1);
        FrontierUi.panel(g,0,0,228,224);
        FrontierUi.header(g,3,3,222,19);
        String heading=Technology.scale(menu.key)+" 联调表";
        if(report!=null)heading+="  "+size+"/"+report.getInt("Limit");
        text(g,heading,11,8,119,TEXT);
        button(g,mx,my,"刷新",134,5,39,PanelMenu.REPORT,true,false);
        button(g,mx,my,"返回",178,5,39,RETURN,true,false);
        if(report==null){
            text(g,"等候现场复核 · 无响应时请刷新",11,30,207,SUB);
            return;
        }
        String hint=report.getString("Message");
        if(forget>=0)hint="仅移出联调表，机台继续原有作业";
        else if(hint.isEmpty())hint="观测刻 "+report.getLong("Tick")+" · 灰色未计入";
        text(g,hint,11,27,207,forget>=0||report.getBoolean("Error")?WARN:SUB);
        boolean manager=report.hasUUID("Token");
        if(size==0)text(g,"固定工艺后，管理员可在机台列入",11,66,207,SUB);
        for(int i=0;i<4 && page*4+i<size;i++){
            int n=page*4+i, y=40+33*i;
            var row=report.getCompound(Integer.toString(n));
            boolean known=row.contains("At");
            int ink=!known?SUB:row.getBoolean("Running")?GREEN:GOLD;
            FrontierUi.well(g,9,y,210,31);
            String label="#"+row.getInt("Slot")+" ";
            if(known)label+=(row.getBoolean("Remote")?"托管 ":"")+BlockPos.of(row.getLong("At")).toShortString();
            else label+="未观测 · 上次刻 "+row.getLong("Seen");
            text(g,label,13,y+3,manager?154:201,ink);
            if(known){
                String rate=String.format(Locale.ROOT,"%.2f 批/分  %d FE/t",row.getDouble("Rate"),row.getInt("Watts"));
                int width=font.width(rate);
                String product=row.getString("Product"),state=row.getString("State");
                text(g,state+" "+product,13,y+18,Math.max(0,196-width),TEXT);
                text(g,rate,214-width,y+18,width,ink);
                if(mx>=10&&mx<169&&my>=y&&my<y+31)
                    tips=List.of(Component.literal(label),Component.literal(product+" · "+state),Component.literal(rate));
            }else text(g,"无可用读数",13,y+18,195,SUB);
            if(manager)button(g,mx,my,forget==n?"确认":"移出",171,y+1,44,REMOVE+n,true,forget==n);
        }
        String total=String.format(Locale.ROOT,"观测合计 %.2f 批/分  %d FE/t",report.getDouble("Rate"),report.getInt("Watts"));
        text(g,total,11,176,206,GREEN);
        text(g,report.contains("Slow")?"最慢 #"+report.getInt("Slow"):"暂无运行机",11,201,69,SUB);
        button(g,mx,my,"上页",84,196,39,PREV,page>0,false);
        text(g,(page+1)+" / "+pages,132,201,40,TEXT);
        button(g,mx,my,"下页",177,196,39,NEXT,page+1<pages,false);
    }

    public void tooltip(GuiGraphics g,int x,int y){
        if(tips.isEmpty())return;
        g.pose().pushPose();g.pose().translate(0,0,480);
        g.renderComponentTooltip(font,tips,x,y);
        g.pose().popPose();
    }

    /** False closes this page. No click may pass through to an inventory slot. */
    public boolean click(double x, double y, boolean shift) {
        for (Control control:controls) if (control.contains(x,y)) {
            int action=control.action;
            if(action==-1)return false;
            if(action==RETURN){showBoard=false;forget=-1;controls.clear();return true;}
            if(action==PREV||action==NEXT){page+=action==NEXT?1:-1;forget=-1;return true;}
            if(action>=REMOVE){
                if(drawn!=menu.board.view()){forget=-1;return true;}
                int n=action-REMOVE;
                if(forget==n){menu.board.forget(menu.containerId,n);forget=-1;}
                else forget=n;
                return true;
            }
            if(action==PanelMenu.REPORT||action==PanelMenu.LIST){
                if(!showBoard)page=0;
                confirm=false;
                showBoard=true;
                forget=-1;
                controls.clear();
                menu.board.clear();
                send.accept(action);
                return true;
            }
            if(action==ABORT&&!confirm){confirm=true;return true;}
            if(action==-2||action==-3) quantity=Math.clamp(quantity+(action==-2?-1:1)*(shift?8:1),1,64);
            else send.accept(action);
            confirm=false;
            return action!=ABORT;
        }
        confirm=false;forget=-1;
        return true;
    }
}
