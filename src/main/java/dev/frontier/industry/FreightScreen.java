package dev.frontier.industry;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.Slot;
import org.jetbrains.annotations.Nullable;
import static dev.frontier.industry.FreightInventory.*;

/** Bind the atlas and geometry documented in tools/art111/freight_ui.md. */
final class FreightScreen extends AbstractContainerScreen<FreightMenu> {
    private static final ResourceLocation PANEL=Industry.id("textures/gui/freight_container.png");
    private static final int TABS=4;
    private int awaiting=-1;
    FreightScreen(FreightMenu menu,Inventory player,Component title){
        super(menu,player,title);
        imageWidth=176;imageHeight=234;
    }
    private int group(){return menu.page()/TABS*TABS;}
    private int tabs(){return Math.min(TABS,menu.pages()-group());}
    private int tabLeft(int index){return 25+16*(TABS-tabs())+32*index;}
    private int button(double x,double y){
        double u=x-leftPos,v=y-topPos;
        if(v<17||v>=29)return -1;
        if(u>=7&&u<23)return 0;
        if(u>=153&&u<169)return 5;
        for(int i=0;i<tabs();i++)if(u>=tabLeft(i)&&u<tabLeft(i)+30)return 1+i;
        return -1;
    }
    private int target(int button){
        return switch(button){
            case 0->hasShiftDown()?0:menu.page()-1;
            case 5->hasShiftDown()?menu.pages()-1:menu.page()+1;
            default->group()+button-1;
        };
    }
    private boolean waiting(){
        if(menu.page()==awaiting)awaiting=-1;
        return awaiting>=0;
    }
    private void turn(int page){
        if(page<0||page>=menu.pages()||page==menu.page()||waiting()||!menu.getCarried().isEmpty())return;
        awaiting=page;
        minecraft.gameMode.handleInventoryButtonClick(menu.containerId,page);
    }
    @Override public boolean mouseClicked(double x,double y,int key){
        int button=button(x,y);
        if(button>=0&&key==0){turn(target(button));return true;}
        return waiting()||super.mouseClicked(x,y,key);
    }
    @Override protected void slotClicked(@Nullable Slot slot,int id,int key,ClickType kind){
        if(!waiting())super.slotClicked(slot,id,key,kind);
    }
    @Override public boolean mouseScrolled(double x,double y,double horiz,double vertical){
        if(vertical!=0&&x>=leftPos&&x<leftPos+imageWidth&&y>=topPos+3&&y<topPos+30){
            turn(menu.page()+(vertical>0?-1:1));return true;
        }
        return super.mouseScrolled(x,y,horiz,vertical);
    }
    @Override protected void renderBg(GuiGraphics g,float delta,int x,int y){
        int left=leftPos,top=topPos;
        g.blit(PANEL,left,top,0,0,imageWidth,imageHeight,256,256);
        int hover=button(x,y);
        for(int b=0;b<=5;b++){
            int n=target(b);
            if(b==0||b==5){
                int v=n<0||n>=menu.pages()||n==menu.page()?28:b==hover?14:0;
                g.blit(PANEL,left+(b==0?7:153),top+17,b==0?180:198,v,16,12,256,256);
            }else if(b<=tabs()){
                int v=n==menu.page()?72:hover==b?58:44;
                g.blit(PANEL,left+tabLeft(b-1),top+17,180,v,30,12,256,256);
            }
        }
        int used=menu.used();
        g.blit(PANEL,left+124,top+147,180,90,44,4,256,256);
        if(used>0)g.blit(PANEL,left+124,top+147,180,used*100>=85*menu.capacity()?102:96,Math.max(1,44*used/menu.capacity()),4,256,256);
    }
    @Override protected void renderLabels(GuiGraphics g,int x,int y){
        String pages=(menu.page()+1)+"/"+menu.pages()+" · "+menu.capacity();
        g.drawString(font,font.substrByWidth(title,153-font.width(pages)).getString(),11,6,0xffeaf2f5,false);
        g.drawString(font,pages,168-font.width(pages),6,0xff49d6ba,false);
        g.drawString(font,playerInventoryTitle,8,145,0xff9bb0be,false);
        for(int i=0;i<tabs();i++){
            String text=Integer.toString(group()+i+1);
            int ink=menu.page()==group()+i?0xff9efae8:button(x,y)==i+1?0xffffffff:0xffb8c9d4;
            g.drawString(font,text,tabLeft(i)+15-font.width(text)/2,19,ink,false);
        }
    }
    @Override public void render(GuiGraphics g,int x,int y,float delta){
        super.render(g,x,y,delta);
        renderTooltip(g,x,y);
        int b=button(x,y);
        if(b>=1&&b<=tabs()){
            int number=group()+b;
            g.renderTooltip(font,Component.translatable("tip.frontier.freight_page",number,(number-1)*PAGE+1,number*PAGE),x,y);
        }else if((b==0||b==5)&&menu.pages()>TABS)
            g.renderTooltip(font,Component.translatable(b==0?"tip.frontier.freight_first":"tip.frontier.freight_last"),x,y);
        else if(isHovering(124,147,44,4,x,y))
            g.renderTooltip(font,Component.translatable("tip.frontier.freight_used",menu.used(),menu.capacity()),x,y);
    }
}
