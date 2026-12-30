package dev.frontier.industry;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;

/** One column per complete second. A blank column and a measured zero have different baselines. */
final class FlowScreen extends AbstractContainerScreen<FlowMenu> {
    private static final int INK=0xff091b25, PLATE=0xff152f3c, RIM=0xff315363, LIGHT=0xffecf6f6,
        GOLD=0xffffbc61, MINT=0xff6de4bf, BLUE=0xff6dbde7, FAINT=0xffa4c2d0, ALERT=0xffff9274;
    private final boolean fluid;
    private final String unit;
    private final ItemStack icon;
    FlowScreen(FlowMenu menu, Inventory inventory, Component title){
        super(menu,inventory,title);
        fluid=menu.kind.wet;
        unit=fluid?" mB":" 件";
        icon=menu.kind.asItem().getDefaultInstance();
    }
    @Override protected void init(){
        imageWidth=Math.min(414,width-10);
        imageHeight=Math.min(221,height-10);
        super.init();
    }
    @Override protected void renderLabels(GuiGraphics g,int x,int y){}
    @Override public boolean mouseClicked(double x,double y,int btn){return true;}
    private void text(GuiGraphics g,String s,int x,int y,int ink){g.drawString(font,s,x,y,ink,false);}
    private void right(GuiGraphics g,String s,int x,int y,int ink){text(g,s,x-font.width(s),y,ink);}
    private void box(GuiGraphics g,int x,int y,int w,int h,int c){g.fill(x,y,x+w,y+h,c);}
    private String compact(long count){
        if(fluid&&count>=10000)return (count/1000)+"."+(count/100%10)+" 桶";
        if(count>=1000000)return count/10000+" 万"+unit;
        return count+unit;
    }
    private void metric(GuiGraphics g,int x,int w,String caption,String value,int color){
        dev.frontier.client.FrontierUi.card(g,x,29,w,34);
        box(g,x+2,31,2,30,color);
        text(g,caption,x+7,35,FAINT);
        text(g,value,x+7,49,color);
    }
    private String state(){
        return switch(menu.status()){
            case 48->"出口积压";case 49->"检查水源";case 50->"缺电";case 51->"未设样品";
            case 52->"集料中";case 53->"满罐";case 55->"红石锁定";case 57->"航线失效";
            case 58->"出口离线";case 59->"领地阻断";
            default->menu.size()==0?"开始取样":menu.total(5)>0?"输送中":"暂无出货";
        };
    }
    @Override protected void renderBg(GuiGraphics g,float partial,int x,int y){
        int mx=x-leftPos,my=y-topPos,w=imageWidth,h=imageHeight,count=menu.size(),color=fluid?BLUE:MINT;
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        dev.frontier.client.FrontierUi.panel(g,0,0,w,h);
        dev.frontier.client.FrontierUi.header(g,3,3,w-6,22);
        g.renderItem(icon,8,7);
        text(g,"流量记录",29,11,GOLD);
        text(g,icon.getHoverName().getString(),83,11,LIGHT);
        right(g,menu.pos.toShortString(),w-10,11,FAINT);
        int tile=(w-22)/3,seconds=Math.min(5,count);
        metric(g,8,tile,seconds==0?"短时折算":"近 "+seconds+" 秒折算",count==0?"—":compact(menu.rate(5))+"/分",color);
        metric(g,11+tile,tile,count==0?"平均速率":"近 "+count+" 秒平均",count==0?"—":compact(menu.rate(60))+"/分",LIGHT);
        metric(g,14+tile*2,w-22-tile*2,"窗口总量",compact(menu.total(60)),GOLD);

        int top=86,bottom=h-54,span=w-20,max=0;
        for(int i=0;i<count;i++)max=Math.max(max,menu.amount(i));
        int hover=mx>=10&&mx<w-10&&my>=top&&my<=bottom?59-((mx-10)*60+59)/span:-1;
        String caption=hover>=0&&hover<count?(hover==0?"上一秒":(hover+1)+" 秒前")+"  "+menu.amount(hover)+unit:"每秒发出量";
        text(g,caption,10,72,hover>=0&&hover<count?GOLD:LIGHT);
        right(g,"峰值  "+max+unit+"/秒",w-10,72,FAINT);
        for(int i=0;i<=3;i++)box(g,10,top+(bottom-top)*i/3,span,1,PLATE);
        for(int i=0;i<60;i++){
            int start=10+span*i/60,wide=span*(i+1)/60-span*i/60-1,age=59-i;
            if(i%10==0)box(g,start,top,1,bottom-top+1,PLATE);
            if(age>=count)continue;
            if(age==hover)box(g,start,top,wide,bottom-top,RIM);
            int n=menu.amount(age);
            int bars=n==0?1:(int)Math.max(2,(long)(bottom-top)*n/Math.max(1,max));
            box(g,start,bottom-bars+1,wide,bars,age==hover?GOLD:n==0?RIM:color);
        }
        if(count==0)g.drawCenteredString(font,"等待首个完整游戏秒",w/2,(top+bottom)/2-4,FAINT);
        text(g,"60 秒前",10,bottom+5,FAINT);
        right(g,"现在",w-10,bottom+5,FAINT);
        String status=state();
        text(g,status,10,h-31,switch(menu.status()){case 48,49,50,51,55,57,58,59->ALERT;default->color;});
        right(g,"当前缓冲  "+menu.stock()+unit,w-10,h-31,LIGHT);
        String help=w>=354?"每秒更新，关窗后继续记录。区块卸载或拆除后清零。":"关窗继续记录，区块卸载或拆除清零。";
        text(g,help,10,h-16,FAINT);
        g.pose().popPose();
    }
}
