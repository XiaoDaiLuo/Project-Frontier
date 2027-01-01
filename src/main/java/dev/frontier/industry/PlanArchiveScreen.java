package dev.frontier.industry;

import dev.frontier.client.FrontierUi;
import dev.frontier.client.InventoryScroll;
import dev.frontier.research.ResearchClient;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.network.PacketDistributor;
import org.lwjgl.glfw.GLFW;

import static dev.frontier.industry.PlanArchive.*;

/** A read-only comparison never changes the source plan or sends a transfer. */
final class PlanArchiveScreen extends Screen {
    private static final int BASE=0xff102932,PLATE=0xff1c3640,EDGE=0xff365961,ACTIVE=0xff295760,
        GOLD=0xffffbc75,SEA=0xff68e2c0,SOFT=0xffadced1,LIGHT=0xfff4f0e4,RED=0xffff9687;
    private static final int CURRENT=0,SLOT=1,DIFF=2;
    private static int sequence;
    private final PlannerScreen parent;
    private final Map<String,String> names=new HashMap<>();
    private Spec spec;
    private Reply reply;
    private int x,y,w,h,side,lane,right,step,count,scroll,slot,tab,other=-1;
    private int waiting,age,cooldown;
    private InventoryScroll bar;
    private boolean started;
    private String warning="";
    private List<String> hover;
    private List<String> keys=List.of();

    PlanArchiveScreen(PlannerScreen parent,Spec spec){
        super(Component.literal("清单存档"));
        this.parent=parent;this.spec=spec;
    }
    @Override protected void init(){
        w=Math.min(width-10,502);h=Math.min(height-10,300);
        x=(width-w)/2;y=(height-h)/2;side=Math.clamp(w/3,93,150);
        lane=x+side+9;right=x+w-8;
        step=Math.max(12,(h-96)/SLOTS);count=Math.max(1,(h-136)/15);
        bar=new InventoryScroll(right-8,y+87,count*15,count);
        if(!started){started=true;request(OPEN);}
        scroll=Math.min(scroll,Math.max(0,keys.size()-count));
    }
    @Override public boolean isPauseScreen(){return false;}
    @Override public void onClose(){minecraft.setScreen(parent);}
    @Override public void tick(){
        if(cooldown>0)cooldown--;
        if(++age>(waiting!=0?120:1200)&&warning.isEmpty()){
            reply=null;waiting=0;keys=List.of();warning="预览已过期，请刷新。";
        }
    }
    private void request(int action){
        if(waiting!=0||cooldown>0||minecraft.player==null||minecraft.getConnection()==null)return;
        if(action!=OPEN&&(reply==null||!reply.manager()||reply.preview()==null))return;
        sequence=sequence==Integer.MAX_VALUE?1:sequence+1;waiting=sequence;
        long token=action==OPEN?0:reply.token();
        long revision=action==OPEN?0:reply.board().revision();
        age=0;warning="";
        PacketDistributor.sendToServer(new Request(FORMAT,waiting,action,action==OPEN?-1:slot,token,revision,spec));
    }
    static void receive(Reply answer){
        if(!(Minecraft.getInstance().screen instanceof PlanArchiveScreen screen))return;
        if(answer.sequence()==0&&screen.reply!=null&&answer.token()==screen.reply.token()){
            screen.reply=null;screen.keys=List.of();screen.warning="队伍、权限或预览已失效，请刷新。";
        }else if(screen.waiting!=0&&answer.sequence()==screen.waiting)screen.apply(answer);
    }
    private void apply(Reply answer){
        waiting=0;age=0;cooldown=4;reply=answer;
        warning=switch(answer.status()){
            case LOCKED->"本队要先解锁备料清单存档（S3）。";
            case STALE->"队伍、权限或版本已变，请刷新。";
            case INVALID->"参数或版本对不上，请重新打开本页。";
            case DAMAGED->"存档数据异常，已停止保存。";
            case FORBIDDEN->"只有本队管理员能保存，请刷新。";
            case BUSY->"请求过快，请稍后刷新。";
            case OFFLINE->"现场数据已过期，请回中控台重新打开。";
            default->"";
        };
        if(answer.token()==0){keys=List.of();return;}
        if(answer.status()==SAVED){tab=SLOT;other=-1;}
        if(answer.pending()>=0){slot=answer.pending();tab=CURRENT;other=-1;}
        if(answer.preview()==null&&tab==CURRENT)tab=SLOT;
        if(other>=0&&!answer.board().slots().containsKey(other))other=-1;
        rows();
    }
    private boolean asking(){return reply!=null&&reply.pending()>=0;}
    private Card saved(int i){return reply==null?null:reply.board().slots().get(i);}
    private Card shown(){
        if(reply==null)return null;
        return tab==SLOT?saved(slot):tab==DIFF&&other>=0?saved(other):reply.preview();
    }
    private boolean compare(){
        return tab==DIFF&&saved(slot)!=null&&shown()!=null&&shown().raw()==saved(slot).raw();
    }
    private void rows(){
        scroll=0;
        Card show=shown();
        if(show==null||tab==DIFF&&!compare()){keys=List.of();return;}
        var all=new TreeSet<>(show.rows().keySet());
        if(tab==DIFF)all.addAll(saved(slot).rows().keySet());
        keys=List.copyOf(all);
    }
    private void nextOther(){
        for(int n=0;n<=SLOTS;n++){
            other=other+1>=SLOTS?-1:other+1;
            if(other!=slot&&shown()!=null&&saved(slot)!=null&&shown().raw()==saved(slot).raw())break;
        }
        rows();
    }
    private String name(String id){
        return names.computeIfAbsent(id,key->{
            var location=ResourceLocation.parse(key);
            if(ProductionPlan.FLUIDS.contains(id))return new FluidStack(BuiltInRegistries.FLUID.get(location),1000).getHoverName().getString();
            return BuiltInRegistries.ITEM.getOptional(location).map(i->new ItemStack(i).getHoverName().getString()).orElse(key);
        });
    }
    private String title(Card c){return c.title().startsWith("× ")?name(c.icon())+" "+c.title():c.title();}
    private static String mode(Card c){return c.raw()?(c.wet()?"原料 · 盐浸":"原料 · 干炼"):"清单";}
    private static String qty(String key,long n){return n+(ProductionPlan.FLUIDS.contains(key)?" mB":" 件");}
    private static boolean hit(double mx,double my,int l,int t,int width,int height){
        return mx>=l&&my>=t&&mx<l+width&&my<t+height;
    }
    private void text(GuiGraphics g,String s,int l,int t,int width,int color){
        if(width>0)g.drawString(font,font.plainSubstrByWidth(s,width),l,t,color,false);
    }
    private void right(GuiGraphics g,String s,int r,int t,int color){
        g.drawString(font,s,r-font.width(s),t,color,false);
    }
    private void key(GuiGraphics g,int mx,int my,int l,int t,int width,String label,boolean on,boolean enabled,String... tips){
        boolean over=hit(mx,my,l,t,width,16);
        FrontierUi.button(g,l,t,width,16,on?2:enabled&&over?1:0);
        text(g,label,l+(width-font.width(label))/2,t+4,width,enabled?(on?SEA:LIGHT):SOFT);
        if(over&&tips.length>0)hover=List.of(tips);
    }
    private List<String> describe(Card c){
        return List.of("§6"+title(c),mode(c)+" · "+c.rows().size()+" 项",
            (c.version()==0?"本次预览":"快照 v"+c.version())+" · 时间刻 "+c.tick(),"不含个人库存、仓库或交付用电。");
    }
    private void slots(GuiGraphics g,int mx,int my){
        for(int i=0;i<SLOTS;i++){
            int top=y+51+i*step;
            boolean over=hit(mx,my,x+7,top,side-3,step-1);
            Card c=saved(i);
            g.fill(x+7,top,lane-5,top+step-1,i==slot?ACTIVE:over?PLATE:BASE);
            text(g,""+(i+1),x+11,top+(step-9)/2,9,i==slot?GOLD:SOFT);
            String version=c==null?"":"v"+c.version();
            int labelWidth=side-22-font.width(version);
            text(g,c==null?"空位":title(c),x+22,top+(step-9)/2,labelWidth,c==null?SOFT:LIGHT);
            right(g,version,lane-9,top+(step-9)/2,SEA);
            if(over&&c!=null)hover=describe(c);
        }
    }
    private void list(GuiGraphics g,int mx,int my){
        int wide=right-lane,col=wide/3;
        String[] tabs={"本次","已存","比较"};
        for(int i=0;i<3;i++)key(g,mx,my,lane+i*col,y+51,col-2,tabs[i],tab==i,!asking(),
            i==CURRENT?"服务器这次算出的清单":i==SLOT?"读取左侧已存快照":"拿本次或另一张同类快照和左边选中的比");
        Card card=shown();
        if(card==null||tab==DIFF&&!compare()){
            String reason=tab==DIFF?"先选一张已存快照，再切换比较对象。":tab==SLOT?"这个位置还没有快照。":"本次无可保存的清单。";
            text(g,reason,lane+3,y+77,wide-4,SOFT);
            return;
        }
        String topic=tab==DIFF?(other<0?"本次":"#"+(other+1))+" − #"+(slot+1)+"　正数表示要多备":
            mode(card)+" · "+title(card);
        text(g,topic,lane+2,y+73,wide-2,GOLD);
        if(hit(mx,my,lane,y+70,wide,14))hover=describe(card);
        for(int i=0;i<count&&i+scroll<keys.size();i++){
            String id=keys.get(i+scroll);
            int top=y+87+i*15;
            boolean over=!bar.dragging()&&hit(mx,my,lane,top,wide-9,14);
            g.fill(lane,top,right-9,top+14,over?ACTIVE:i%2==0?BASE:PLATE);
            long value=card.rows().getOrDefault(id,0L);
            long old=tab==DIFF?saved(slot).rows().getOrDefault(id,0L):0;
            long change=value-old;
            String amount=(tab==DIFF&&change>0?"+":"")+qty(id,change);
            text(g,name(id),lane+4,top+3,wide-font.width(amount)-20,LIGHT);
            right(g,amount,right-12,top+3,tab!=DIFF?SEA:change>0?GOLD:change<0?SEA:SOFT);
            if(over)hover=tab==DIFF?List.of("§6"+name(id),"#"+(slot+1)+" 原需 "+qty(id,old),
                (other<0?"本次":"#"+(other+1))+" 需要 "+qty(id,value),"§7差额 "+amount+" · 负数表示可少备"):
                List.of("§6"+name(id),qty(id,value),id);
        }
        if(keys.size()>count){syncBar();bar.draw(g,mx,my);}
    }
    private String status(){
        if(asking())return "确认覆盖 #"+(slot+1)+" v"+saved(slot).version()+"？旧快照将被替换。";
        if(reply.status()==SAVED)return "已保存 · 队伍版本 v"+reply.board().revision();
        if(reply.status()==TOO_MANY)return "超过 40 项存不下，请切换原料，或按港口、阶段分开存。";
        if(reply.status()==EMPTY)return "本次没有要备的材料。";
        if(spec.kind()==READ)return "投影和子材料页只能读取，请回整单页保存。";
        if(spec.kind()==STUDY)return "研究整单含已交部分 · 不扣库存，不代交。";
        return reply.manager()?"清单按件数和 mB 记，原料按整批算，用电另算。":"成员可读取和比较，管理员可保存。";
    }
    private void body(GuiGraphics g,int mx,int my){
        Card preview=reply.preview();
        String label=preview!=null?"本次  "+title(preview):"本队 8 张快照 · 每张最多 40 项";
        text(g,label,x+10,y+32,w-98,LIGHT);
        if(preview!=null&&hit(mx,my,x+8,y+27,w-98,17))hover=describe(preview);
        key(g,mx,my,right-82,y+28,40,"清单",!spec.raw(),spec.kind()!=READ&&!asking(),"要做的成品，以及交货和做样品的原料","天穹现场只算打开页面时那个阶段还差的量。");
        key(g,mx,my,right-40,y+28,40,"原料",spec.raw(),spec.kind()!=READ&&!asking(),"按生产规划的算法往上算到原料，含采矿和取水。");
        slots(g,mx,my);list(g,mx,my);
        int foot=y+h-43;
        g.fill(x+8,foot-4,right,foot-3,EDGE);
        text(g,status(),x+10,foot,w-90,asking()?RED:SEA);
        if(!keys.isEmpty())right(g,(scroll+1)+"–"+Math.min(keys.size(),scroll+count)+"/"+keys.size(),right,foot,SOFT);
        int t=y+h-23;
        if(asking()){
            key(g,mx,my,right-122,t,49,"取消",false,true);
            key(g,mx,my,right-70,t,70,"确认覆盖",true,true,"将本次快照写入 #"+(slot+1)+"。","原来的内容无法找回。");
        }else{
            if(tab==DIFF)key(g,mx,my,right-132,t,62,"切换对照",false,saved(slot)!=null,"依次切到本次和其他同类快照。","左侧选中的快照为基准，只读比较。");
            key(g,mx,my,right-67,t,67,saved(slot)==null?"存到 #"+(slot+1):"替换 #"+(slot+1),false,
                reply.manager()&&preview!=null&&tab==CURRENT,"保存本次预览，需队伍管理员。按钮灰时先切到「本次」。");
        }
        text(g,"不计背包或仓库 · 不代交",x+10,t+4,w-153,SOFT);
    }
    @Override public void render(GuiGraphics g,int mx,int my,float partial){
        hover=null;
        g.fill(0,0,width,height,0x99041218);
        FrontierUi.panel(g,x,y,w,h);
        FrontierUi.header(g,x+2,y+2,w-4,21);
        text(g,"备料清单存档 · 队伍快照",x+10,y+8,w-102,GOLD);
        key(g,mx,my,right-83,y+5,40,"刷新",false,waiting==0,"向服务器重新核对版本和权限。");
        key(g,mx,my,right-40,y+5,40,"返回",false,true);
        if(waiting!=0)text(g,"正在核对本队快照…",x+14,y+45,w-28,SOFT);
        else if(!warning.isEmpty()||reply==null){
            text(g,warning,x+14,y+45,w-28,GOLD);
            key(g,mx,my,x+14,y+64,77,"查看科研",false,true,"查看解锁条件（S3）。");
        }else body(g,mx,my);
        if(hover!=null)g.renderComponentTooltip(font,hover.stream().map(s->(Component)Component.literal(s)).toList(),mx,my);
    }
    @Override public boolean mouseClicked(double mx,double my,int button){
        if(button!=0)return false;
        if(hit(mx,my,right-40,y+5,40,16)){onClose();return true;}
        if(waiting!=0)return true;
        if(hit(mx,my,right-83,y+5,40,16)){request(OPEN);return true;}
        if(reply==null||!warning.isEmpty()){
            if(hit(mx,my,x+14,y+64,77,16))ResearchClient.open("S3");
            return true;
        }
        int t=y+h-23;
        if(asking()){
            if(hit(mx,my,right-122,t,49,16))request(OPEN);
            else if(hit(mx,my,right-70,t,70,16))request(CONFIRM);
            return true;
        }
        if(hit(mx,my,right-82,y+28,82,16)&&spec.kind()!=READ&&cooldown==0){
            spec=spec.mode(mx>=right-41);tab=CURRENT;other=-1;request(OPEN);return true;
        }
        for(int i=0;i<SLOTS;i++)if(hit(mx,my,x+7,y+51+i*step,side-3,step-1)){
            slot=i;tab=saved(slot)==null?CURRENT:SLOT;other=-1;rows();return true;
        }
        int col=(right-lane)/3;
        for(int i=0;i<3;i++)if(hit(mx,my,lane+i*col,y+51,col-2,16)){
            tab=i;other=-1;
            if(tab==DIFF&&!compare())nextOther();else rows();
            return true;
        }
        syncBar();
        if(keys.size()>count&&bar.press(mx,my)){scroll=bar.first();return true;}
        if(tab==DIFF&&saved(slot)!=null&&hit(mx,my,right-132,t,62,16))nextOther();
        if(tab==CURRENT&&hit(mx,my,right-67,t,67,16))request(SAVE);
        return true;
    }
    private void syncBar(){
        bar.rows(keys.size());if(bar.first()!=scroll)bar.reset(scroll);
    }
    @Override public boolean mouseDragged(double mx,double my,int button,double dx,double dy){
        if(button==0&&bar.dragging()){bar.drag(my);scroll=bar.first();return true;}
        return super.mouseDragged(mx,my,button,dx,dy);
    }
    @Override public boolean mouseReleased(double mx,double my,int button){
        if(button==0&&bar.dragging()){bar.release();return true;}
        return super.mouseReleased(mx,my,button);
    }
    @Override public boolean mouseScrolled(double x,double y,double h,double v){
        if(waiting==0&&!asking()){syncBar();bar.wheel(v*2);scroll=bar.first();}
        return true;
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(key==GLFW.GLFW_KEY_ESCAPE&&asking()){request(OPEN);return true;}
        if(PlannerScreen.closes(IndustryClient.PLAN,key,scan,mods)||PlannerScreen.closes(minecraft.options.keyInventory,key,scan,mods)){
            onClose();return true;
        }
        return super.keyPressed(key,scan,mods);
    }
}
