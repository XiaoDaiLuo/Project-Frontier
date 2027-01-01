package dev.frontier.client;

import net.minecraft.client.gui.GuiGraphics;

/** Row-based inventory scroll bar. Input and drawing use the same panel-local coordinates. */
public final class InventoryScroll {
    public static final int WIDTH=8;
    private final int x,y,height,visible;
    private int first,max;
    private double grab=Double.NaN,wheel;

    public InventoryScroll(int x,int y,int height,int visible){
        if(height<2||visible<1)throw new IllegalArgumentException("Invalid scroll range");
        this.x=x;this.y=y;this.height=height;this.visible=visible;
    }
    public int first(){return first;}
    public void rows(int total){
        int limit=Math.max(0,total-visible);
        if(max!=limit){
            max=limit;first=Math.min(first,max);
            // A stock update can change the size of the handle under the cursor.
            if(dragging())grab=Math.min(grab,size()-1);
        }
    }
    public void reset(int row){
        first=Math.clamp(row,0,max);
        wheel=0;release();
    }
    public boolean contains(double mx,double my){
        return mx>=x&&mx<x+WIDTH&&my>=y&&my<y+height;
    }
    public boolean dragging(){return !Double.isNaN(grab);}
    public void wheel(double amount){
        if(dragging()||!Double.isFinite(amount))return;
        if(wheel*amount<0)wheel=0;
        wheel+=amount;
        int delta=(int)wheel;
        wheel-=delta;
        first=Math.clamp((long)first-delta,0,max);
    }
    private int size(){return max==0?height:Math.min(height-1,Math.max(12,height*visible/(visible+max)));}
    private int top(){return y+(max==0?0:Math.round((height-size())*first/(float)max));}
    public boolean press(double mx,double my){
        if(!contains(mx,my))return false;
        wheel=0;
        double offset=my-top();
        if(offset>=0&&offset<size()){
            // Retain the unrounded origin even when there are more rows than track pixels.
            grab=my-y-(max==0?0:(height-size())*(double)first/max);
        }else{
            grab=size()/2.0;
            drag(my);
        }
        return true;
    }
    public void drag(double my){
        if(dragging()&&max>0)first=Math.clamp(Math.round((my-y-grab)*max/(height-size())),0,max);
    }
    public void release(){grab=Double.NaN;}

    public void draw(GuiGraphics g,int mx,int my){
        g.fill(x,y,x+WIDTH,y+height,0xff0a1721);
        if(max==0)return;
        boolean bright=dragging()||contains(mx,my);
        int top=top(),bottom=top+size(),mid=(top+bottom)/2;
        g.fill(x,top,x+WIDTH,bottom,bright?0xff70e7bf:0xff529793);
        g.fill(x+1,top+1,x+WIDTH-1,bottom-1,bright?0xff347974:0xff31585e);
        for(int k=-2;k<=2;k+=2)g.fill(x+2,mid+k,x+WIDTH-2,mid+k+1,0xffb6f1de);
    }
}
