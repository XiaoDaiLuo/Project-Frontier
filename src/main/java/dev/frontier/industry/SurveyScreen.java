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
    private int tab,offset,capacity,focus,grab=-1;
    private List<Row> rows;
    SurveyScreen(SurveyMenu menu,Inventory inventory,Component title){
        super(menu,inventory,title);
        change(menu.report.rows().isEmpty()?0:menu.report.rows().getFirst().group());
    }
    private void change(int index){
        tab=index;offset=0;focus=0;grab=-1;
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
        if(x<8||x>=imageWidth-13||y<51||y>=51+23*capacity)return -1;
        int n=offset+(int)((y-51)/23);
        return n<rows.size()?n:-1;
    }
    private void scroll(int delta){
        offset=Math.clamp(offset+delta,0,Math.max(0,rows.size()-capacity));
        focus=Math.clamp(focus,offset,offset+capacity-1);
    }
    private int track(){return 23*capacity-2;}
    private int thumb(){return Math.max(10,track()*capacity/rows.size());}
    private int thumbTop(){return 51+(track()-thumb())*offset/(rows.size()-capacity);}
    private void drag(double y){
        if(grab<0||rows.size()<=capacity)return;
        scroll((int)Math.round((y-51-grab)*(rows.size()-capacity)/(track()-thumb()))-offset);
    }
    private void rect(GuiGraphics g,int x,int y,int w,int h,int color){g.fill(x,y,x+w,y+h,color);}
    private void text(GuiGraphics g,String s,int x,int y,int c){g.drawString(font,s,x,y,c,false);}
    private String clip(String s,int span){return font.width(s)>span?font.plainSubstrByWidth(s,span-8)+"…":s;}
    private void right(GuiGraphics g,String s,int end,int y,int c){text(g,s,end-font.width(s),y,c);}
    private static Block block(Row row){return BuiltInRegistries.BLOCK.byId(row.block());}
    private static String label(Row r){
        if(r.code()==60||r.code()>=65&&r.code()<=75)
            return Component.translatable("wiring.frontier.issue."+(r.code()==60?8:r.code()-64)).getString();
        if(r.code()<PlantEntity.STATES.length)return PlantEntity.STATES[r.code()];
        if(r.code()>=32&&r.code()<=38)return Component.translatable("grid.frontier.line_status."+(r.code()-32)).getString();
        if(r.code()>=40&&r.code()<=47)return Component.translatable("grid.frontier.status."+(r.code()-40)).getString();
        return switch(r.code()){
            case 16->"没对准矿点";case 17->"钻头不够硬";case 18->"暂停";case 19,55->"红石停机";
            case 20->"出料口满";case 21->"供电不足";case 22->"开采中";
            case 48->"出口堵住";case 49->"缺少水源";case 50->"缺电";case 51->"未设定物品";
            case 52->"正在凑数";case 53->"满罐";case 54->"缓冲";case 56->"接口就绪";
            case 57->"收货站失效";case 58->"出口未加载";case 59->"连接权限不足";default->"待检查";
        };
    }
    private static String details(Row r){
        if(r.code()<16&&block(r) instanceof PlantBlock p){
            var plans=Catalog.list(p.key);
            String process=r.recipe()>=0&&r.recipe()<plans.size()?plans.get(r.recipe()).title():"自动匹配";
            if(r.code()==0&&r.b()>0)return process+" · 缺"+Item.byId(r.b()).getDescription().getString();
            if(r.code()==6)return process+(r.b()<0?" · 液体不匹配":" · 差 "+r.b()+" mB");
            return process+" · "+(r.code()==1?r.b()+"%  ":"")+r.a()+" FE/t";
        }
        if(r.code()<32)return r.a()+" FE/t · 存料 "+r.b()+" 件";
        if(r.code()<40||r.code()>=65&&r.code()<=75)return r.a()+" / "+r.b()+" FE/t";
        if(r.code()<48||r.code()==60)return r.a()+" FE/t · "+r.b()+" FE";
        String face=switch(Direction.from3DDataValue(r.b())){
            case NORTH->"北";case SOUTH->"南";case EAST->"东";case WEST->"西";case UP->"上";case DOWN->"下";
        };
        return "朝"+face+" · "+r.a()+(block(r) instanceof LineBlock l&&l.wet?" mB":" 件");
    }
    private static String advice(Row r){
        if(r.code()==60||r.code()>=65&&r.code()<=75)
            return Component.translatable("wiring.frontier.fix."+(r.code()==60?8:r.code()-64)).getString();
        return switch(r.code()){
            case 0->"按配方补充缺少的原料。";
            case 1,22,35,40,56->"工作正常";
            case 2,21,50->"检查机器电口、供电端子和发电余量。";
            case 3,20,48->"检查输出箱、副产物出口和传送带方向。";
            case 4->"机器已暂停，在机器面板点继续。";
            case 18->"钻机已暂停，双手空着潜行右击恢复。";
            case 5,19,43,55->"检查附近的红石火把、拉杆、粉线与相邻方块的供电信号。";
            case 6->"检查液体种类和管道方向。用鼠标拿起便携液罐左键点进液槽，可抽走旧液体。";
            case 7->"淬石床正下方要有静止熔岩源，用烧不着的方块把熔岩和水隔开。";
            case 8->"检查机身是否完整、领地是否允许操作。";
            case 9->"请先在试验台完成这台机器需要的研究。";
            case 10->"请让原队队员到现场检查机器归属。";
            case 11->"原工艺不可用，请重新选配方。";
            case 16,17->"钻机要放在矿点正上方，太硬的矿要换涡轮钻机。";
            case 32->"用架线盘接好端子和输电塔，端子背面要贴住机器。";
            case 33->"检查线路另一端的连接和供电状态。";
            case 58->"出口区块未加载，请检查目标站所在区块。";
            case 36->"检查端子是不是断开模式，再看送电方向和贴着的面。";
            case 37->"用电超过线路上限。耗电大的机器请单独拉一条线。";
            case 38,59->"请检查两端设备所属队伍和领地权限。";
            case 41->"给发电设备添燃料，检查给它送燃料的传送带。";
            case 44,45,46->"太阳能板要白天晒得到。风机周围别挡，和邻近风机错开。";
            case 49->"取水泵正下方要有一格静止水源。";
            case 51,52->"拿一叠物品右击设定每批数量，凑够一批才放行。";
            case 53,54->"缓冲储罐可存 64 桶，拆除前请用便携液罐抽走液体。";
            case 57->"收货站变过了。拿航线芯片重新点收货站，再点发货站。";
            default->"数字是刚才扫描时的。再右击一次遥测仪可刷新。";
        };
    }
    @Override protected void renderLabels(GuiGraphics g,int x,int y){}
    @Override protected void renderBg(GuiGraphics g,float delta,int x,int y){
        int mx=x-leftPos,my=y-topPos,w=imageWidth,h=imageHeight;
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        dev.frontier.client.FrontierUi.panel(g,0,0,w,h);
        dev.frontier.client.FrontierUi.header(g,3,3,w-6,20);
        rect(g,8,9,3,11,TINT[1]);text(g,"车间巡检",16,10,LIGHT);
        String area="半径 48 格  /  传送带和管道 "+menu.report.links()+" 段";
        if(menu.report.partial())area="机器太多，只显示一部分";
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
            dev.frontier.client.FrontierUi.button(g,8,by,w-21,21,focus==index?1:0);
            rect(g,10,by+2,2,17,TINT[tab]);
            g.renderItem(new ItemStack(block(r)),13,by+2);
            text(g,clip(block(r).getName().getString(),81),34,by+6,LIGHT);
            text(g,clip(label(r),77),120,by+6,TINT[tab]);
            text(g,clip(details(r),w-252),200,by+6,MUTED);
            right(g,(int)Math.round(Math.sqrt(menu.report.origin().distSqr(r.pos())))+" m",w-19,by+6,LIGHT);
        }
        if(rows.size()>capacity){
            rect(g,w-11,51,6,track(),PLATE);
            rect(g,w-11,thumbTop(),6,thumb(),grab>=0?LIGHT:TINT[tab]);
        }
        int y0=footer();
        rect(g,8,y0,w-16,1,RIM);
        if(rows.isEmpty()){
            text(g,"这一栏没有设备",16,64,LIGHT);
            text(g,clip("只检查已加载且你有权操作的区域，正常的传送带和管道会合并计数。",w-32),16,80,MUTED);
        }else{
            Row active=rows.get(focus);
            String pos="坐标  "+active.pos().toShortString();
            text(g,pos,11,y0+6,TINT[tab]);
            String count=(focus+1)+" / "+rows.size();
            if(menu.report.totals()[tab]>rows.size())count="最近 "+rows.size()+" / "+menu.report.totals()[tab]+" 台";
            right(g,count,w-10,y0+6,MUTED);
            var lines=font.split(Component.literal(advice(active)),w-24);
            for(int i=0;i<Math.min(2,lines.size());i++)g.drawString(font,lines.get(i),11,y0+19+i*10,LIGHT,false);
        }
        rect(g,8,h-20,w-16,14,PLATE);
        text(g,rows.size()>capacity?"滚轮或拖动浏览  ·  单击定位":"单击定位",13,h-17,TINT[2]);
        right(g,"清除导航",w-14,h-17,mx>w-86&&my>=h-20?LIGHT:MUTED);
        g.pose().popPose();
    }
    @Override public boolean mouseClicked(double x,double y,int button){
        double mx=x-leftPos,my=y-topPos;
        if(button!=0)return true;
        if(rows.size()>capacity&&mx>=imageWidth-13&&mx<imageWidth-3&&my>=51&&my<51+track()){
            grab=my>=thumbTop()&&my<thumbTop()+thumb()?(int)my-thumbTop():thumb()/2;
            drag(my);return true;
        }
        if(mx>=8&&mx<8+tabWidth()*4&&my>=26&&my<=45){
            change((int)(mx-8)/tabWidth());return true;
        }
        int idx=rowAt(mx,my);
        if(idx>=0){SurveyMarker.mark(rows.get(idx));onClose();}
        else if(mx>=imageWidth-86&&mx<imageWidth-8&&my>=imageHeight-20&&my<imageHeight-6){SurveyMarker.clear();onClose();}
        return true;
    }
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy){
        if(button==0)drag(y-topPos);
        return true;
    }
    @Override public boolean mouseReleased(double x,double y,int button){
        if(button==0)grab=-1;
        return true;
    }
    @Override public boolean mouseScrolled(double x,double y,double h,double v){scroll(-(int)Math.signum(v));return true;}
    @Override public boolean keyPressed(int key,int code,int mods){
        if(key==262||key==263){change(Math.floorMod(tab+(key==262?1:-1),4));return true;}
        if(key==265||key==264){scroll(key==264?1:-1);return true;}
        return super.keyPressed(key,code,mods);
    }
}
