package dev.frontier.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.network.chat.Component;

/** Native widgets with the same beveled steel, enamel and inset surfaces as FrontierUi. */
public final class FrontierWidgets {
    public static final int NORMAL=0, BRIGHT=1, PRIMARY=2, ACCENT=3, DANGER=4, SELECTED=5;
    private static final int WHITE=0xffecf7fa, MUTED=0xff93adbb, MINT=0xff7aebcb;

    private FrontierWidgets(){}

    public static Action button(int x,int y,int w,int h,Component label,Button.OnPress press){
        return new Action(x,y,w,h,label,press);
    }
    public static EditBox field(Font font,int x,int y,int w,int h,Component label){
        return new Field(font,x,y,w,h,label);
    }

    public static final class Action extends Button {
        private int style;
        private Action(int x,int y,int w,int h,Component label,OnPress press){
            super(x,y,w,h,label,press,DEFAULT_NARRATION);
        }
        /** SELECTED is for a current tab, even when it cannot be pressed again. */
        public Action style(int style){
            this.style=Math.clamp(style,NORMAL,SELECTED);
            return this;
        }
        @Override protected void renderWidget(GuiGraphics g,int mouseX,int mouseY,float delta){
            var mc=Minecraft.getInstance();
            int x=getX(),y=getY(),w=getWidth(),h=getHeight();
            boolean selected=style==SELECTED,disabled=!active&&!selected;
            boolean focus=active&&isFocused()&&mc.getLastInputType().isKeyboard();
            boolean hot=active&&isHovered();
            int face=selected?PRIMARY:disabled?NORMAL:hot&&style==NORMAL?BRIGHT:style;
            FrontierUi.button(g,x,y,w,h,face);
            if(disabled)g.fill(x+1,y+1,x+w-1,y+h-1,0x80121e27);
            if(selected)g.fill(x+3,y+h-3,x+w-3,y+h-2,MINT);
            if(focus||hot)g.renderOutline(x,y,w,h,focus?WHITE:face==DANGER?0xffffa196:face==ACCENT?0xffffdf9b:MINT);
            int ink=disabled?MUTED:switch(face){
                case PRIMARY->0xffd2fff0;
                case ACCENT->0xff271809;
                case DANGER->0xffffebe5;
                default->WHITE;
            };
            if(packedFGColor!=UNSET_FG_COLOR)ink=packedFGColor|0xff000000;
            int textWidth=mc.font.width(getMessage());
            if(textWidth>w-4)renderScrollingString(g,mc.font,2,ink);
            else g.drawString(mc.font,getMessage(),x+(w-textWidth)/2,y+(h-8)/2,ink,false);
        }
    }

    private static final class Field extends EditBox {
        private static final int PAD=4;
        Field(Font font,int x,int y,int w,int h,Component label){
            super(font,x,y,w,h,label);
            setBordered(false);
            // EditBox subtracts the font's one-pixel shadow advance when drawing an insertion caret.
            setTextColor(WHITE);
            setTextColorUneditable(MUTED);
        }
        @Override public void setHint(Component hint){
            super.setHint(hint==null?null:hint.copy().withColor(MUTED&0xffffff));
        }
        @Override public int getInnerWidth(){return Math.max(1,getWidth()-2*PAD);}
        @Override public void onClick(double x,double y){super.onClick(x-PAD,y);}
        @Override public void renderWidget(GuiGraphics g,int mouseX,int mouseY,float delta){
            if(!isVisible())return;
            int x=getX(),y=getY(),w=getWidth(),h=getHeight();
            FrontierUi.well(g,x,y,w,h);
            if(isFocused()||isHovered())g.renderOutline(x,y,w,h,isFocused()?MINT:0xff7396aa);
            // The text, scrolling, selection and blinking caret stay together in vanilla's renderer.
            // Keep the outer widget bounds unchanged for layout, narration and mouse hit testing.
            int top=(h-8)/2;
            g.enableScissor(x+2,y+1,x+w-2,y+h-1);
            g.pose().pushPose();
            g.pose().translate(PAD,top,0);
            super.renderWidget(g,mouseX-PAD,mouseY-top,delta);
            g.pose().popPose();
            g.disableScissor();
        }
    }
}
