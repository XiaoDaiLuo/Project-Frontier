package dev.frontier.industry;

import dev.frontier.client.InventoryScroll;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import org.jetbrains.annotations.Nullable;
import static dev.frontier.industry.FreightMenu.*;

/** One independent six-row window per viewer, with at most one server scroll in flight. */
final class FreightScreen extends AbstractContainerScreen<FreightMenu> {
    private static final ResourceLocation PANEL=Industry.id("textures/gui/freight_container.png");
    private final InventoryScroll scroll=new InventoryScroll(173,32,18*VISIBLE,VISIBLE);
    private int awaiting=-1,captured,pressed;
    FreightScreen(FreightMenu menu,Inventory player,Component title){
        super(menu,player,title);
        imageWidth=188;imageHeight=234;
    }
    @Override protected void init(){
        super.init();
        captured=pressed=0;
        scroll.release();
        scroll.rows(menu.rows());
        if(awaiting<0)scroll.reset(menu.first());
    }
    private boolean waiting(){return awaiting>=0||menu.first()!=scroll.first();}
    private boolean blocked(){return waiting()||scroll.dragging()||captured!=0;}
    private void request(){
        if(awaiting>=0||minecraft.player==null||minecraft.player.containerMenu!=menu
                ||minecraft.gameMode==null||minecraft.player.isSpectator())return;
        int target=scroll.first();
        if(target==menu.first())return;
        hoveredSlot=null;
        awaiting=target;
        minecraft.gameMode.handleInventoryButtonClick(menu.containerId,target);
    }
    private boolean canScroll(){
        return pressed==0&&!isQuickCrafting&&minecraft.player!=null&&!minecraft.player.isSpectator();
    }
    @Override public boolean mouseClicked(double x,double y,int key){
        captured&=~(1<<key);
        if(scroll.contains(x-leftPos,y-topPos)){
            if(key==0&&canScroll()){scroll.press(x-leftPos,y-topPos);request();}
            captured|=1<<key;
            return true;
        }
        if(blocked()){captured|=1<<key;return true;}
        pressed|=1<<key;
        return super.mouseClicked(x,y,key);
    }
    @Override public boolean mouseDragged(double x,double y,int key,double dx,double dy){
        if(key==0&&scroll.dragging()){scroll.drag(y-topPos);request();return true;}
        return (captured&(1<<key))!=0||blocked()||super.mouseDragged(x,y,key,dx,dy);
    }
    @Override public boolean mouseReleased(double x,double y,int key){
        pressed&=~(1<<key);
        if(key==0)scroll.release();
        if((captured&(1<<key))!=0){captured&=~(1<<key);return true;}
        return blocked()||super.mouseReleased(x,y,key);
    }
    @Override protected boolean isHovering(int x,int y,int width,int height,double mx,double my){
        return !blocked()&&super.isHovering(x,y,width,height,mx,my);
    }
    @Override protected void slotClicked(@Nullable Slot slot,int id,int key,ClickType kind){
        if(blocked())return;
        int index=slot==null?id:slot.index;
        if(index>=0&&index<COLUMNS*VISIBLE&&kind!=ClickType.QUICK_CRAFT)
            minecraft.gameMode.handleInventoryButtonClick(menu.containerId,menu.checkButton());
        super.slotClicked(slot,id,key,kind);
    }
    @Override public boolean mouseScrolled(double x,double y,double horiz,double vertical){
        if(vertical!=0&&x>=leftPos+7&&x<leftPos+181&&y>=topPos+16&&y<topPos+140){
            if(canScroll()){scroll.wheel(vertical);request();}
            return true;
        }
        return super.mouseScrolled(x,y,horiz,vertical);
    }
    @Override protected void renderBg(GuiGraphics g,float delta,int x,int y){
        int left=leftPos,top=topPos;
        // Extend the blank right gutter without stretching the slots or painting over JEI.
        g.blit(PANEL,left,top,0,0,169,imageHeight,256,256);
        g.blit(PANEL,left+169,top,12,imageHeight,169,0,1,imageHeight,256,256);
        g.blit(PANEL,left+181,top,169,0,7,imageHeight,256,256);
        int used=menu.used();
        g.blit(PANEL,left+124,top+147,180,90,44,4,256,256);
        if(used>0)g.blit(PANEL,left+124,top+147,180,used*100>=85*menu.capacity()?102:96,
                Math.max(1,44*used/menu.capacity()),4,256,256);
    }
    @Override protected void renderLabels(GuiGraphics g,int x,int y){
        String used=menu.used()+" / "+menu.capacity();
        g.drawString(font,font.substrByWidth(title,163-font.width(used)).getString(),11,6,0xffeaf2f5,false);
        g.drawString(font,used,180-font.width(used),6,0xff49d6ba,false);
        g.drawString(font,playerInventoryTitle,8,145,0xff9bb0be,false);
        int start=menu.first()*COLUMNS;
        var range=Component.translatable("tip.frontier.freight_range",start+1,start+COLUMNS*VISIBLE);
        var hint=Component.translatable("tip.frontier.freight_scroll");
        g.drawString(font,range,8,20,0xffb8c9d4,false);
        if(waiting())g.drawString(font,"…",173,20,0xffffc673,false);
        else if(font.width(hint)+font.width(range)<168)
            g.drawString(font,hint,181-font.width(hint),20,0xff9bb0be,false);
        scroll.draw(g,x-leftPos,y-topPos);
    }
    @Override public void render(GuiGraphics g,int x,int y,float delta){
        scroll.rows(menu.rows());
        // Only release the click guard when the new slots will actually be drawn.
        // During a drag skip intermediate targets and request the latest row.
        if(menu.first()==awaiting){awaiting=-1;request();}
        super.render(g,x,y,delta);
        renderTooltip(g,x,y);
        if(isHovering(124,147,44,4,x,y))
            g.renderTooltip(font,Component.translatable("tip.frontier.freight_used",menu.used(),menu.capacity()),x,y);
    }
}
