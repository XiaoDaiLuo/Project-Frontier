package dev.frontier.research;

import dev.frontier.client.FrontierUi;
import dev.frontier.research.ResearchRules.Node;
import dev.frontier.research.ResearchRules.Sample;
import dev.frontier.research.BenchActions.Command;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.*;

import static dev.frontier.research.BenchActions.Command.*;
import static dev.frontier.research.ResearchRules.*;

/** The handbook uses this same screen, with a server-side menu that cannot issue work orders. */
public final class ResearchScreen extends AbstractContainerScreen<ResearchMenu> {
    private static final int INK=0xffe5ecf0,MUTE=0xff9eb2c0,TEAL=0xff7be4c5,AMBER=0xffffbe62;
    private static final int[] LIMITS={2048,1,8,16,32,64,128,256};
    private static final String[] SOURCES={"背包","个人仓","公仓"}, STOCKS={"bag","mine","public"};
    private final int[] sources=new int[5];
    private final List<Hit> hits=new ArrayList<>();
    private record Hit(int x,int y,int w,int h,Runnable action){
        boolean within(double a,double b){return a>=x&&a<x+w&&b>=y&&b<y+h;}
    }
    private record Prompt(String title,String detail,Runnable action){}
    private Prompt prompt;
    private int mx,my,sequence,group,offset,visible,page,row,limit,body,bw,footer;
    private String tooltip="";
    private CompoundTag data=new CompoundTag(),station=new CompoundTag();
    private Node node;
    private boolean local,manager,ready;
    private byte[] flags={};

    ResearchScreen(ResearchMenu menu,Inventory inv,Component title){super(menu,inv,title);}
    @Override protected void init(){
        imageWidth=Math.min(466,width-6);
        imageHeight=Math.min(298,height-6);
        super.init();
    }
    @Override protected void renderLabels(GuiGraphics g,int x,int y){}
    public String displayedCode(){return node==null?"":node.code();}
    private int state(Node n){
        int index=n==null?-1:ALL.indexOf(n);
        return index>=0&&index<flags.length?flags[index]:0;
    }
    private boolean done(String code){return code!=null&&state(NODES.get(code))==2;}
    private static int group(Node n){return n.delivery()?0:n.scale()?2:1;}
    private List<Node> entries(){return ALL.stream().filter(n->group(n)==group).toList();}
    private String name(String key){return key.isEmpty()?"空":Research.item(key).getDescription().getString();}
    private void issue(Command c,Node n,int r,int amount,int aux,long ceilings){
        if(n==null||c!=PICK&&!local)return;
        PacketDistributor.sendToServer(new ResearchMenu.Input(menu.containerId,data.getLong("token"),
                ++sequence,c.ordinal(),ALL.indexOf(n),r,amount,aux,ceilings));
    }
    private void send(Command c,int r,int amount,int aux){issue(c,node,r,amount,aux,0);}
    private Runnable call(Command c){return ()->send(c,row,LIMITS[limit],0);}
    private void pick(Node n){issue(PICK,n,0,0,0,0);}
    private void ask(String title,String desc,Runnable action){prompt=new Prompt(title,desc,action);}
    private Runnable confirm(String title,String desc,Runnable action){return ()->ask(title,desc,action);}
    private boolean hover(int x,int y,int w,int h){return mx>=x&&mx<x+w&&my>=y&&my<y+h;}
    private void hit(int x,int y,int w,int h,String desc,Runnable action){
        if(action!=null)hits.add(new Hit(x,y,w,h,action));
        if(!desc.isEmpty()&&hover(x,y,w,h))tooltip=desc;
    }
    private void label(GuiGraphics g,String value,int x,int y,int width,int color){
        boolean clip=font.width(value)>width;
        String s=clip?font.plainSubstrByWidth(value,Math.max(width-font.width("…"),1))+"…":value;
        g.drawString(font,s,x,y,color,false);
        if(clip&&hover(x,y,width,10))tooltip=value;
    }
    private void button(GuiGraphics g,int x,int y,int width,String name,boolean active,Runnable action,String desc){
        boolean hover=hover(x,y,width,16);
        FrontierUi.button(g,x,y,width,16,action==null?0:hover?1:active?2:0);
        int textWidth=font.width(name);
        label(g,name,x+Math.max(3,(width-textWidth)/2),y+4,width-6,action==null?MUTE:active?TEAL:INK);
        hit(x,y,width,16,desc,action);
    }
    private void cell(GuiGraphics g,int y,int i,int n,String text,boolean on,Runnable action,String detail){
        int start=body+i*(bw+2)/n,end=body+(i+1)*(bw+2)/n-2;
        button(g,start,y,end-start,text,on,action,detail);
    }
    private void scroll(int delta){
        offset=Math.max(0,Math.min(Math.max(0,entries().size()-visible),offset+delta));
    }
    private void navigation(GuiGraphics g){
        int span=body-12;
        for(int i=0;i<3;i++){
            int j=i;
            button(g,8+span*i/3,24,span*(i+1)/3-span*i/3-1,new String[]{"交付","工艺","规模"}[i],i==group,
                    ()->{group=j;offset=0;},"");
        }
        var list=entries();scroll(0);
        FrontierUi.well(g,7,42,span+1,footer-60);
        for(int i=0;i<visible&&i+offset<list.size();i++){
            int y=45+16*i;Node n=list.get(i+offset);
            int status=state(n),color=status==2?TEAL:status==1?AMBER:MUTE;
            if(node==n||hover(9,y,span-3,15))g.fill(9,y,span+6,y+15,node==n?0xff254748:0xff304250);
            g.fill(10,y+3,12,y+12,color);
            label(g,n.code()+" "+n.name(),15,y+3,span-11,node==n?INK:color);
            hit(9,y,span-3,15,n.code()+" "+n.name()+" · "+(status==2?"已完成":status==1?"可研究":"未开放")+"\n"+n.effect(),()->pick(n));
        }
        int y=footer-16;
        button(g,8,y,22,"<",false,offset==0?null:()->scroll(-visible),"上一页");
        button(g,span-15,y,22,">",false,offset+visible>=list.size()?null:()->scroll(visible),"下一页");
        String page=(offset+1)+"–"+Math.min(offset+visible,list.size())+"/"+list.size();
        label(g,page,31+(span-48-font.width(page))/2,y+4,span-46,MUTE);
    }
    private boolean firstSteps(){return node.code().equals("D01")||node.code().equals("M1");}
    private String requirements(){
        var required=new StringJoiner("、");
        for(String code:node.requires())if(!done(code))required.add(code+" "+NODES.get(code).name());
        if(firstSteps()&&!data.getBoolean("lot"))required.add("第 3 章「放行第一车矿」");
        return required.toString();
    }
    private String rows(String title,int paid,int total){
        if(total<1)return title;
        String count=title+" "+paid+"/"+total;
        if(font.width(count)<=bw/4-9)return count;
        return paid==total?title+"已齐":title;
    }
    private String sampleGap(){
        StringJoiner todo=new StringJoiner("  ");
        for(String k:node.samples().keySet()){
            int left=data.getInt("left"+k);
            if(left>0)todo.add(k+"×"+left);
        }
        return todo.toString();
    }
    private void header(GuiGraphics g){
        int status=state(node);
        String missing=data.getString("missing");
        var prior=NODES.get(missing);
        String unlock=prior!=null?"需 "+missing:"first_lot".equals(missing)?"需首车":status==2?"已完成":"可研究";
        label(g,node.code()+"  "+node.name(),body+2,27,bw-64,INK);
        String req="第 "+node.chapter()+" 章"+(status==0?" · 还需 "+requirements():" · "+unlock);
        if(prior!=null)req+="\n点击查看 "+prior.name();
        button(g,body+bw-59,24,59,unlock,status==2,prior==null?null:()->pick(prior),req);
        label(g,node.effect(),body+2,43,bw-4,TEAL);
        int finished=0,read=0,i=0;
        for(int price:node.goods().values())if(data.getInt("paid"+i++)>=price)finished++;
        for(String key:node.samples().keySet())if(data.getInt("left"+key)==0)read++;
        cell(g,56,0,4,rows("直交",finished,i),page==0,node.delivery()?()->{page=0;row=0;}:null,
                "已付齐 "+finished+" 行。每行只用一个来源，超额留在原处。");
        String todo=sampleGap();
        String how=node.linked().isEmpty()?"先制样，再自动读数":"与 "+node.linked()+" 共用已读份额";
        cell(g,56,1,4,rows("制读",read,node.samples().size()),page==1,!node.samples().isEmpty()?()->{page=1;row=0;}:null,
                todo.isEmpty()?how:how+"\n待读  "+todo);
        cell(g,56,2,4,"台况",page==2,local?()->page=2:null,"电力、原料、夹具、接续和托管");
        if(!node.witness().isEmpty()){
            String detail="主背包登记 "+name(node.witness())+"，保留原件。设备也可在现场潜行空手右击。";
            boolean seen=data.getBoolean("witness");
            cell(g,56,3,4,seen?"已见证":"见证",seen,local&&!seen?call(MARK):null,detail);
        }else{
            String friend=node.linked().isEmpty()?PARENT.get(node.code()):node.linked();
            cell(g,56,3,4,friend==null?"独立":friend,done(friend),friend==null?null:()->pick(NODES.get(friend)),
                    friend==null?"无需额外见证":"跳至共用订单或节点，已交份额沿用");
        }
    }
    private void line(GuiGraphics g,int index,int h,ItemStack icon,String text,int paid,int price,String desc){
        int y=75+h*index;
        boolean selected=index==row;
        g.fill(body,y,body+bw,y+h-1,selected?0xff254949:hover(body,y,bw,h)?0xff344858:0xff1a2a34);
        if(!icon.isEmpty()){
            float scale=Math.min(1f,(h-2)/16f);
            g.pose().pushPose();g.pose().translate(body+3,y+(h-16*scale)/2,0);g.pose().scale(scale,scale,1);
            g.renderItem(icon,0,0);g.pose().popPose();
        }
        String progress=paid+" / "+price;
        int right=body+bw-font.width(progress)-5;
        label(g,text,body+22,y+(h-9)/2,right-body-26,selected?INK:MUTE);
        label(g,progress,right,y+(h-9)/2,body+bw-right,paid>=price?TEAL:AMBER);
        g.fill(body,y+h-2,body+bw*paid/price,y+h-1,TEAL);
        hit(body,y,bw,h,desc,()->row=index);
    }
    private void amount(GuiGraphics g,int y,int i,int n,int max){
        int value=Math.min(max,LIMITS[limit]);
        cell(g,y,i,n,limit==0?"缺口":"×"+value,false,()->limit=(limit+1)%LIMITS.length,
                "切换本次上限，当前最多 "+value+" 件。仅支付服务器确认的剩余数量。");
    }
    private void note(GuiGraphics g,int y,String badge,String text,boolean met,Node link){
        boolean highlighted=link!=null&&hover(body+3,y,bw-6,16);
        int color=met?TEAL:AMBER;
        g.fill(body+5,y,body+bw-5,y+15,highlighted?0xff325061:0xff192a35);
        g.fill(body+5,y+1,body+7,y+14,color);
        label(g,badge,body+11,y+3,37,color);
        label(g,text,body+50,y+3,bw-60,INK);
        hit(body+5,y,bw-10,15,text+(link==null?"":"\n点击查看 "+link.code()+" "+link.name()),link==null?null:()->pick(link));
    }
    private void guidance(GuiGraphics g,int top){
        int end=footer-(local||page==1?54:2),room=end-top;
        if(room<39)return;
        int y=top+4;
        FrontierUi.well(g,body,top,bw,Math.min(room,115));
        if(room>=57){
            label(g,firstSteps()?"开工前 · 两项均需完成":node.delivery()?"交付说明":"工艺说明",body+8,y+2,bw-15,TEAL);
            y+=16;
        }
        if(firstSteps()){
            boolean m0=done("M0"),lot=data.getBoolean("lot");
            note(g,y,m0?"M0 已好":"M0","试验台压印 · 圆石 1、导线 2",m0,NODES.get("M0"));
            note(g,y+17,lot?"已交车":"首车","第 3 章「放行第一车矿」",lot,null);
            y+=35;
            if(y+15<=end&&!lot){
                label(g,"先拿齐 16 粗铁，再交 12 粗铁和 8 粗铜。",body+9,y+3,bw-17,MUTE);
                y+=15;
            }
            if(y+15<=end)label(g,node.delivery()?"分批交或接左口。交清后按 J 进材料仓合成。":
                    "手填 12 粗铁、6 粗铜，后方供 4 FE/t。",body+9,y+3,bw-17,INK);
        }else if(node.code().equals("M0")){
            note(g,y,"备料","圆石 1、导线 2，放入主背包",false,null);
            note(g,y+17,"压印","在试验台点击压印，无需供电",done("M0"),null);
            if(y+52<=end)note(g,y+34,"下一步","交首车后办 D01 或 M1",done("D01"),NODES.get("D01"));
        }else if(node.code().equals("D02")){
            note(g,y,"共用","制读 6 份 B 样即开双口",done("M1"),NODES.get("M1"));
            note(g,y+17,"直交","100 粗铜可用接带分批补齐",done("D02"),null);
            if(y+52<=end)note(g,y+34,"配料","手填 12 粗铁、6 粗铜，供 4 FE/t",done("M1"),null);
        }else if(node.code().equals("D15")&&page==0){
            String todo=sampleGap();
            note(g,y,"D11","在复材织造机固定配电舱段工艺",done("D11"),NODES.get("D11"));
            note(g,y+17,"制读",todo.isEmpty()?"本单样件全部读完":"还缺 "+todo,todo.isEmpty(),null);
            if(y+52<=end)note(g,y+34,"分批","只收完整舱段，仓中散件不会抵扣",data.getInt("paid0")>=5,null);
        }else{
            Node prior=NODES.get(data.getString("missing"));
            String linked=node.linked().isEmpty()?PARENT.get(node.code()):node.linked();
            if(prior!=null)note(g,y,"前置","查看 "+prior.code()+" "+prior.name(),false,prior);
            else if(linked!=null)note(g,y,"共用","与 "+linked+" 合并记账，样件不重复收",done(linked),NODES.get(linked));
            else if(!node.witness().isEmpty())note(g,y,"见证",name(node.witness())+" · 原件保留",data.getBoolean("witness"),null);
            else note(g,y,node.scale()?"选修":"队伍",node.scale()?"管理员选定后，队员可分工制样":"队友共享研究进度，随时可续交",true,null);
            if(node.delivery()&&page==0){
                String todo=sampleGap();
                note(g,y+17,"制读",todo.isEmpty()?"本单样件全部读完":"还缺 "+todo,todo.isEmpty(),null);
            }
            else note(g,y+17,"装配","在台况页安装夹座和所需读头",false,null);
        }
    }
    private void goods(GuiGraphics g){
        int i=0,total=0,mix=0;long limits=0;
        int h=Math.min(22,(footer-130)/node.goods().size());
        StringJoiner preview=new StringJoiner("、");
        for(var e:node.goods().entrySet()){
            int paid=data.getInt("paid"+i),price=e.getValue(),source=sources[i];
            int available=data.getInt(STOCKS[source]+i);
            int q=Math.max(0,Math.min(available,price-paid));
            int auto=data.getInt("auto"+i);
            if(q>0)preview.add(name(e.getKey())+"×"+q+" "+SOURCES[source]);
            total+=q;mix|=source<<(2*i);limits|=(long)q<<(12*i);
            String label=name(e.getKey());
            line(g,i,h,new ItemStack(Research.item(e.getKey())),label+(local?" · "+SOURCES[source]+" "+available:""),paid,price,
                    label+"   缺 "+(price-paid)+(auto>0?"\n本台公仓委托尚余 "+auto+" 件":""));
            i++;
        }
        guidance(g,77+i*h);
        if(!local)return;
        int y=footer-52,src=sources[row];
        String id=node.item(row),label=name(id);
        int gap=node.goods().get(id)-data.getInt("paid"+row),n=Math.min(gap,LIMITS[limit]);
        int q=Math.min(n,data.getInt(STOCKS[src]+row));
        boolean can=ready&&n>0;
        for(int j=0;j<3;j++){
            int k=j;
            int count=data.getInt(STOCKS[k]+row);
            boolean beforeStorage=k>0&&node.code().equals("D01");
            cell(g,y,j,3,SOURCES[j]+" "+count,src==k,beforeStorage?null:()->sources[row]=k,beforeStorage?
                    "首笔请从背包或左口交货":"本行从"+SOURCES[k]+"支付，当前可用 "+count);
        }
        amount(g,y+18,0,4,Math.max(0,gap));
        cell(g,y+18,1,4,"交 "+q,true,can&&q>0?confirm("确认交货 · "+node.code(),
                SOURCES[src]+"  "+label+" × "+q+"，已交不退。",()->send(PAY,row,q,src)):null,"只交选中行");
        int packed=mix;long ceilings=limits;
        cell(g,y+18,2,4,"交多行",false,ready&&total>0?confirm("按各行来源补足 · 已交不退",
                preview.toString(),()->issue(PAY,node,-1,2048,packed,ceilings)):null,"按各行所选来源补齐，忽略单行数量档。不足可部分提交。");
        cell(g,y+18,3,4,"接单",false,ready?call(DISCONNECT):null,"切换为本单，清空旧接带规则并撤销公仓委托");
        boolean dual=done("M1");
        for(int j=0;j<2;j++){
            int k=j;
            boolean connected=id.equals(station.getString("port"+k));
            String text=k==0?"左口":"右口";
            cell(g,y+36,j,4,text+(connected?" "+station.getInt("limit"+k):""),connected,
                    can&&(k==0||dual)?confirm("接入 "+text+" · "+node.code(),label+" 最多 "+n+" 件，进料即交，已交不退。",
                            ()->send(PORT,row,n,k)):null,"面向台正面，设定该口直交上限。右口需 M1。");
        }
        int auto=data.getInt("auto"+row);
        cell(g,y+36,2,4,"托付",auto>0,can&&done("A1")&&done("D03")?confirm("公仓自动补交",
                label+" 最多 "+n+" 件，仅限本单本行。",()->send(AUTO,row,n,0)):null,"先接单，需 D03、A1 和公仓交科研、自动化权限，保留仓内保底");
        cell(g,y+36,3,4,"撤付",false,auto>0?()->send(AUTO,row,0,0):null,"撤销本行未使用额度");
    }
    private String recipe(Sample s){
        return "左 "+name(s.first())+"×"+s.a()+"  右 "+name(s.second())+"×"+s.b();
    }
    private void samples(GuiGraphics g){
        int i=0,h=Math.min(22,(footer-130)/node.samples().size());
        for(var e:node.samples().entrySet()){
            String k=e.getKey();Sample s=SAMPLES.get(k);
            int left=data.getInt("left"+k),busy=data.getInt("busy"+k);
            String extra=node.owner(k)!=node?" · "+node.owner(k).code():"";
            String fixtures=s.head()?"夹座、读头":s.chuck()?"夹座":"无";
            line(g,i++,h,new ItemStack(Research.item(s.id())),k+" "+s.name()+extra+(busy>0?" 在制"+busy:""),
                    e.getValue()-left,e.getValue(),recipe(s)+"\n"+s.power()+" FE/t · 制 "+s.make()+" 刻 · 读 "+s.read()+
                    " 刻 · 夹具 "+fixtures+"\n本台余 "+station.getInt("tray"+k)+" 份，全队未读 "+data.getInt("stock"+k)+" 份");
        }
        guidance(g,77+i*h);
        Sample s=SAMPLES.get(node.sample(row));
        int y=footer-52;
        String k=s.code();
        boolean equipped=(!s.chuck()||station.getBoolean("chuck"))&&(!s.head()||station.getBoolean("head"));
        String detail=recipe(s)+" · "+s.power()+" FE/t";
        if(!equipped&&local)detail="台况安装"+(!station.getBoolean("chuck")?"夹座":"读头")+" · "+detail;
        if(local&&!data.getBoolean("witness"))detail="先见证 "+name(node.witness())+" · "+detail;
        label(g,detail,body+1,y+3,bw-2,equipped?INK:AMBER);
        if(!local)return;
        boolean can=ready&&data.getBoolean("witness")&&equipped&&data.getInt("left"+k)>0;
        cell(g,y+17,0,4,k.equals("X")?"压印":"填料",true,can?call(FILL):null,
                "从背包填至本台所需，最多每口 64 件。优先读本台已有试样，余料可回收。");
        cell(g,y+17,1,4,"接带",false,can&&done("M1")?call(RUN):null,"面向台正面接两种配料，后方供电，已读不退");
        cell(g,y+17,2,4,"接续",false,can&&manager&&done("M1")?call(QUEUE):null,"本台当前行完成后自动切换，原料须清空。全队共 4 项。");
        cell(g,y+17,3,4,"预制",false,can&&!k.equals("X")?confirm("只制不读 · "+k,
                "从背包起填，后续可接带，最多 "+Math.min(64,LIMITS[limit])+" 份，完成后暂停。",call(STOCK)):null,
                "预制上限按左下档位，单台余样合计 64 份。");
        amount(g,y+35,0,4,64);
        cell(g,y+35,1,4,"装匣 "+station.getInt("tray"+k),false,call(PACK),"封装本台 "+k+" 样件，装入背包，供本队其他试验台使用");
        cell(g,y+35,2,4,"收匣",false,call(UNPACK),"打开背包内本队一只 "+k+" 样匣");
        cell(g,y+35,3,4,"召回",false,manager?confirm("找回一只 "+k+" 样匣","回收后旧样匣将失效。",call(RECALL)):null,
                "管理员找回遗失样匣，其他人手里的旧匣将作废");
    }
    private String progress(){
        String target=station.getString("target"),sample=station.getString("kind");
        int count=station.getInt("batch"),rate=station.getInt("inputW");
        String action=station.getBoolean("pause")?"暂停":target.isEmpty()?"空闲":done(target)?"已完成":
                count>0&&station.getInt("fe")<rate?"缺电":count>0?(station.getBoolean("read")?"读数":"制样")+"×"+count:
                sample.isEmpty()?"直交":data.getInt("left"+sample)==0&&node.code().equals(target)?"该行已齐":"待料";
        return target+" "+sample+" "+action+"  "+station.getInt("fe")+" FE · "+rate+" FE/t";
    }
    private void status(GuiGraphics g){
        int y=75,step=Math.min(23,(footer-75)/7);
        for(int i=0;i<2;i++){
            int k=i;
            String port=station.getString("port"+i);
            int count=station.getInt("amt"+i);
            String desc=(i==0?"左 ":"右 ")+(port.isEmpty()?name(station.getString("id"+i))+" × "+count:
                    "直交 "+name(port)+" 余 "+station.getInt("limit"+i));
            label(g,desc,body+2,y+4,bw-64,INK);
            button(g,body+bw-57,y,57,"取回",false,count>0?()->send(RETURN,k,0,0):null,"制样中的原料须先取消本批");
            y+=step;
        }
        boolean paused=station.getBoolean("pause"),remote=station.getBoolean("remote");
        boolean head=station.getBoolean("head"),chuck=station.getBoolean("chuck");
        cell(g,y,0,3,chuck?"卸夹座":"装夹座",chuck,call(CHUCK),"M 样及以上使用试验夹座");
        cell(g,y,1,3,head?"卸读头":"装读头",head,call(HEAD),"P 样及以上还需精密读头");
        cell(g,y,2,3,paused?"继续":"暂停",!paused,call(PAUSE),"暂停会撤销仓库委托");
        y+=step;
        for(int i=0;i<3;i++){
            int k=i;
            boolean access=k==0||done(k==1?"KB1":"B4");
            cell(g,y,i,3,new String[]{"单模","并模","过励"}[i],station.getInt("mode")==i,access?()->send(MODE,0,0,k):null,
                    new String[]{"稳定功耗","KB1 至 KB3 解锁 2 至 4 模，按实际批量供电","B4 解锁，单模三倍功率，工时减半"}[i]);
        }
        y+=step;
        var jobs=station.getList("next",Tag.TAG_STRING);
        StringJoiner list=new StringJoiner(" → ");
        for(int i=0;i<jobs.size();i++)list.add(jobs.getString(i));
        label(g,"接续 "+(jobs.isEmpty()?"空":list.toString()),body+2,y+4,bw-63,MUTE);
        button(g,body+bw-57,y,57,"清队列",false,manager?call(CLEAR_QUEUE):null,"清除此台的后续任务");
        y+=step;
        cell(g,y,0,3,"取消本批",false,confirm("解除本批锁定","未消耗原料和未读样件保留，用电不退。",call(CANCEL)),"取消本批并断开接带");
        cell(g,y,1,3,remote?"停托管":"托管",remote,manager&&(remote||done("M4"))?call(OFFSITE):null,"需 M4、本队领地及登记额度。切换撤销仓库委托。");
        cell(g,y,2,3,"解绑",false,manager?confirm("解除试验台绑定","清空后才可拆机。电容余电与接续清单丢弃。",call(RELEASE)):null,"先停托管、取回夹具、余料与样匣");
        y+=step;
        label(g,station.getBoolean("wild")?"野外现场 · 队员需在 8 格内":remote?"托管 · 按队钟推进":"现场 · 需区块运行及队员在线",body+2,y+3,bw-4,AMBER);
    }
    @Override protected void renderBg(GuiGraphics g,float partial,int mouseX,int mouseY){
        hits.clear();tooltip="";mx=mouseX-leftPos;my=mouseY-topPos;
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        FrontierUi.panel(g,0,0,imageWidth,imageHeight);
        FrontierUi.header(g,6,5,imageWidth-12,17);
        data=menu.snapshot;station=data.getCompound("bench");
        local=data.getBoolean("local");manager=data.getBoolean("manager");
        flags=data.getByteArray("flags");footer=imageHeight-34;
        body=Math.min(145,Math.max(102,imageWidth/3));bw=imageWidth-body-8;
        visible=Math.max(1,(footer-66)/16);
        label(g,local?"科研工场":"科研总览",16,9,body-17,INK);
        Node selected=NODES.get(data.getString("focus"));
        if(selected==null){label(g,"正在读取队伍账户…",body,9,bw,MUTE);g.pose().popPose();return;}
        if(selected!=node){
            node=selected;group=group(node);row=0;limit=0;prompt=null;
            offset=Math.max(0,entries().indexOf(node)-visible/2);
            page=node.delivery()?0:1;Arrays.fill(sources,0);
        }
        ready=local&&state(node)==1;
        label(g,local?progress():"只读 · 右击试验台办理",body,9,bw-20,AMBER);
        button(g,imageWidth-24,6,17,"×",false,this::onClose,"关闭");
        navigation(g);header(g);
        if(page==0)goods(g);else if(page==1)samples(g);else status(g);
        int duration=station.getInt("duration");
        FrontierUi.bar(g,9,footer+2,imageWidth-18,5,duration==0?0:(float)station.getInt("elapsed")/duration,0);
        String notice=data.getString("notice");
        String witness=!data.getBoolean("witness")?"请先登记见证物 · "+name(node.witness()):"";
        String hint=state(node)==0?"先完成 "+requirements():
                !witness.isEmpty()?witness:node.code().equals("D02")&&!done("M1")?"先到制读页读满 6 B 即开双口，粗铜可随后补齐":
                !local?"在试验台选择项目，查看可用库存并提交":station.getBoolean("pause")?"试验台已暂停，台况页可继续":"面向正面 · 左右进料，后方供电 · 已读已交不退";
        label(g,notice.isEmpty()?hint:notice,11,footer+12,imageWidth-21,notice.isEmpty()?MUTE:AMBER);
        if(prompt!=null){
            hits.clear();tooltip="";
            int x=body,y=75;
            g.pose().pushPose();g.pose().translate(0,0,230);
            g.fill(6,5,imageWidth-6,imageHeight-5,0xce0a141b);
            FrontierUi.panel(g,x-3,y-5,bw+5,footer-y+2);
            label(g,prompt.title,x+5,y+5,bw-9,AMBER);
            g.drawWordWrap(font,Component.literal(prompt.detail),x+5,y+24,bw-10,INK);
            cell(g,footer-28,0,2,"返回",false,()->prompt=null,"");
            cell(g,footer-28,1,2,"确认",true,()->{Prompt current=prompt;prompt=null;if(current!=null)current.action.run();},"");
            g.pose().popPose();
        }
        g.pose().popPose();
    }
    @Override public void render(GuiGraphics g,int x,int y,float partial){
        super.render(g,x,y,partial);
        if(!tooltip.isEmpty())g.renderTooltip(font,font.split(Component.literal(tooltip),Math.min(245,width-40)),x,y);
    }
    @Override public boolean mouseClicked(double x,double y,int button){
        if(button!=0)return true;
        for(Hit hit:hits)if(hit.within(x-leftPos,y-topPos)){hit.action.run();return true;}
        return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        if(prompt==null&&dy!=0)scroll(dy>0?-3:3);
        return true;
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(prompt!=null&&key==256){prompt=null;return true;}
        if(prompt==null&&(key==264||key==265)){
            var list=entries();
            int index=list.indexOf(node);
            pick(list.get(Math.clamp(index+(key==264?1:-1),0,list.size()-1)));
            return true;
        }
        return super.keyPressed(key,scan,mods);
    }
}
