package dev.frontier.industry;

import java.util.List;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import dev.frontier.industry.SurveyMenu.Row;

/** No slots, routing actions or polling. A row can only create a temporary local waypoint. */
public final class SurveyScreen extends AbstractContainerScreen<SurveyMenu> {
    private static final String[] TABS={"需处理","待补给","作业中","待机"};
    private static final int[] TINT={0xffff9473,0xffffc671,0xff73e4bf,0xffaec0db};
    private static final int INK=0xff0b1d26, PLATE=0xff1b3642, RIM=0xff335565, LIGHT=0xffedf5f5, MUTED=0xffa0bdc8;
    private int tab,offset,capacity,focus;
    private List<Row> rows;
    SurveyScreen(SurveyMenu menu,Inventory inventory,Component title){
        super(menu,inventory,title);
        change(menu.report.rows().isEmpty()?0:menu.report.rows().getFirst().group());
    }
    private void change(int index){
        tab=index;offset=0;focus=0;
        rows=menu.report.rows().stream().filter(r->r.group()==tab).toList();
    }
    @Override protected void init(){
        imageWidth=Math.min(438,width-10);
        capacity=Math.clamp((height-129)/23,3,10);
        imageHeight=119+23*capacity;
        super.init();
        scroll(0);
    }
    private int footer(){return imageHeight-62;}
    private int tabWidth(){return (imageWidth-16)/4;}
    private int rowAt(double x,double y){
        if(x<8||x>=imageWidth-9||y<51||y>=51+23*capacity)return -1;
        int n=offset+(int)((y-51)/23);
        return n<rows.size()?n:-1;
    }
    private void scroll(int delta){
        offset=Math.clamp(offset+delta,0,Math.max(0,rows.size()-capacity));
        focus=Math.clamp(focus,offset,offset+capacity-1);
    }
    private void rect(GuiGraphics g,int x,int y,int w,int h,int color){g.fill(x,y,x+w,y+h,color);}
    private void text(GuiGraphics g,String s,int x,int y,int c){g.drawString(font,s,x,y,c,false);}
    private String clip(String s,int span){return font.width(s)>span?font.plainSubstrByWidth(s,span-8)+"…":s;}
    private void right(GuiGraphics g,String s,int end,int y,int c){text(g,s,end-font.width(s),y,c);}
    private static Block block(Row row){return BuiltInRegistries.BLOCK.byId(row.block());}
    private static String label(Row r){
        if(r.code()<8)return PlantEntity.STATES[r.code()];
        if(r.code()>=32&&r.code()<=38)return Component.translatable("grid.frontier.line_status."+(r.code()-32)).getString();
        if(r.code()>=40&&r.code()<=47)return Component.translatable("grid.frontier.status."+(r.code()-40)).getString();
        return switch(r.code()){
            case 16->"未接矿点";case 17->"钻头不足";case 18->"暂停";case 19,55->"红石锁定";
            case 20->"出料口满";case 21->"供电不足";case 22->"开采中";
            case 48->"出口积压";case 49->"水源缺失";case 50->"缺电";case 51->"未设样品";
            case 52->"集料中";case 53->"满罐";case 54->"缓冲";case 56->"接口就绪";
            case 57->"航线失效";case 58->"出口离线";case 59->"领地阻断";default->"待检查";
        };
    }
    private static String details(Row r){
        if(r.code()<8&&block(r) instanceof PlantBlock p){
            var plans=Catalog.list(p.key);
            String process=r.recipe()>=0&&r.recipe()<plans.size()?plans.get(r.recipe()).title():"自动匹配";
            if(r.code()==0&&r.b()>0)return process+" · 缺"+Item.byId(r.b()).getDescription().getString();
            if(r.code()==6)return process+(r.b()<0?" · 液体不匹配":" · 差 "+r.b()+" mB");
            return process+" · "+(r.code()==1?r.b()+"%  ":"")+r.a()+" FE/t";
        }
        if(r.code()<32)return r.a()+" FE/t · 存料 "+r.b()+" 件";
        if(r.code()<40)return r.a()+" / "+r.b()+" FE/t";
        if(r.code()<48)return r.a()+" FE/t · "+r.b()+" FE";
        String face=switch(Direction.from3DDataValue(r.b())){
            case NORTH->"北";case SOUTH->"南";case EAST->"东";case WEST->"西";case UP->"上";case DOWN->"下";
        };
        return "朝"+face+" · "+r.a()+(block(r) instanceof LineBlock l&&l.wet?" mB":" 件");
    }
    private static String advice(Row r){
        return switch(r.code()){
            case 0->"先固定工艺，对照配方检查进料。补料按钮能从背包补足一批。";
            case 1,22->"设备正在作业。请保持供电，并为下一批产物留出位置。";
            case 2,21,50->"检查供电端子、线路余量和燃料，确认电源与设备共面相邻。";
            case 3,20,48->"检查下游是否满仓、接反或停机。双产物工艺要给副产物留出口。";
            case 4,18->"手动暂停。打开机器面板恢复，钻机可用双手空置潜行右击。";
            case 5,19,43,55->"检查附近的红石火把、拉杆、粉线与相邻方块的供电信号。";
            case 6->"核对液种与管线方向。拿起便携液罐左击进液槽，可回收旧液。";
            case 7->"淬石床下方需要静止熔岩源。请用不燃方块将熔岩与水隔开。";
            case 16,17->"钻机紧贴矿点正上方。硬度过高的矿点需改用涡轮钻机。";
            case 32->"用架线盘连接端子和铁塔，端子背面贴住设备。";
            case 33,58->"确认目标区块已加载。即使远处有画面，设备也可能暂停运转。";
            case 36->"检查端子的隔离开关，再核对传输模式和接触面。";
            case 37->"需求达到线路上限。给大功率设备单独铺设一条线路。";
            case 38,59->"用 FTB 地图核对两端。统一为同队认领，或两端均在野外。";
            case 41->"请添入适用燃料，检查负责为电源供料的支线。";
            case 44,45,46->"太阳能依赖日照。风机请保留净空，错开相邻风机。";
            case 49->"取水泵下方须紧贴一格静止水源。";
            case 51,52->"手持样品堆右击设置整批数量。集齐后才向前放行。";
            case 53,54->"缓冲罐可存 64 桶，拆除前请用便携液罐回收余液。";
            case 57->"收货站已变化。用航线芯片重记收货站，再绑定发货站。";
            default->"数值来自本次巡检。重新右击遥测仪可取得新读数。";
        };
    }
    @Override protected void renderLabels(GuiGraphics g,int x,int y){}
    @Override protected void renderBg(GuiGraphics g,float delta,int x,int y){
        int mx=x-leftPos,my=y-topPos,w=imageWidth,h=imageHeight;
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        dev.frontier.client.FrontierUi.panel(g,0,0,w,h);
        dev.frontier.client.FrontierUi.header(g,3,3,w-6,20);
        rect(g,8,9,3,11,TINT[1]);text(g,"车间巡检",16,10,LIGHT);
        String area="半径 48 格  /  管带 "+menu.report.links()+" 段";
        if(menu.report.partial())area="密集区 · 局部取样";
        right(g,area,w-10,10,menu.report.partial()?TINT[1]:MUTED);
        for(int i=0;i<4;i++){
            int bx=8+i*tabWidth();
            dev.frontier.client.FrontierUi.button(g,bx,26,tabWidth()-3,19,i==tab?2:0);
            if(tab==i)rect(g,bx+2,43,tabWidth()-7,2,TINT[i]);
            String txt=TABS[i]+"  "+menu.report.totals()[i];
            text(g,txt,bx+(tabWidth()-font.width(txt))/2,31,TINT[i]);
        }
        int hover=rowAt(mx,my);
        if(hover>=0)focus=hover;
        for(int i=0;i<capacity&&offset+i<rows.size();i++){
            int index=i+offset;Row r=rows.get(index);int by=51+i*23;
            dev.frontier.client.FrontierUi.button(g,8,by,w-20,21,focus==index?1:0);
            rect(g,10,by+2,2,17,TINT[tab]);
            g.renderItem(new ItemStack(block(r)),13,by+2);
            text(g,clip(block(r).getName().getString(),81),34,by+6,LIGHT);
            text(g,label(r),120,by+6,TINT[tab]);
            text(g,clip(details(r),w-230),178,by+6,MUTED);
            right(g,(int)Math.round(Math.sqrt(menu.report.origin().distSqr(r.pos())))+" m",w-19,by+6,LIGHT);
        }
        if(rows.size()>capacity){
            int k=capacity*23-2,bar=Math.max(9,k*capacity/rows.size());
            rect(g,w-8,51,2,k,PLATE);
            rect(g,w-8,51+(k-bar)*offset/(rows.size()-capacity),2,bar,TINT[tab]);
        }
        int y0=footer();
        rect(g,8,y0,w-16,1,RIM);
        if(rows.isEmpty()){
            text(g,"这一栏没有设备",16,64,LIGHT);
            text(g,clip("只检查有操作权限的加载区域，正常中间管带会合并计数。",w-32),16,80,MUTED);
        }else{
            Row active=rows.get(focus);
            String pos="坐标  "+active.pos().toShortString();
            text(g,pos,11,y0+6,TINT[tab]);
            String count=(focus+1)+" / "+rows.size();
            if(menu.report.totals()[tab]>rows.size())count="最近 "+count;
            right(g,count,w-10,y0+6,MUTED);
            var lines=font.split(Component.literal(advice(active)),w-24);
            for(int i=0;i<Math.min(2,lines.size());i++)g.drawString(font,lines.get(i),11,y0+19+i*10,LIGHT,false);
        }
        rect(g,8,h-20,w-16,14,PLATE);
        text(g,"滚轮翻页  ·  单击定位",13,h-17,TINT[2]);
        right(g,"清除导航",w-14,h-17,mx>w-86&&my>=h-20?LIGHT:MUTED);
        g.pose().popPose();
    }
    @Override public boolean mouseClicked(double x,double y,int button){
        double mx=x-leftPos,my=y-topPos;
        if(button!=0)return true;
        if(mx>=8&&mx<8+tabWidth()*4&&my>=26&&my<=45){
            change((int)(mx-8)/tabWidth());return true;
        }
        int idx=rowAt(mx,my);
        if(idx>=0){SurveyMarker.mark(rows.get(idx));onClose();}
        else if(mx>=imageWidth-86&&mx<imageWidth-8&&my>=imageHeight-20&&my<imageHeight-6){SurveyMarker.clear();onClose();}
        return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double h,double v){scroll(-(int)Math.signum(v));return true;}
    @Override public boolean keyPressed(int key,int code,int mods){
        if(key==262||key==263){change(Math.floorMod(tab+(key==262?1:-1),4));return true;}
        if(key==265||key==264){scroll(key==264?1:-1);return true;}
        return super.keyPressed(key,code,mods);
    }
}
