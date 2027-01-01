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
    private final List<Hit> hits=new ArrayList<>();
    private record Hit(int x,int y,int w,int h,Runnable action){
        boolean within(double a,double b){return a>=x&&a<x+w&&b>=y&&b<y+h;}
    }
    private record Prompt(String title,String detail,Runnable action){}
    private Prompt prompt;
    private int mx,my,sequence,group,offset,visible,body,bw,footer;
    private String tooltip="";
    private CompoundTag data=new CompoundTag(),station=new CompoundTag(),quote=new CompoundTag();
    private Node node;
    private boolean local,manager,ready,settings,dragging,materialDrag;
    private int entryX=Integer.MIN_VALUE,entryY;
    private boolean moved;
    private int dragOffset,materials,materialRows,materialCount,materialStep,materialTop,materialHeight;
    private final Map<String,ItemStack> icons=new HashMap<>();
    private byte[] flags={};

    ResearchScreen(ResearchMenu menu,Inventory inv,Component title){super(menu,inv,title);}
    @Override protected void init(){
        imageWidth=Math.min(466,width-6);
        imageHeight=Math.min(298,height-6);
        dragging=false;materialDrag=false;
        moved=false;entryX=Integer.MIN_VALUE;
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
    private ItemStack icon(String key){return icons.computeIfAbsent(key,id->new ItemStack(Research.item(id)));}
    private String name(String key){return key.isEmpty()?"":icon(key).getHoverName().getString();}
    private void issue(Command c,Node n,int aux,long preview){
        if(n==null||c!=PICK&&!local)return;
        PacketDistributor.sendToServer(new ResearchMenu.Input(menu.containerId,data.getLong("token"),
                ++sequence,c.ordinal(),ALL.indexOf(n),0,0,aux,preview));
    }
    private Runnable call(Command c){return ()->issue(c,node,0,0);}
    private void pick(Node n){
        if(n==null)return;
        settings=false;materials=0;prompt=null;
        issue(PICK,n,0,0);
    }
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
    private int thumb(int size){return Math.max(12,(footer-64)*visible/size);}
    private void scrollTo(double y){
        int size=entries().size(),range=size-visible;
        if(range<=0)return;
        int travel=Math.max(1,footer-64-thumb(size));
        offset=Math.clamp((int)Math.round((y-44-dragOffset)*range/travel),0,range);
    }
    private void navigation(GuiGraphics g){
        int span=body-12;
        for(int i=0;i<3;i++){
            int j=i;
            button(g,8+span*i/3,24,span*(i+1)/3-span*i/3-1,new String[]{"主线","工艺","规模"}[i],i==group,
                    ()->{
                        if(group==j){settings=false;return;}
                        group=j;offset=0;
                        var next=entries();
                        pick(next.stream().filter(n->state(n)==1).findFirst().orElse(next.getFirst()));
                    },new String[]{"解锁生产设备和材料仓","研究新功能和提速","选修 · 增加并行能力或节能"}[i]);
        }
        var list=entries();scroll(0);
        FrontierUi.well(g,7,42,span+1,footer-60);
        int end=span+6;
        if(list.size()>visible){
            int size=thumb(list.size()),travel=footer-64-size;
            int y=44+travel*offset/(list.size()-visible);
            g.fill(end-6,44,end,footer-20,0xff14242e);
            g.fill(end-6,y,end,y+size,dragging||hover(end-7,44,8,footer-64)?TEAL:0xff518987);
            hit(end-7,44,8,footer-64,"拖动或滚轮浏览",()->{
                dragging=true;dragOffset=my>=y&&my<y+size?my-y:size/2;scrollTo(my);
            });
            end-=8;
        }
        for(int i=0;i<visible&&i+offset<list.size();i++){
            int y=45+16*i;Node n=list.get(i+offset);
            int status=state(n),color=status==2?TEAL:status==1?AMBER:MUTE;
            if(node==n||hover(9,y,end-9,15))g.fill(9,y,end,y+15,node==n?0xff254748:0xff304250);
            g.fill(10,y+3,12,y+12,color);
            label(g,n.code()+" "+n.name(),15,y+3,end-17,node==n?INK:color);
            hit(9,y,end-9,15,n.code()+" "+n.name()+" · "+(status==2?"已完成":status==1?"可研究":"未开放")+"\n"+n.effect(),()->pick(n));
        }
        int y=footer-16;
        String page="已完成 "+list.stream().filter(n->state(n)==2).count()+" / "+list.size();
        label(g,page,8+(span-font.width(page))/2,y+4,span,MUTE);
    }
    private boolean current(){return node.code().equals(station.getString("target"));}
    private boolean busy(){return station.getInt("batch")>0;}
    private String ports(){return done("M1")?"左右口":"左口";}
    private String demand(Sample s){
        return name(s.first())+" ×"+s.a()+" + "+name(s.second())+" ×"+s.b();
    }
    private String activeText(){
        if(!local)return "团队进度 · 只读";
        String target=station.getString("target");
        String status=station.getString("status");
        if(target.isEmpty()||done(target)&&!current())return ready?"等待接入":"试验台空闲";
        Sample sample=SAMPLES.get(station.getString("kind"));
        String name=sample==null?"":sample.name()+" ";
        return target+"  "+name+status;
    }
    private void titleBar(GuiGraphics g){
        FrontierUi.header(g,6,5,imageWidth-12,17);
        label(g,local?"试验台 · 团队科研":"团队科研",16,9,body-19,INK);
        int room=bw-(local?72:20);
        String text=activeText();
        boolean low=busy()&&station.getInt("fe")<station.getInt("inputW");
        label(g,text,body,9,room,low?AMBER:busy()?TEAL:INK);
        if(local){
            Node target=NODES.get(station.getString("target"));
            String detail=text+"\n储电 "+station.getInt("fe")+" FE · "+station.getInt("inputW")+" FE/t";
            if(target!=null)detail+="\n点击查看 "+target.code()+" "+target.name();
            hit(body,6,room,16,detail,target==null?null:()->pick(target));
            button(g,imageWidth-74,6,47,settings?"返回":"设置",settings,()->settings=!settings,"设备、排队和托管");
        }
        button(g,imageWidth-24,6,17,"×",false,this::onClose,"关闭");
    }
    private void projectTitle(GuiGraphics g){
        int status=state(node);
        String badge=status==2?"已完成":status==0?"未解锁":current()?"当前项目":"可研究";
        int right=body+bw-font.width(badge)-3;
        label(g,node.code()+"  "+node.name(),body+1,28,right-body-7,INK);
        label(g,badge,right,28,font.width(badge)+1,status==2||current()?TEAL:status==0?MUTE:AMBER);
        label(g,node.effect(),body+1,43,bw-3,TEAL);
    }
    private void right(GuiGraphics g,String value,int x,int y,int color){
        g.drawString(font,value,x-font.width(value),y,color,false);
    }
    private static int amount(CompoundTag row){
        return row.getInt("bag")+row.getInt("mine")+row.getInt("public");
    }
    private int thumbHeight(){return Math.max(12,materialHeight*materialRows/materialCount);}
    private void scrollMaterials(int delta){
        materials=Math.clamp(materials+delta,0,Math.max(0,materialCount-materialRows));
    }
    private void dragMaterials(double y){
        if(materialCount<=materialRows)return;
        int range=materialCount-materialRows,travel=Math.max(1,materialHeight-thumbHeight());
        materials=Math.clamp((int)Math.round((y-materialTop-dragOffset)*range/travel),0,range);
    }
    private void materialList(GuiGraphics g,net.minecraft.nbt.ListTag rows){
        materialTop=73;
        materialCount=rows.size();
        int available=imageHeight-85-materialTop;
        materialStep=materialCount>0&&materialCount*22<=available?22:18;
        materialRows=Math.max(1,available/materialStep);
        materialHeight=materialRows*materialStep;
        scrollMaterials(0);
        boolean scrolling=materialCount>materialRows;
        boolean offer=ready&&data.getBoolean("witness")&&(!busy()||current());
        int right=body+bw-(scrolling?11:2),end=right-4;
        int gapEnd=end-(offer?Math.min(55,bw/6):0);
        int paidEnd=gapEnd-Math.min(55,bw/6);
        int nameWidth=paidEnd-body-77;
        g.fill(body,56,body+bw,71,0xff243d4b);
        label(g,"研究材料",body+5,59,paidEnd-body-55,INK);
        right(g,"已交 / 需",paidEnd,59,MUTE);
        right(g,"还缺",gapEnd,59,MUTE);
        if(offer)right(g,"本次",end,59,TEAL);
        for(int i=0;i<materialRows&&i+materials<materialCount;i++){
            var row=rows.getCompound(i+materials);
            String id=row.getString("id");
            int y=materialTop+i*materialStep,h=materialStep-1,mid=y+(h-9)/2;
            int need=row.getInt("need"),paid=row.getInt("paid"),left=Math.max(0,need-paid);
            int count=amount(row);
            boolean hot=hover(body,y,right-body,h);
            g.fill(body,y,right,y+h,hot?0xff304858:i%2==0?0xff1a303c:0xff152833);
            g.fill(body,y+2,body+2,y+h-2,left==0?TEAL:AMBER);
            g.renderItem(icon(id),body+4,y+(h-16)/2);
            label(g,name(id),body+23,mid,nameWidth,INK);
            right(g,paid+" / "+need,paidEnd,mid,left==0?TEAL:INK);
            right(g,left==0?"齐":Integer.toString(left),gapEnd,mid,left==0?TEAL:AMBER);
            if(offer)right(g,count==0?"—":Integer.toString(count),end,mid,count==0?MUTE:TEAL);
            var recipes=dev.frontier.dispatch.DispatchScreen.recipes;
            if(hot){
                String detail=name(id)+"  "+paid+" / "+need+"\n还缺 "+left+" 件";
                if(offer){
                    detail+="\n本次从背包提交 "+row.getInt("bag")+" 件";
                    if(row.getInt("mine")>0)detail+="\n另从个人仓提交 "+row.getInt("mine")+" 件";
                    if(row.getInt("public")>0)detail+="\n另从团队公仓提交 "+row.getInt("public")+" 件";
                }
                int goods=node.goods().getOrDefault(id,0);
                if(goods>0)detail+="\n直接交货 "+goods+" 件";
                for(var entry:node.samples().entrySet()){
                    var sample=SAMPLES.get(entry.getKey());
                    for(int side=0;side<2;side++)if(sample.item(side).equals(id))
                        detail+="\n"+sample.name()+"用料 "+sample.units(side)*entry.getValue()+" 件";
                }
                if(recipes!=null)detail+="\n单击查看配方";
                tooltip=detail;
            }
            if(recipes!=null)hit(body,y,right-body,h,"",()->recipes.accept(icon(id).copy()));
        }
        if(scrolling){
            int thumb=thumbHeight(),travel=materialHeight-thumb;
            int top=materialTop+travel*materials/(materialCount-materialRows),x=body+bw-7;
            g.fill(x,materialTop,x+6,materialTop+materialHeight,0xff0c1a23);
            g.fill(x,top,x+6,top+thumb,materialDrag||hover(x-2,materialTop,9,materialHeight)?TEAL:0xff518987);
            hit(x-2,materialTop,9,materialHeight,"滚轮或拖动浏览 "+materialCount+" 项材料",()->{
                materialDrag=true;dragOffset=my>=top&&my<top+thumb?my-top:thumb/2;dragMaterials(my);
            });
        }
    }
    private String requirements(){
        var needed=new StringJoiner("、");
        for(String code:node.requires())if(!done(code))needed.add(code+" "+NODES.get(code).name());
        if((node.code().equals("D01")||node.code().equals("M1"))&&!data.getBoolean("lot"))
            needed.add("第 3 章「交第一批货」");
        return needed.toString();
    }
    private String sampleDetails(){
        var info=new StringJoiner("\n");
        for(var row:node.samples().entrySet()){
            String k=row.getKey();
            var s=SAMPLES.get(k);
            int total=row.getValue(),left=data.getInt("left"+k),inWork=data.getInt("busy"+k);
            String linked=node.owner(k)==node?"":" · 与 "+node.owner(k).code()+" 共用";
            info.add(s.name()+" "+(total-left)+"/"+total+(inWork>0?" · 在制 "+inWork:"")+linked);
            info.add("每份 "+demand(s)+(s.power()>0?" · "+s.power()+" FE/t":""));
        }
        return info.toString();
    }
    private int missingTool(){
        if(!local||!ready||!data.getBoolean("witness"))return 0;
        for(String k:node.samples().keySet())if(data.getInt("left"+k)>0){
            var s=SAMPLES.get(k);
            if(s.chuck()&&!station.getBoolean("chuck"))return 1;
            if(s.head()&&!station.getBoolean("head"))return 2;
        }
        return 0;
    }
    private void progress(GuiGraphics g,int filled){
        int inspected=0,total=0;
        for(var e:node.samples().entrySet()){
            total+=e.getValue();
            inspected+=e.getValue()-data.getInt("left"+e.getKey());
        }
        int tool=missingTool(),y=imageHeight-83;
        String summary=total>0?"样品检测 "+inspected+" / "+total:"已交齐 "+filled+" / "+materialCount+" 种";
        int room=bw-(tool!=0?61:4);
        label(g,summary,body+2,y+4,room,filled==materialCount&&total==inspected?TEAL:INK);
        String details=sampleDetails();
        if(!details.isEmpty())hit(body,y,room,16,details,null);
        if(tool!=0){
            String fixture=tool==1?"夹座":"光读头";
            button(g,body+bw-58,y,58,"装"+fixture,true,busy()?null:call(tool==1?CHUCK:HEAD),
                    busy()?"本批完成后可以安装":"从背包安装"+fixture+"，已交材料会自动用于检测");
        }else if(total>0){
            int min=Integer.MAX_VALUE,max=0;
            for(String k:node.samples().keySet())if(data.getInt("left"+k)>0){
                int power=SAMPLES.get(k).power();
                min=Math.min(min,power);max=Math.max(max,power);
            }
            if(min!=Integer.MAX_VALUE){
                String watts=current()&&busy()?"本批 "+station.getInt("inputW")+" FE/t":
                        max==0?"无需电力":"单份 "+(min==max?Integer.toString(min):min+"–"+max)+" FE/t";
                if(font.width(summary)+font.width(watts)+10<bw)right(g,watts,body+bw-2,y+4,MUTE);
            }
        }
    }
    private String sources(int bag,int mine,int shared){
        if(mine==0&&shared==0)return "本次从背包交 "+bag+" 件";
        return "本次 · 背包 "+bag+(shared>0?" + 公仓 "+shared:" + 个人仓 "+mine);
    }
    private String project(GuiGraphics g){
        projectTitle(g);
        var rows=quote.getList("rows",Tag.TAG_COMPOUND);
        materialList(g,rows);
        int filled=0,bag=0,mine=0,shared=0;
        for(int i=0;i<rows.size();i++){
            var item=rows.getCompound(i);
            if(item.getInt("paid")>=item.getInt("need"))filled++;
            bag+=item.getInt("bag");mine+=item.getInt("mine");shared+=item.getInt("public");
        }
        progress(g,filled);
        int y=imageHeight-49;
        if(state(node)==0){
            Node prior=NODES.get(data.getString("missing"));
            String missing=requirements();
            label(g,"先完成 "+missing,body+2,y-13,bw-4,AMBER);
            if(prior!=null)button(g,body,y,bw,"查看 "+prior.code()+" "+prior.name(),false,()->pick(prior),missing);
            return "first_lot".equals(data.getString("missing"))?"在任务书里交第一批货，完成后再来研究":"";
        }
        if(state(node)==2){
            label(g,"本队已完成此研究",body+2,y+4,bw-4,TEAL);
            return "";
        }
        if(!local){
            label(g,"右击本队试验台即可提交材料",body+2,y+4,bw-4,MUTE);
            return "当前仅查看团队进度";
        }
        if(!data.getBoolean("witness")){
            String witness=name(node.witness());
            boolean flight=node.witness().equals("frontier:flight_record");
            label(g,"背包需有 "+witness+"，不会收走",body+2,y-13,bw-4,AMBER);
            Runnable show=flight?confirm("登记飞行记录","同一份飞行记录只能给一个队伍登记，物品保留。",call(MARK)):call(MARK);
            button(g,body,y,bw,"出示 "+witness,true,show,"出示一次，全队共享");
            return flight?"飞行记录只能登记给一个队伍":"已安装的机器也可空手潜行右击出示";
        }
        if(busy()&&!current()){
            label(g,"本台正在进行 "+station.getString("target"),body+2,y-13,bw-4,AMBER);
            button(g,body,y,bw,"本批完成后可切换",false,null,"切换项目不会清除已提交材料");
            return manager&&done("M1")?"需要自动切换时，可在设置里添加排队":"点顶部的当前项目查看进度";
        }
        if(node.scale()&&!manager&&!current()){
            label(g,"规模项目由队伍管理员发起",body+2,y+4,bw-4,AMBER);
            return "发起后队员可共同提交";
        }
        int amount=bag+mine+shared;
        boolean complete=filled==rows.size();
        String via=sources(bag,mine,shared);
        boolean connected=current()&&station.getBoolean("intake");
        boolean idle=amount==0&&connected;
        long id=data.getLong("quoteId");
        String sourceLine=amount>0?via:complete?"材料已交齐":connected?ports()+"自动收料中":ports()+"自动接收所缺材料";
        String note=complete?"":font.width(sourceLine)+font.width("提交后不退")+12>bw?"不退":"提交后不退";
        int reserve=font.width(note)+8;
        label(g,sourceLine,body+2,y-13,bw-reserve-4,shared>0?AMBER:MUTE);
        right(g,note,body+bw-2,y-13,AMBER);
        String action=amount>0?"提交研究材料"+(shared>0?"（含公仓）":""):
                !connected?"接入研究":complete?busy()?"检测中":"等待检测":"等待材料";
        String help=amount>0?via+"\n只收本项目还缺的材料。提交后计入团队，不能取回。":
                "选定本项目，传送带接"+ports()+"。只收还缺的材料，收货后不退。";
        if(!complete)help+="\n后续不会自动从背包或仓库扣料。";
        button(g,body,y,bw,action,!idle,idle?null:()->issue(SUBMIT,node,0,id),help);
        if(missingTool()!=0)return "先装"+(missingTool()==1?"夹座":"光读头")+"才能检测，已交材料会保留";
        if(node.code().equals("M0"))return "背包备好圆石和导线，提交后自动压印";
        if(current()&&busy())return station.getInt("fe")<station.getInt("inputW")?"缺电，进度已保留。请从试验台背面接电":"";
        if(node.code().equals("D02")&&!done("M1"))return "先检测 6 份基础样品，M1 与这里共用检测进度";
        return node.samples().isEmpty()?"传送带接"+ports()+"，只收还缺的材料":"传送带接"+ports()+"，背面接电，自动检测";
    }
    private String settings(GuiGraphics g){
        int row=Math.min(24,(imageHeight-74)/7),y=26;
        boolean remote=station.getBoolean("remote");
        boolean chuck=station.getBoolean("chuck"),head=station.getBoolean("head");
        label(g,ports()+"自动收料 · 背面接电",body+2,y+4,bw-69,TEAL);
        right(g,station.getInt("fe")+" FE",body+bw-3,y+4,MUTE);
        y+=row;
        cell(g,y,0,2,chuck?"卸下夹座":"安装夹座",chuck,busy()?null:call(CHUCK),busy()?"本批结束后可更换":"机械及更高级的样品需要双轴夹座");
        cell(g,y,1,2,head?"卸下光读头":"安装光读头",head,busy()?null:call(HEAD),busy()?"本批结束后可更换":"精密、高能和星际样品还需要光读头");
        y+=row;
        if(done("KB1")||done("B4")){
            for(int i=0;i<3;i++){
                int k=i;
                if(k>0&&!done(k==1?"KB1":"B4"))continue;
                cell(g,y,i,3,new String[]{"单份","多份","加速"}[i],station.getInt("mode")==i,busy()?null:()->issue(MODE,node,k,0),
                        busy()?"本批结束后可切换":new String[]{"一次做一份","按 KB 等级并行检测，耗电按实际份数算","单份用电功率三倍，时间减半"}[i]);
            }
            y+=row;
        }
        var jobs=station.getList("next",Tag.TAG_STRING);
        if(done("M1")){
            StringJoiner list=new StringJoiner(" → ");
            for(int i=0;i<jobs.size();i++)list.add(jobs.getString(i).split("/",2)[0]);
            label(g,"排队 · "+(jobs.isEmpty()?"空":list),body+2,y+4,bw-4,MUTE);
            y+=row;
            if(manager){
                if(ready&&data.getBoolean("witness")&&!current())cell(g,y,0,2,"排队 "+node.code(),false,call(QUEUE),"处理本台当前项目后自动接收所缺材料，全队最多排 4 项。已投入的材料不退。");
                if(!jobs.isEmpty())cell(g,y,1,2,"清空排队",false,confirm("清空排队","只清除尚未开始的排队项目。",call(CLEAR_QUEUE)),"保留当前项目");
                y+=row;
            }
        }
        if(manager&&(remote||done("M4"))){
            cell(g,y,0,2,remote?"停止托管":"托管试验台",remote,call(OFFSITE),"M4 托管需本队领地且有剩余名额");
            y+=row;
        }
        label(g,remote?"已托管 · 队员在线时运行":"区块加载且有队员在线即可运行",body+2,y+4,bw-4,MUTE);
        y=imageHeight-49;
        if(manager&&!busy())cell(g,y,1,2,"解除绑定",false,
                confirm("解除试验台绑定","解绑后才能拆走。剩余电量和排队会清空。已提交的研究材料不退。",call(RELEASE)),
                "请先停止托管并卸下夹座和光读头");
        return busy()?"本批完成后可更换设备和运行模式":"";
    }
    @Override protected void renderBg(GuiGraphics g,float partial,int mouseX,int mouseY){
        hits.clear();tooltip="";mx=mouseX-leftPos;my=mouseY-topPos;
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        FrontierUi.panel(g,0,0,imageWidth,imageHeight);
        data=menu.snapshot;station=data.getCompound("bench");quote=data.getCompound("quote");
        local=data.getBoolean("local");manager=data.getBoolean("manager");
        flags=data.getByteArray("flags");footer=imageHeight-30;
        body=Math.min(145,Math.max(102,imageWidth/3));bw=imageWidth-body-8;
        visible=Math.max(1,(footer-66)/16);
        Node selected=NODES.get(data.getString("focus"));
        if(selected==null){label(g,"正在读取团队科研进度…",body,9,bw,MUTE);g.pose().popPose();return;}
        if(selected!=node){
            node=selected;group=group(node);materials=0;prompt=null;settings=false;dragging=false;materialDrag=false;
            var list=entries();
            int index=list.indexOf(node);
            if(index<offset||index>=offset+visible)offset=Math.max(0,index-visible/2);
        }
        ready=local&&state(node)==1;
        titleBar(g);
        navigation(g);
        String hint=settings?settings(g):project(g);
        int duration=station.getInt("duration"),elapsed=station.getInt("elapsed");
        if(busy()&&duration>0){
            FrontierUi.bar(g,9,footer+2,imageWidth-18,5,(float)elapsed/duration,0);
            hit(9,footer,imageWidth-18,9,(station.getBoolean("read")?"检测":"制作")+"进度 "+(elapsed*100/duration)+"%",null);
        }else g.fill(8,footer+4,imageWidth-8,footer+5,0xff395463);
        String notice=data.getString("notice");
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
        if(entryX==Integer.MIN_VALUE){entryX=x;entryY=y;}
        if(x!=entryX||y!=entryY)moved=true;
        if(moved&&!tooltip.isEmpty())g.renderTooltip(font,font.split(Component.literal(tooltip),Math.min(245,width-40)),x,y);
    }
    @Override public boolean mouseClicked(double x,double y,int button){
        if(button!=0)return true;
        my=(int)y-topPos;
        for(Hit hit:hits)if(hit.within(x-leftPos,y-topPos)){hit.action.run();return true;}
        return true;
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy){
        if(button==0&&dragging)scrollTo(y-topPos);
        if(button==0&&materialDrag)dragMaterials(y-topPos);
        return true;
    }
    @Override public boolean mouseReleased(double x,double y,int button){
        if(button==0){dragging=false;materialDrag=false;}
        return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double dx,double dy){
        if(prompt==null&&dy!=0){
            if(x-leftPos<body)scroll(dy>0?-3:3);
            else if(!settings)scrollMaterials(dy>0?-2:2);
        }
        return true;
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(prompt!=null&&key==256){prompt=null;return true;}
        if(settings&&key==256){settings=false;return true;}
        if(prompt==null&&(key==264||key==265)){
            var list=entries();
            int index=list.indexOf(node);
            if(!list.isEmpty())pick(list.get(Math.clamp(index+(key==264?1:-1),0,list.size()-1)));
            return true;
        }
        return super.keyPressed(key,scan,mods);
    }
}
