package dev.frontier.dispatch;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.fluids.FluidStack;

/** Client view. This screen never grants a reward or modifies an inventory. */
public final class DispatchScreen extends AbstractContainerScreen<DispatchMenu> {
    private static final int INK=0xff0a1b25,PLATE=0xff152f3c,RIM=0xff315363,LIGHT=0xffecf6f6,
        GOLD=0xffffbc61,MINT=0xff6de4bf,BLUE=0xff6dbde7,FAINT=0xffa4c2d0,ALERT=0xffff9274;
    private static final int CHOOSE=20,BACK=21,PLAN=22;
    public static Consumer<Object> recipes;
    private final ItemStack[] badges=Charter.ALL.stream().map(c->c.award().getDefaultInstance()).toArray(ItemStack[]::new);
    private final ItemStack board=new ItemStack(Dispatch.BOARD.get());
    private int index;
    private boolean signing;
    private int mx,my;
    private final ArrayList<Component> hint=new ArrayList<>();
    private record Control(int id,String label,int col) {}
    private record Supply(ItemStack icon,FluidStack fluid,String name,String unit,int volume,int color) {}
    private List<Supply> plan=List.of();
    private Charter current;

    public DispatchScreen(DispatchMenu menu,Inventory player,Component title){super(menu,player,title);}
    @Override protected void init(){
        imageWidth=Math.min(448,width-10);
        imageHeight=Math.min(242,height-8);
        super.init();
    }
    @Override protected void renderLabels(GuiGraphics g,int mx,int my){}
    private int left(){return imageWidth>=376?106:85;}
    private int rowY(int i){return 29+(imageHeight-35)*i/8;}
    private int supplyY(int i){return 67+(imageHeight-141)*i/plan.size();}
    private int controlsY(){return imageHeight-26;}
    private int buttonX(int side){return side==0?left():left()+(imageWidth-left()-4)/2;}
    private int buttonWidth(){return (imageWidth-left()-12)/2;}
    private boolean inside(int x,int y,int w,int h){return x<=mx&&mx<x+w&&y<=my&&my<y+h;}
    private void text(GuiGraphics g,String s,int x,int y,int c){g.drawString(font,s,x,y,c,false);}
    private void right(GuiGraphics g,String s,int x,int y,int c){text(g,s,x-font.width(s),y,c);}
    private void box(GuiGraphics g,int x,int y,int w,int h,int c){if(w>0&&h>0)g.fill(x,y,x+w,y+h,c);}
    private void framePanel(GuiGraphics g,int w,int h){
        dev.frontier.client.FrontierUi.panel(g,0,0,w,h);
        dev.frontier.client.FrontierUi.header(g,3,3,w-6,20);
    }
    private void lines(GuiGraphics g,String s,int x,int y,int w,int c){
        for(var line:font.split(Component.literal(s),w)){
            if(y+8>controlsY()-2)break;
            g.drawString(font,line,x,y,c,false);
            y+=10;
        }
    }
    private void tips(String... lines){for(String line:lines)hint.add(Component.literal(line));}
    private void focus(){
        if(menu.contract()>=0){
            index=Math.min(menu.contract(),badges.length-1);
            signing=false;
        }
        Charter next=Charter.ALL.get(index);
        if(current==next)return;
        current=next;
        plan=new ArrayList<>();
        var a=current.itemA().getDefaultInstance();
        var b=current.itemB().getDefaultInstance();
        plan.add(new Supply(a,null,a.getHoverName().getString()," 件",current.quantityA(),MINT));
        plan.add(new Supply(b,null,b.getHoverName().getString()," 件",current.quantityB(),MINT));
        if(current.mb()>0){
            FluidStack liquid=new FluidStack(current.medium(),current.mb());
            plan.add(new Supply(ItemStack.EMPTY,liquid,liquid.getHoverName().getString()," mB",current.mb(),BLUE));
        }
        if(current.energy()>0)plan.add(new Supply(ItemStack.EMPTY,null,"供电"," FE",current.energy(),GOLD));
    }
    private int received(int i){
        return i==0?menu.itemA():i==1?menu.itemB():plan.get(i).fluid()!=null?menu.mb():menu.energy();
    }
    private boolean emptyRun(){
        return menu.rounds()==0&&menu.itemA()==0&&menu.itemB()==0&&menu.mb()==0&&menu.energy()==0;
    }
    private Control control(int slot){
        boolean first=slot==0;
        if(menu.abandoning())return first?new Control(14,"确认作废",ALERT):new Control(15,"保留进度",MINT);
        return switch(menu.phase()){
            case 0->signing?(first?new Control(index,"确认开工",MINT):new Control(BACK,"返回",RIM))
                :(first?new Control(PLAN,"规划整单",RIM):new Control(CHOOSE,"签订合同",GOLD));
            case 4->first?null:new Control(11,"领取纪念章",GOLD);
            case 2->first?new Control(10,"继续",MINT):emptyRun()?new Control(12,"撤回空单",RIM):new Control(13,"申请作废",ALERT);
            default->first?null:new Control(10,"暂停收货",RIM);
        };
    }
    private String phase(){
        return switch(menu.phase()){
            case 1->menu.ticks()>Charter.PERIOD?"等待补交":"收货 · "+((Charter.PERIOD-menu.ticks()+19)/20)+" 秒";
            case 2->"手动暂停";
            case 3->"红石或区块暂停";
            case 4->"验收通过";
            default->signing?"确认签约":"选择合同";
        };
    }
    @Override protected void renderBg(GuiGraphics g,float dt,int x,int y){
        focus();hint.clear();
        mx=x-leftPos;my=y-topPos;
        int w=imageWidth,h=imageHeight,l=left(),r=w-8,phase=menu.phase();
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        framePanel(g,w,h);
        g.renderItem(board,8,6);text(g,"联运验收台",28,10,GOLD);
        int color=phase==1&&menu.ticks()>Charter.PERIOD?ALERT:phase==1||phase==4?MINT:phase==0?FAINT:GOLD;
        text(g,current.title()+"  /  "+current.rounds()+" 轮 · 每轮 30 秒",l,10,LIGHT);
        right(g,phase(),r,10,color);
        if(inside(r-78,5,78,19))tips("§e"+phase(),switch(phase){
            case 1->"按游戏刻计时，迟交可补，已收货物保留。";
            case 2->"收货和计时已同步暂停。";
            case 3->"检查红石信号和邻近区块是否加载。";
            case 4->"领奖需背包有空位。";
            default->"从左侧选择合同，指向图标可查整单用量。";
        });
        box(g,8,24,w-16,1,RIM);
        for(int i=0;i<badges.length;i++){
            Charter c=Charter.ALL.get(i);int y0=rowY(i),height=rowY(i+1)-y0-2,mid=y0+height/2,best=menu.best(i);
            boolean over=inside(7,y0,l-14,height);
            box(g,7,y0,l-14,height,i==index?0xff234f5d:over&&phase==0?RIM:PLATE);
            if(i==index)box(g,7,y0,2,height,GOLD);
            g.renderItem(badges[i],11,mid-8);
            text(g,c.title(),31,mid-4,i==index?LIGHT:FAINT);
            String mark=best<0?"—":l<96?Integer.toString(best):best+"/"+c.rounds();
            right(g,mark,l-12,mid-4,best<0?RIM:best==c.rounds()?GOLD:MINT);
            if(over)tips("§e"+badges[i].getHoverName().getString(),best<0?"本台还没有交付记录":"本台最佳准点  "+best+" / "+c.rounds(),
                "共 "+c.rounds()+" 轮，最快 "+(c.rounds()/2)+" 分钟",phase==0?"§7单击查看备料表":"§7本次合同结束后可换单");
        }
        boolean idle=phase==0;
        text(g,idle?"整单备料":"完成  "+menu.rounds()+" / "+current.rounds()+" 轮",l,31,LIGHT);
        right(g,idle?"最快 "+current.rounds()/2+" 分钟":"准点 "+menu.punctual()+" 轮",r,31,MINT);
        for(int i=0;i<current.rounds();i++){
            int start=l+(r-l+2)*i/current.rounds(),size=l+(r-l+2)*(i+1)/current.rounds()-start-2;
            box(g,start,44,size,4,i<menu.rounds()?MINT:RIM);
            if(i==menu.rounds()&&!idle)box(g,start,44,size*Math.min(Charter.PERIOD,menu.ticks())/Charter.PERIOD,4,menu.ticks()>Charter.PERIOD?ALERT:GOLD);
        }
        int qtyEnd=r-(w<376?72:93);
        text(g,"收货项目",l,54,FAINT);
        right(g,idle?(w<376?"每轮":"每轮   /   合计"):"已收 / 本轮",qtyEnd,54,FAINT);
        right(g,"准点均速",r,54,FAINT);
        for(int i=0;i<plan.size();i++)supply(g,i,l,r,qtyEnd,idle);
        String note=current.note();
        if(menu.abandoning())note="5 秒内确认才会作废。已交付的物资和本单进度将全部丢失，历史纪录保留。";
        else if(signing)note="开工后从六面自动收货，交付不可退。每轮只收当轮所需，满 30 秒结算。缺料可补交，红石信号暂停。";
        else if(phase==4)note="纪念章已备好。请在背包里留一格，领走后可摆在展厅。再次接单可刷新本台的准点纪录。";
        else if(phase==3)note="计时和收货已暂停。移除邻近红石信号，并确认本台周围两格已加载。";
        else if(phase==2)note="计时和收货已暂停。继续可保留进度。"+(emptyRun()?"空单可以直接撤回。":"若作废，已交物资不会退回。");
        else if(phase==1&&menu.ticks()>Charter.PERIOD)note="本轮已超时。补齐短缺的项目会立即进入下一轮或完成合同，准点数不增加。";
        lines(g,note,l,h-68,r-l,menu.abandoning()?ALERT:signing?GOLD:FAINT);
        for(int slot=0;slot<2;slot++){
            int bx=buttonX(slot),by=controlsY(),bw=buttonWidth();
            Control action=control(slot);
            if(action==null){
                text(g,idle?"指向图标看用量":phase==4?"可重复接单":"可迟交补足",bx,by+6,FAINT);continue;
            }
            boolean over=inside(bx,by,bw,19);
            if(over&&action.id()==PLAN)tips("§e整单备料和机器数量","按 J 也可以打开规划，查看需要的上游产能。","§7指向材料图标可查用量，单击材料行查来源。");
            int bs=action.col()==GOLD?3:action.col()==MINT?2:action.col()==ALERT?4:(over?1:0);
            dev.frontier.client.FrontierUi.button(g,bx,by,bw,19,over&&bs==0?1:bs);
            text(g,action.label(),bx+(bw-font.width(action.label()))/2,by+6,action.col()==GOLD?INK:LIGHT);
        }
        g.pose().popPose();
    }
    private void supply(GuiGraphics g,int i,int l,int r,int qtyEnd,boolean idle){
        Supply v=plan.get(i);int got=received(i),vol=v.volume(),y=supplyY(i),h=supplyY(i+1)-2-y;
        int mid=y+(h-2)/2,cap=r-l,rule=v.color(),total=vol*current.rounds();
        boolean over=inside(l,y,cap,h);
        boolean energy=v.icon().isEmpty()&&v.fluid()==null;
        String speed=energy?vol/Charter.PERIOD+" FE/t":2*vol+(v.fluid()!=null?" mB":"")+"/分";
        String quantity=idle?(imageWidth<376?String.valueOf(vol):vol+" / "+total):got+" / "+vol;
        box(g,l,y,cap,h,over?RIM:PLATE);
        if(!v.icon().isEmpty())g.renderItem(v.icon(),l+3,mid-8);
        else if(energy){
            box(g,l+10,mid-6,4,5,GOLD);box(g,l+7,mid-2,8,3,GOLD);box(g,l+8,mid+1,4,5,GOLD);
        }else{
            box(g,l+6,mid-1,10,6,BLUE);box(g,l+8,mid-4,6,4,BLUE);box(g,l+10,mid-7,2,4,BLUE);
            box(g,l+8,mid+1,2,2,LIGHT);
        }
        text(g,font.plainSubstrByWidth(v.name(),Math.max(8,qtyEnd-l-25-font.width(quantity))),l+22,mid-4,LIGHT);
        right(g,quantity,qtyEnd,mid-4,idle?LIGHT:got>=vol?MINT:GOLD);
        right(g,speed,r-4,mid-4,rule);
        if(!idle){
            box(g,l,y+h-2,cap,2,RIM);
            box(g,l,y+h-2,(int)((long)cap*Math.min(got,vol)/vol),2,rule);
        }
        if(over&&mx<l+60){
            tips("§e"+v.name(), "每轮  "+vol+v.unit()+"    整单  "+total+v.unit(),"§b准点均速  "+speed);
            if(!idle)tips("本轮还缺 "+Math.max(0,vol-got)+v.unit());
            if(!energy&&recipes!=null)tips("§7单击查看 JEI 来源");
            if(energy)tips("§7接入供电端子，功率还需覆盖上游设备。");
        }
    }
    @Override public void render(GuiGraphics g,int x,int y,float elapsed){
        super.render(g,x,y,elapsed);
        if(!hint.isEmpty())g.renderComponentTooltip(font,hint,x,y);
    }
    private void click(){minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK,1.0f));}
    @Override public boolean mouseClicked(double x,double y,int btn){
        if(btn!=0)return true;
        focus();mx=(int)x-leftPos;my=(int)y-topPos;
        if(menu.phase()==0)for(int i=0;i<badges.length;i++){
            if(inside(7,rowY(i),left()-14,rowY(i+1)-rowY(i)-2)){
                index=i;signing=false;focus();click();return true;
            }
        }
        for(int slot=0;slot<2;slot++){
            if(!inside(buttonX(slot),controlsY(),buttonWidth(),19))continue;
            Control c=control(slot);if(c==null)return true;
            click();
            if(c.id()==PLAN)minecraft.setScreen(new dev.frontier.industry.PlannerScreen(this,current));
            else if(c.id()==CHOOSE)signing=true;
            else if(c.id()==BACK)signing=false;
            else if(minecraft.gameMode!=null)minecraft.gameMode.handleInventoryButtonClick(menu.containerId,c.id());
            return true;
        }
        if(recipes!=null)for(int i=0;i<plan.size();i++){
            if(!inside(left(),supplyY(i),imageWidth-left()-8,supplyY(i+1)-supplyY(i)-2))continue;
            Supply v=plan.get(i);
            if(!v.icon().isEmpty())recipes.accept(v.icon().copy());
            else if(v.fluid()!=null)recipes.accept(v.fluid().copy());
            break;
        }
        return true;
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(!signing&&!menu.abandoning()&&dev.frontier.industry.IndustryClient.PLAN.matches(key,scan)){
            focus();
            minecraft.setScreen(new dev.frontier.industry.PlannerScreen(this,current));
            return true;
        }
        if(signing&&key==256){signing=false;return true;}
        if(menu.phase()==0&&(key==264||key==265)){
            signing=false;index=Math.floorMod(index+(key==264?1:-1),badges.length);focus();return true;
        }
        return super.keyPressed(key,scan,mods);
    }
}

