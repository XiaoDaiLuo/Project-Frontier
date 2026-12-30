package dev.frontier.industry;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/** Retain Minecraft's own actions, disabled states, safety dialogs and access to every built-in menu. */
public final class Landing extends TitleScreen {
    static final ResourceLocation DAWN=Industry.id("textures/gui/dawn.png");
    private static final String EDITION=net.neoforged.fml.ModList.get().getModContainerById("frontier")
        .map(c->c.getModInfo().getVersion().toString()).orElse("FRONTIER")
        +"   /   MC "+net.minecraft.SharedConstants.getCurrentVersion().getName()+"   /   NEOFORGE";
    private int x,y,span,step;
    private boolean original;
    public Landing(){super(false);}
    private Button nativeButton(String key){
        for(var child:children())if(child instanceof Button btn&&btn.getMessage().getContents() instanceof TranslatableContents t&&key.equals(t.getKey()))return btn;
        return null;
    }
    private DeckButton action(int x,int y,int w,int h,Component message,int style,Button.OnPress press){
        return addRenderableWidget(new DeckButton(x,y,w,h,message,style,press));
    }
    private void keep(Button b,int x,int y,int w,int h,int style){
        var replacement=action(x,y,w,h,b.getMessage(),style,ignored->b.onPress());
        replacement.active=b.active;replacement.setTooltip(b.getTooltip());
    }
    @Override protected void init(){
        super.init();
        Button single=nativeButton("menu.singleplayer"),multi=nativeButton("menu.multiplayer"),options=nativeButton("menu.options"),quit=nativeButton("menu.quit");
        original=single==null||multi==null||options==null||quit==null;
        if(original)return;
        clearWidgets();
        x=Math.max(17,Math.min(104,width*8/100));
        span=Mth.clamp(width*30/100,136,174);
        step=Mth.clamp((height-92)/6,22,30);
        y=Mth.clamp(height/2-15,77,height-4*step-25);
        keep(single,x,y,span,step-3,1);
        keep(multi,x,y+step,span,step-3,2);
        action(x,y+2*step,span/2-1,step-3,Component.literal("装配图解"),0,btn->minecraft.setScreen(new WorkshopScreen(this)));
        action(x+span/2+2,y+2*step,span-span/2-2,step-3,Component.literal("生产规划"),0,btn->minecraft.setScreen(new PlannerScreen(this)));
        int a=(span-6)/3;
        action(x,y+3*step,a,step-3,Component.literal("模组"),0,btn->minecraft.setScreen(new net.neoforged.neoforge.client.gui.ModListScreen(this)));
        action(x+a+3,y+3*step,a,step-3,Component.literal("选项"),0,btn->options.onPress());
        action(x+2*a+6,y+3*step,span-2*a-6,step-3,Component.literal("退出"),0,btn->quit.onPress());
        action(width-87,height-22,77,15,Component.literal("原版主菜单"),4,btn->minecraft.setScreen(new TitleScreen(false){}));
    }
    @Override public boolean mouseClicked(double mx,double my,int button){
        if(original)return super.mouseClicked(mx,my,button);
        for(var child:children()){
            if(child.mouseClicked(mx,my,button)){
                setFocused(child);if(button==0)setDragging(true);return true;
            }
        }
        return false;
    }
    static void backdrop(GuiGraphics g,int w,int h){
        float scale=Math.max(w/1672f,h/941f);
        int dw=(int)Math.ceil(1672*scale),dh=(int)Math.ceil(941*scale);
        g.blit(DAWN,(w-dw)/2,(h-dh)/2,dw,dh,0f,0f,1672,941,1672,941);
    }
    @Override public void render(GuiGraphics g,int mx,int my,float partial){
        if(original){super.render(g,mx,my,partial);return;}
        backdrop(g,width,height);
        int until=x+span+Math.min(width/4,130);
        for(int i=0;i<48;i++){
            float strength=1-i/48f;
            int alpha=(int)(150*strength);
            g.fill(i*until/48,0,(i+1)*until/48,height,(alpha<<24)|0x041923);
        }
        g.fillGradient(0,height-49,width,height,0,0x99112027);
        int y0=y-63;
        g.fill(x,y0,x+17,y0+2,0xffffae61);
        g.fill(x+3,y0+4,x+14,y0+6,0xffffae61);
        g.fill(x+6,y0+8,x+11,y0+10,0xffffae61);
        String brand="PROJECT  FRONTIER";
        int sign=x+23;
        for(int i=0;i<brand.length();i++){
            String letter=brand.substring(i,i+1);
            g.drawString(font,letter,sign+(span-23-font.width(brand))*i/(brand.length()-1),y0+1,0xfffcce91,false);
            sign+=font.width(letter);
        }
        g.pose().pushPose();
        g.pose().translate(x-1,y0+17,0);
        float scale=Math.min(3.8f,(span-2)/(float)Math.max(1,font.width("拓境工业")));
        g.pose().scale(scale,scale,1);
        g.drawString(font,"拓境工业",0,0,0xfff3f4dd,false);
        g.pose().popPose();
        for(var r:renderables)r.render(g,mx,my,partial);
        g.drawString(font,EDITION,x,height-18,0xffc8dbdc,false);
    }
    private static final class DeckButton extends Button {
        final int style;
        DeckButton(int x,int y,int w,int h,Component label,int style,Button.OnPress press){
            super(x,y,w,h,label,press,DEFAULT_NARRATION);this.style=style;
        }
        @Override public void renderWidget(GuiGraphics g,int mx,int my,float partial){
            var font=Minecraft.getInstance().font;
            boolean focus=active&&isHoveredOrFocused();
            int x=getX(),y=getY(),end=x+width,mid=y+height/2;
            boolean first=style==1;
            int fg=!active?0xff7d959d:first?0xff162933:0xffeff6ed;
            if(style!=4||focus){
                int btnKind=first?(focus?3:3):(style==2?(focus?2:0):(focus?1:0));
                dev.frontier.client.FrontierUi.button(g,x,y,width,height,btnKind);
                if(first&&focus)g.fill(x+2,y+2,end-2,y+3,0xffffea9f);
            }
            if(style==0||style==4){
                g.drawString(font,getMessage(),x+(width-font.width(getMessage()))/2,mid-4,fg,false);
            }else{
                int left=x+11;
                if(style==1){
                    g.fill(left,mid-4,left+2,mid+5,fg);
                    g.fill(left+3,mid-3,left+5,mid+4,fg);
                    g.fill(left+6,mid-1,left+8,mid+2,fg);
                }else if(style==2){
                    g.fill(left,mid-4,left+3,mid-1,fg);
                    g.fill(left+5,mid-4,left+8,mid-1,fg);
                    g.fill(left-1,mid,left+4,mid+4,fg);
                    g.fill(left+5,mid,left+10,mid+4,fg);
                }else{
                    for(int i=0;i<3;i++)g.fill(left+4*i,mid-4+i*2,left+2+4*i,mid+4,0xff7ce1bf);
                }
                g.drawString(font,getMessage(),x+30,mid-4,fg,false);
                int exit=end-(focus?9:12);
                for(int j=-3;j<=3;j++)g.fill(exit-Math.abs(j),mid+j,exit-Math.abs(j)+2,mid+j+1,fg);
            }
        }
    }
}
