package dev.frontier.sky;

import java.util.*;
import dev.frontier.dispatch.DispatchScreen;
import dev.frontier.industry.PlannerScreen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;
import static dev.frontier.sky.SkyMenu.*;

/** The eight port cards and control room always show the same server snapshot. */
public final class SkyScreen extends AbstractContainerScreen<SkyMenu> {
    private static final int NIGHT=0xff081921,FACE=0xff102833,HIGH=0xff193846,EDGE=0xff2f5360,HOVER=0xff285462,
        TEXT=0xffeff6f2,SOFT=0xffaac8d3,TEAL=0xff61e4c0,GOLD=0xffffb55e,RED=0xffff8873,BLUE=0xff78cafe;
    private static final String[] TABS={"工程","用料","回执","受电器"};
    private static final String[] STAGES={"八塔","轨道","冠冕","试运行"};
    private static final String[] PORT={"西侧最南 · A","西侧中间 · B","西侧最北 · C","东侧最北 · 液口","东侧最南 · 电口"};
    private static final int CLOSE=100,MAINTENANCE=101,SECTOR=110,TAB=120,ORDER=130,RECIPE=140,PLAN=150;
    private final ItemStack[] seals=new ItemStack[8],gifts=new ItemStack[4];
    private final ItemStack station=Sky.block("sky_console").asItem().getDefaultInstance();
    private final ArrayList<Component> tip=new ArrayList<>();
    private final ArrayList<Button> buttons=new ArrayList<>();
    private record Button(int id,int x,int y,int w,int h) {
        boolean inside(int a,int b) { return a>=x && a<x+w && b>=y && b<y+h; }
    }
    private record Piece(Object icon,String name,String unit) {}
    private final Piece[][][] materials=new Piece[8][4][5];
    private int mouseX,mouseY,margin,body,span,foot,selected,page,order,prior=-1;
    private boolean tracking=true,moved,maintenance;
    private int entryX=Integer.MIN_VALUE,entryY;

    public SkyScreen(SkyMenu menu,Inventory inv,Component title) {
        super(menu,inv,title);
        selected=Math.max(0,menu.sector);
        page=menu.sector<0?0:1;
        for (int i=0;i<8;i++) seals[i]=SkyOrders.seal(i).getDefaultInstance();
        for (int i=0;i<4;i++) gifts[i]=Sky.gift(i).getDefaultInstance();
    }
    @Override protected void init() {
        imageWidth=Math.min(474,width-8);
        imageHeight=Math.min(278,height-8);
        moved=false;entryX=Integer.MIN_VALUE;
        margin=imageWidth>=396?106:80;
        body=margin+5;
        span=imageWidth-body-7;
        foot=imageHeight-42;
        super.init();
    }
    private Piece material(int k) {
        var row=materials[selected][order-1];
        if (row[k]!=null) return row[k];
        var o=SkyOrders.order(selected,order);
        if (k<3) {
            var item=o.item(k).getDefaultInstance();
            return row[k]=new Piece(item,item.getHoverName().getString()," 件");
        }
        if (k==3) {
            var fluid=new FluidStack(o.fluid(),1000);
            return row[k]=new Piece(fluid,fluid.getHoverName().getString()," mB");
        }
        return row[k]=new Piece(null,"供电"," FE");
    }
    private static String num(long n) { return String.format(Locale.ROOT,"%,d",n); }
    private int tier() { return menu.read(TIER); }
    private int stage() { return Math.clamp(tier(),1,4); }
    private boolean main() { return menu.sector==-1; }
    private boolean admin() { return main() && menu.flag(1) && !menu.flag(8); }
    private boolean within(int x,int y,int w,int h) { return x<=mouseX&&mouseX<x+w&&y<=mouseY&&mouseY<y+h; }
    private void tips(String... lines) { tip.clear(); for (var s:lines) tip.add(Component.literal(s)); }
    private void rect(GuiGraphics g,int x,int y,int w,int h,int color) {
        if (w>0 && h>0) g.fill(x,y,x+w,y+h,color);
    }
    private void text(GuiGraphics g,String s,int x,int y,int rgb) { g.drawString(font,s,x,y,rgb,false); }
    private void label(GuiGraphics g,String s,int x,int y,int w,int rgb) {
        text(g,font.plainSubstrByWidth(s,Math.max(0,w)),x,y,rgb);
    }
    private void right(GuiGraphics g,String s,int end,int y,int rgb) { text(g,s,end-font.width(s),y,rgb); }
    private void mid(GuiGraphics g,String s,int x,int y,int width,int rgb) {
        String fits=font.plainSubstrByWidth(s,Math.max(1,width-3));
        text(g,fits,x+(width-font.width(fits))/2,y,rgb);
    }
    private void bar(GuiGraphics g,int x,int y,int w,long current,long total,int tint) {
        rect(g,x,y,w,2,EDGE);
        if(total>0) rect(g,x,y,(int)(w*Math.clamp(current,0L,total)/total),2,tint);
    }
    private boolean hit(int id,int x,int y,int w,int h,boolean enabled) {
        if(enabled) buttons.add(new Button(id,x,y,w,h));
        return within(x,y,w,h);
    }
    private void button(GuiGraphics g,int id,int x,int y,int w,int h,String s,int tint,boolean enabled,String... hint) {
        boolean over=hit(id,x,y,w,h,enabled);
        int st=!enabled?0:tint==TEAL?2:tint==GOLD?3:tint==RED?4:(over?1:0);
        dev.frontier.client.FrontierUi.button(g,x,y,w,h,st);
        mid(g,s,x,y+(h-8)/2,w,enabled?(st==3?NIGHT:tint):0xff7895a0);
        if(over && hint.length>0) tips(hint);
    }
    private boolean finalLaunch() {
        return tier()==4 && menu.read(ROUNDS)==23 && menu.read(WINDOW)>0;
    }
    private int portColor(int i) {
        if (finalLaunch()) return TEAL;
        if (menu.has(DONE,i) && tier()!=4 || menu.has(READY,i)) return TEAL;
        if (menu.has(STAMPS,i)) return GOLD;
        return tier()==0?SOFT:BLUE;
    }
    private String portStatus(int i) {
        if (finalLaunch()) return "发射";
        if (tier()==5) return "并网";
        if (tier()==0) return "待建";
        if (!menu.has(STAMPS,i)) return "待签";
        if (tier()<4 && menu.has(DONE,i)) return "完工";
        if (menu.read(ACTIVE)>0 && ((menu.read(ACTIVE)-1)&7)==i) return "施工";
        return menu.has(READY,i)?"备齐":"收料";
    }
    private void header(GuiGraphics g) {
        dev.frontier.client.FrontierUi.panel(g,0,0,imageWidth,imageHeight);
        dev.frontier.client.FrontierUi.header(g,2,2,imageWidth-4,22);
        g.renderItem(station,8,5);
        int size=imageWidth>=392?49:36;
        int nav=imageWidth-24-4*size;
        label(g,"天穹枢纽  /  "+SkyOrders.PHASE.get(tier()),27,9,nav-29,TEXT);
        for(int i=0;i<TABS.length;i++){
            var tint=page==i?TEAL:SOFT;
            button(g,TAB+i,nav+size*i,5,size-2,16,TABS[i],tint,true);
        }
        button(g,CLOSE,imageWidth-23,5,18,16,"×",SOFT,true,"Esc · 关闭");
    }
    private void rail(GuiGraphics g) {
        int top=29,wide=margin-6;
        for (int i=0;i<8;i++) {
            int y=top+(foot-top-2)*i/8,height=top+(foot-top-2)*(i+1)/8-y-1;
            int color=portColor(i),cy=y+height/2;
            boolean focus=hit(SECTOR+i,6,y,wide,height,true);
            rect(g,6,y,wide,height,focus?HOVER:selected==i?HIGH:FACE);
            if(selected==i)rect(g,6,y,2,height,TEAL);
            if(wide>90)g.renderItem(seals[i],10,cy-8);
            int left=wide>90?29:11;
            text(g,SkyOrders.name(i),left,cy-4,selected==i?TEXT:SOFT);
            right(g,portStatus(i),margin-5,cy-4,color);
            if(focus) tips("§b"+(i+1)+" · "+SkyOrders.direction(i)+" · "+SkyOrders.name(i)+"港",
                "坐标  "+menu.center.offset(SkyOrders.anchor(i)).toShortString(),
                "§7纪念章  "+seals[i].getHoverName().getString(),"单击查看进料口、需要数量和接线方向");
        }
    }
    private void badge(GuiGraphics g,int x,int y,int w,String k,String v,int tint) {
        dev.frontier.client.FrontierUi.card(g,x,y,w,30);
        label(g,k,x+5,y+4,w-9,SOFT);
        label(g,v,x+5,y+17,w-9,tint);
    }
    private String next() {
        if (menu.flag(8)) return "正在拆 · 保持工地权限并留在附近";
        if (menu.flag(2)) return "已暂停 · 可从中控台恢复";
        if (menu.flag(16)) return "正在补回已付过料的部分，现有地形不动";
        if (!menu.flag(1)) return "拿着发射得到的飞行记录，右击中控台。";
        if (tier()==0) return menu.flag(128)?"正在建基座，请退到空地":"确认施工后请退到空地，避免挡住结构。";
        if (tier()==5) return "八港并网 · 每港可供 8,192 FE/t";
        if (menu.read(STAMPS)!=255) return "在每个港的正面交上对应的联运纪念章。";
        if (tier()==4 && !menu.flag(4)) return menu.read(READY)==255?"首轮已备齐，请在中控台启动试运行":
                "首轮还有 "+(8-Integer.bitCount(menu.read(READY)))+" 座港缺料，点左侧港名查看";
        if (finalLaunch()) return "最后一轮发射中，货已交齐";
        if (tier()==4) return "试运行中 · 每港最多预存两轮的货";
        return "交齐一港就开工，八港完工后进入下一阶段。";
    }
    private String trouble() {
        var pos=new BlockPos(menu.read(X),menu.read(Y),menu.read(Z));
        return SkySite.reason(menu.read(CODE))+"  "+pos.toShortString();
    }

    private void overview(GuiGraphics g) {
        int total=SkySite.ALL.size(),placed=menu.read(PLACED);
        rect(g,body,29,span,26,FACE);
        String n=num(placed)+" / "+num(total);
        label(g,"位置  "+menu.center.toShortString(),body+5,37,span-font.width(n)-16,TEXT);
        right(g,n,body+span-5,37,TEAL);
        bar(g,body,53,span,placed,total,TEAL);
        int w=span/3;
        badge(g,body,59,w-2,"联运签约",Integer.bitCount(menu.read(STAMPS))+" / 8",GOLD);
        boolean supply=tier()==4&&!finalLaunch();
        String label=tier()==5?"完工港口":finalLaunch()?"末轮发射":tier()<4?"本期完工":
            menu.read(WINDOW)>0?"下轮备料":"本轮备齐";
        badge(g,body+w,59,w-2,label,Integer.bitCount(menu.read(supply?READY:DONE))+" / 8",TEAL);
        badge(g,body+2*w,59,span-2*w,"在轨集光帆",menu.read(ROUNDS)+" / 24",BLUE);
        int cy=(foot+90)/2, cx=body+Math.min(60,(foot-94)/2), radius=Math.min(37,(foot-114)/2);
        for(int i=0;i<72;i++) {
            double a=i*Math.PI/36;
            int px=cx+(int)Math.round(radius*Math.sin(a)),py=cy-(int)Math.round(radius*Math.cos(a));
            rect(g,px,py,1,1,EDGE);
        }
        rect(g,cx-2,cy-2,5,5,GOLD);
        for(int i=0;i<8;i++){
            int x=cx+(int)Math.round(Math.sin(i*Math.PI/4)*radius), y=cy-(int)Math.round(Math.cos(i*Math.PI/4)*radius);
            boolean over=hit(SECTOR+i,x-7,y-7,15,15,true);
            if(i==selected || over)rect(g,x-6,y-6,13,13,TEAL);
            rect(g,x-5,y-5,11,11,HIGH);
            mid(g,Integer.toString(i+1),x-5,y-4,11,portColor(i));
            if(over) tips(SkyOrders.direction(i)+" · "+SkyOrders.name(i)+"港",menu.center.offset(SkyOrders.anchor(i)).toShortString());
        }
        int left=cx+radius+14,area=body+span-left;
        int earned=0;
        for (int i=0;i<4;i++) if (tier()>=i+2 && !menu.has(GIFTS,i)) earned++;
        String top=tier()==5?"全部完成  ·  准点 "+menu.read(PUNCTUAL)+" 轮":
            tier()==4&&menu.flag(4)?menu.read(WINDOW)>0?"发射倒计时  "+Math.ceilDiv(menu.read(WINDOW),20)+" 秒":
            menu.read(READY)==255?"八港已备齐":"等待八个港补货":"北起顺时针  1–8";
        String[] lines=tier()==0?new String[]{top,"面板统一朝南","八种联运纪念章各一枚","施工占地 69 × 69","高 57 格，上空要空着"}:
            new String[]{top,"西侧三路固体","东侧液口和电口","接口也能从底部接入",earned>0?"回执页可领 "+earned+" 件":"点左侧港名查用料"};
        for(int i=0;i<lines.length;i++)
            label(g,lines[i],left,cy-32+i*14,area,i==0?GOLD:i==4?TEAL:TEXT);
        if(area<109 && within(left,cy-36,area,70)) tips(lines);
    }
    private void order(GuiGraphics g) {
        var o=SkyOrders.order(selected,order);
        boolean current=order==tier();
        String coords=menu.center.offset(SkyOrders.anchor(selected)).toShortString();
        label(g,SkyOrders.direction(selected)+" · "+o.title(),body+1,32,span-font.width(coords)-6,TEXT);
        right(g,coords,body+span,32,SOFT);
        for(int i=0;i<4;i++) {
            int x=body+span*i/4;
            button(g,ORDER+i,x,46,body+span*(i+1)/4-x-1,15,STAGES[i],i+1==order?TEAL:SOFT,true,
                SkyOrders.PHASE.get(i+1)+(i+1==tier()?" · 正在进行":" · 用料预览"));
        }
        int end=body+span;
        for(int k=0;k<5;k++){
            int y=65+(foot-83)*k/5,height=65+(foot-83)*(k+1)/5-y-1,cy=y+height/2;
            Piece v=material(k);
            int have=current?menu.paid(selected,k):0,need=o.need(k);
            boolean complete=current && (have>=need || (tier()==4 && menu.read(ROUNDS)+(menu.read(WINDOW)>0?1:0)>=24));
            int tint=complete?TEAL:k==3?BLUE:k==4?GOLD:SOFT;
            boolean over=hit(RECIPE+k,body,y,span,height,k!=4 && DispatchScreen.recipes!=null);
            rect(g,body,y,span,height,over?HOVER:FACE);
            if(v.icon instanceof ItemStack item) g.renderItem(item,body+3,cy-8);
            else if(k==3) {
                rect(g,body+7,cy,9,5,BLUE); rect(g,body+9,cy-3,5,6,BLUE); rect(g,body+11,cy-6,1,3,BLUE);
                rect(g,body+8,cy+1,2,2,TEXT);
            } else {
                rect(g,body+11,cy-6,3,6,GOLD);rect(g,body+7,cy-1,9,2,GOLD);rect(g,body+9,cy+1,3,5,GOLD);
            }
            boolean paid=current&&finalLaunch();
            String amount=(paid?"末轮已付  ":current?num(have)+" / ":"")+num(need)+(k==3?" mB":k==4?" FE":"");
            String title=(k<3?(char)('A'+k)+"  ":"")+v.name;
            label(g,title,body+23,cy-4,span-font.width(amount)-33,TEXT);
            right(g,amount,end-4,cy-4,tint);
            if(current)bar(g,body,y+height-2,span,paid?need:have,need,tint);
            if(over) {
                tips("§6"+v.name+"   "+PORT[k],"本期需求  "+num(need)+v.unit+(order==4?" / 轮":""),
                    paid?"§b最后一轮的货已扣，不用再补。":current?(order==4?"港内预存  ":"已交付  ")+num(have)+v.unit+
                    "   还缺 "+num(Math.max(0,need-have)): "§7只是预览：现在这个阶段还不用交",
                    order==4?"§b24 轮合计  "+num(24L*need)+v.unit:"§7按实际收到的扣除，不退还。");
                if(order==4) tip.add(Component.literal(k==4?"§e按时需要供电  "+num(need/600)+" FE/t":"§b按时需要供料  "+num(2L*need)+v.unit+" / 分"));
                if(k!=4 && DispatchScreen.recipes!=null)tip.add(Component.literal("§7单击在 JEI 里看做法"));
            }
        }
        String note=!menu.has(STAMPS,selected)?"正面交付  "+seals[selected].getHoverName().getString():
            order==4?"一轮 30 秒，可预存两轮；这里显示一轮的量":"A / B / C 从南至北 · 流体在东北角";
        label(g,note,body+2,foot-14,span-4,GOLD);
    }
    private void awards(GuiGraphics g) {
        label(g,"个人回执  /  每位队员各领一次",body+1,34,span-4,TEXT);
        for (int i=0;i<4;i++) {
            int top=51+(foot-56)*i/4,h=51+(foot-56)*(i+1)/4-top-2,cy=top+h/2;
            rect(g,body,top,span,h,FACE);
            g.renderItem(gifts[i],body+5,cy-8);
            label(g,gifts[i].getHoverName().getString(),body+27,cy-4,span-91,i==3?GOLD:TEXT);
            boolean done=menu.has(GIFTS,i),ready=tier()>=i+2;
            button(g,4+i,body+span-56,cy-8,52,16,done?"已领取":!ready?"未完工":main()?"领取":"回中控",
                TEAL,!done&&ready&&admin()&&menu.flag(64),"§b"+SkyOrders.PHASE.get(i+1)+"后开放",
                done?"纪念品已发到个人背包。":"中控台领取 · 背包需有一个空格。");
        }
    }
    private void receivers(GuiGraphics g) {
        label(g,"轨道受电器  /  全队共享 8 台",body,32,span,TEXT);
        label(g,"每台 2,048 FE/t，可装在远处单独供电",body,46,span,GOLD);
        for (int i=0;i<8;i++) {
            int col=i%2,row=i/2;
            int x=body+span*col/2,y=63+(foot-82)*row/4,h=63+(foot-82)*(row+1)/4-y-2,w=span/2-2;
            int state=menu.receiver(i);
            boolean ready=tier()==5 && main() && (state==2 || admin() && menu.flag(64));
            String action=tier()<5?"未开放":state==0?"领取":state==1?"补发":main()?"定位":"已安装";
            boolean over=hit((state==2?LOCATE:state==1?16:8)+i,x,y,w,h,ready);
            rect(g,x,y,w,h,over&&ready?HOVER:FACE);
            String name=(i+1)+"  "+SkyOrders.name(i);
            text(g,name,x+5,y+(h-8)/2,TEXT);
            right(g,action,x+w-5,y+(h-8)/2,state==2?TEAL:ready?GOLD:SOFT);
            if(over) tips("§b第 "+(i+1)+" 号受电器","要 3×3×3 空间，放下后自动成型。",
                "它所在区块要加载；中控台那边不用。",
                state==1?"§e补发后上一件作废，请先跟队友确认。":state==2?
                (main()?"§a已安装。点击会关闭界面，坐标显示在聊天栏。":"§a请在中控台定位已安装的受电器。"):
                "§7联合试运行完成后到中控台领取。");
        }
    }

    private void controls(GuiGraphics g) {
        int code=menu.read(CODE);
        String note=code==SkySite.OK?next():trouble();
        rect(g,6,foot,imageWidth-12,1,EDGE);
        label(g,note,8,foot+4,imageWidth-16,code==SkySite.OK?SOFT:GOLD);
        if(within(6,foot,imageWidth-12,15))tips(note,next());
        int y=foot+17,wide=imageWidth-12;
        if(page==1){
            for (int i=0;i<3;i++) {
                int x=6+wide*i/3;
                String name=i==0?"本港规划":i==1?"本期八港":"全程总量";
                var shortcut=dev.frontier.industry.IndustryClient.PLAN;
                if(i==0&&!shortcut.isUnbound()){
                    String withKey=name+"  "+shortcut.getTranslatedKeyMessage().getString();
                    if(font.width(withKey)<wide/3-9)name=withKey;
                }
                button(g,PLAN+i,x,y,6+wide*(i+1)/3-x-2,18,name,i==2?GOLD:TEAL,true,
                    i==0?"只算选中的港和阶段":i==1?"把这一期八个港的需求加在一起":"三期施工加 24 轮试运行的总用量",
                    i!=2&&order==tier()?"§a已扣掉现在交过的部分。":"§7不含八份联运合同、中控台和周边建设。");
            }
            return;
        }
        if(page!=0 || !admin()){
            if(page!=0)button(g,TAB,6,y,wide/2-1,18,"返回工程",SOFT,true);
            button(g,TAB+1,page==0?6:7+wide/2,y,page==0?wide:wide/2-1,18,"查看用料",TEAL,true);
            return;
        }
        boolean work=menu.flag(128),owner=menu.flag(32);
        int col=wide/3;
        if(maintenance) {
            button(g,MAINTENANCE,6,y,col-2,18,"返回",TEAL,true);
            if(work&&!menu.flag(16))button(g,3,6+col,y,col-2,18,"修复",SOFT,true,
                    "补回已付过料的部分，不改其他方块。","修复会解除暂停。");
            if(owner)button(g,24,6+col*2,y,wide-col*2,18,work?"拆解":"撤销登记",RED,true,
                    "§c仅登记人可操作。已交付的物资不退。","要再确认一次。");
            return;
        }
        boolean start=tier()==4&&!menu.flag(4)&&menu.read(READY)==255&&menu.flag(64);
        boolean broken=work&&!menu.flag(16)&&(code==SkySite.BROKEN||code==SkySite.MISSING_DOCK||code==SkySite.CHANGED);
        int first=!work?0:broken?3:start?2:TAB+1;
        String label=first==0?"组装基座":first==2?"启动试运行":"用料 / 规划";
        button(g,first,6,y,work?col-2:2*col-2,18,broken?"修复":label,TEAL,true,
            first==0?"请留出施工空间，并确认工地权限。":first==2?"八座港首轮已备齐。":broken?"补回受损部分，不再扣料。修复会解除暂停。":"选港查看用料，或规划整期生产。");
        if(work)button(g,1,6+col,y,col-2,18,menu.flag(2)?"恢复":"暂停",GOLD,true,"同时暂停或恢复施工、试运行和港口收货。");
        if(owner||work&&!menu.flag(16))button(g,MAINTENANCE,6+col*2,y,wide-col*2,18,"维护",SOFT,true,
                owner?work?"修复或拆解工程":"撤销登记":"检查和修复工程");
    }
    private void dialog(GuiGraphics g) {
        int w=Math.min(270,imageWidth-18),x=(imageWidth-w)/2,y=(imageHeight-92)/2;
        buttons.clear();
        tip.clear();
        rect(g,0,0,imageWidth,imageHeight,0xd0041018);
        rect(g,x,y,w,92,EDGE); rect(g,x+1,y+1,w-2,90,NIGHT);
        boolean remove=menu.armed()==24;
        String title=remove?(menu.flag(128)?"拆解整座枢纽？":"撤销飞行登记？"):"补发 "+(menu.armed()-15)+" 号受电器？";
        text(g,title,x+10,y+10,RED);
        label(g,remove?"将清除本次登记及施工进度，无法撤销。":"同编号的旧物品立刻作废。",x+10,y+29,w-20,TEXT);
        label(g,remove?"已投入的物资和纪念章不退。":"只在旧件确实丢了时才补发。",x+10,y+43,w-20,SOFT);
        button(g,CANCEL,x+10,y+61,w/2-13,19,"取消",TEAL,true);
        button(g,CONFIRM,x+w/2+3,y+61,w/2-13,19,"确认",RED,true);
    }
    @Override protected void renderLabels(GuiGraphics g,int x,int y) {}
    @Override protected void renderBg(GuiGraphics g,float partial,int mx,int my) {
        mouseX=mx-leftPos; mouseY=my-topPos;
        buttons.clear(); tip.clear();
        if (prior!=tier()) {
            if (tracking) order=stage();
            prior=tier();
        }
        g.pose().pushPose();
        g.pose().translate(leftPos,topPos,0);
        header(g); rail(g);
        switch(page) {
            case 0 -> overview(g);
            case 1 -> order(g);
            case 2 -> awards(g);
            case 3 -> receivers(g);
        }
        controls(g);
        if(menu.armed()>=0) dialog(g);
        g.pose().popPose();
    }
    @Override public void render(GuiGraphics g,int mx,int my,float partial){
        super.render(g,mx,my,partial);
        if(entryX==Integer.MIN_VALUE){entryX=mx;entryY=my;}
        if(mx!=entryX || my!=entryY)moved=true;
        if(moved && !tip.isEmpty())g.renderComponentTooltip(font,tip,mx,my);
    }
    private void plan(int id){
        SkyBill bill=switch(id) {
            case PLAN+1 -> SkyBill.of(-1,order,menu);
            case PLAN+2 -> SkyBill.complete();
            default -> SkyBill.of(selected,order,menu);
        };
        minecraft.setScreen(new PlannerScreen(this,bill));
    }
    private void click(int id){
        minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK,1f));
        if (id==CLOSE) onClose();
        else if (id==MAINTENANCE) maintenance=!maintenance;
        else if (id>=PLAN) plan(id);
        else if (id>=RECIPE) {
            Object ingredient=material(id-RECIPE).icon();
            if(DispatchScreen.recipes!=null)DispatchScreen.recipes.accept(ingredient instanceof ItemStack s?s.copy():((FluidStack)ingredient).copy());
        } else if (id>=ORDER) { order=id-ORDER+1; tracking=order==stage(); }
        else if (id>=TAB) { page=id-TAB; maintenance=false; }
        else if (id>=SECTOR) { selected=id-SECTOR; page=1; maintenance=false; }
        else if (minecraft.gameMode!=null) minecraft.gameMode.handleInventoryButtonClick(menu.containerId,id);
    }
    @Override public boolean mouseClicked(double x,double y,int button) {
        if(button==0)for(var b:buttons) if(b.inside((int)x-leftPos,(int)y-topPos)) { click(b.id); return true; }
        return true;
    }
    @Override public boolean keyPressed(int key,int scan,int mods) {
        if(menu.armed()>=0 && key==256){click(CANCEL);return true;}
        if(menu.armed()<0){
            if(maintenance&&key==256){maintenance=false;return true;}
            if(dev.frontier.industry.IndustryClient.PLAN.matches(key,scan)){plan(PLAN);return true;}
            if(key==264 || key==265){selected=Math.floorMod(selected+(key==264?1:-1),8);page=1;return true;}
        }
        return super.keyPressed(key,scan,mods);
    }
}
