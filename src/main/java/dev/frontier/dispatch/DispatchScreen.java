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
            case 2->first?new Control(10,"继续",MINT):emptyRun()?new Control(12,"撤销合同",RIM):new Control(13,"作废合同",ALERT);
            default->first?null:new Control(10,"暂停收货",RIM);
        };
    }
    private String phase(){
        return switch(menu.phase()){
            case 1->menu.ticks()>Charter.PERIOD?"等你补货":"收货 · "+((Charter.PERIOD-menu.ticks()+19)/20)+" 秒";
            case 2->"手动暂停";
            case 3->menu.waitingChunks()?"周边未加载":"红石暂停";
            case 4->"验收通过";
            default->signing?"确认签约":"选择合同";
        };
    }
    private String shortage(){
        StringBuilder missing=new StringBuilder();
        for(int i=0;i<plan.size();i++){
            Supply entry=plan.get(i);
            int n=entry.volume()-received(i);
            if(n<=0)continue;
            if(!missing.isEmpty())missing.append("、");
            missing.append(entry.name()).append(" ").append(n).append(entry.unit());
        }
        if(missing.isEmpty())return "本轮已收齐，等待结算";
        return (menu.ticks()>Charter.PERIOD?"本轮超时，可继续补货。":"")+"还缺 "+missing;
    }
    @Override protected void renderBg(GuiGraphics g,float dt,int x,int y){
        focus();hint.clear();
        mx=x-leftPos;my=y-topPos;
        int w=imageWidth,h=imageHeight,l=left(),r=w-8,phase=menu.phase();
        g.pose().pushPose();g.pose().translate(leftPos,topPos,0);
        framePanel(g,w,h);
        g.renderItem(board,8,6);text(g,"联运验收台",28,10,GOLD);
        int color=phase==1&&menu.ticks()>Charter.PERIOD?ALERT:phase==1||phase==4?MINT:phase==0?FAINT:GOLD;
        String status=phase(),headline=current.title()+"  /  "+current.rounds()+" 轮 · 每轮 30 秒";
        int labelWidth=r-l-font.width(status)-8;
        if(font.width(headline)>labelWidth)headline=current.title()+" · 每轮 30 秒";
        text(g,font.plainSubstrByWidth(headline,labelWidth),l,10,LIGHT);
        right(g,status,r,10,color);
        if(inside(r-78,5,78,19))tips("§e"+status,switch(phase){
            case 1->"按游戏时间计时，超时可以继续补货，已收的货不退。";
            case 2->"收货和计时都已暂停。";
            case 3->menu.waitingChunks()?"请加载验收台周围两格涉及的区块":"移除附近红石信号即可恢复";
            case 4->"领奖前背包要有空位。";
            default->"在左边选合同，鼠标指向图标可看整份合同要多少货。";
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
            if(over)tips("§e"+badges[i].getHoverName().getString(),best<0?"这台还没有交过货":"本台最好准点轮数  "+best+" / "+c.rounds(),
                "共 "+c.rounds()+" 轮，最快 "+(c.rounds()/2)+" 分钟",phase==0?"§7单击查看要备多少货":"§7本合同结束后才能换");
        }
        boolean idle=phase==0;
        text(g,idle?"整单用量":"完成  "+menu.rounds()+" / "+current.rounds()+" 轮",l,31,LIGHT);
        right(g,idle?"最快 "+current.rounds()/2+" 分钟":"准点 "+menu.punctual()+" 轮",r,31,MINT);
        for(int i=0;i<current.rounds();i++){
            int start=l+(r-l+2)*i/current.rounds(),size=l+(r-l+2)*(i+1)/current.rounds()-start-2;
            box(g,start,44,size,4,i<menu.rounds()?MINT:RIM);
            if(i==menu.rounds()&&!idle)box(g,start,44,size*Math.min(Charter.PERIOD,menu.ticks())/Charter.PERIOD,4,menu.ticks()>Charter.PERIOD?ALERT:GOLD);
        }
        int qtyEnd=r-(w<376?72:93);
        text(g,"收货项目",l,54,FAINT);
        right(g,idle?(w<376?"每轮":"每轮   /   合计"):"已收 / 本轮",qtyEnd,54,FAINT);
        right(g,"按时所需速度",r,54,FAINT);
        for(int i=0;i<plan.size();i++)supply(g,i,l,r,qtyEnd,idle);
        String note=current.note();
        if(menu.abandoning())note="5 秒内确认作废。已交的货和本次进度全部丢失，历史纪录保留。";
        else if(signing)note="开工后六面自动收货，只收本轮所需，交出不退。超时可补货，红石可暂停。";
        else if(phase==4)note="背包留一个空位，领取纪念章。";
        else if(phase==3)note=menu.waitingChunks()?"周围两格内有区块未加载，计时和收货已暂停。":"移除附近的红石信号即可继续收货。";
        else if(phase==2)note=emptyRun()?"尚未交货，可以撤销合同。":"进度已保留。作废合同后，已交的货不退。";
        else if(phase==1)note=shortage();
        lines(g,note,l,h-68,r-l,menu.abandoning()?ALERT:signing?GOLD:FAINT);
        for(int slot=0;slot<2;slot++){
            int bx=buttonX(slot),by=controlsY(),bw=buttonWidth();
            Control action=control(slot);
            if(action==null){
                continue;
            }
            boolean over=inside(bx,by,bw,19);
            if(over&&action.id()==PLAN)tips("§e整单用量和机器数量","§7指向材料图标查用量，单击材料行查来源。");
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
            tips("§e"+v.name(), "每轮  "+vol+v.unit()+"    整单  "+total+v.unit(),"§b按时所需速度  "+speed);
            if(!idle)tips("本轮还缺 "+Math.max(0,vol-got)+v.unit());
            if(!energy&&recipes!=null)tips("§7单击在 JEI 里看做法");
            if(energy)tips("§7请接供电端子，生产机器另需供电。");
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

