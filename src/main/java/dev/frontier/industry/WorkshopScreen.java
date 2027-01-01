package dev.frontier.industry;

import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.*;
import java.util.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.item.*;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;

/** Illustrations use the same baked block states as the world, on both the title and in-game menus. */
public final class WorkshopScreen extends Screen {
    private static final int DEEP=0xff091a23,INK=0xff112b36,PLATE=0xff1e3b45,LINE=0xff2a505a,
        SELECT=0xff286064,GOLD=0xffffb666,MINT=0xff72e5c1,SUB=0xffa8c9cf,BRIGHT=0xfffff7e8;
    private final Screen back;
    private final List<Lesson> guides=Lesson.catalog();
    private final Map<Integer,Lesson> views=new HashMap<>();
    private final LinkedHashMap<String,Integer> legend=new LinkedHashMap<>();
    private final Map<String,ItemStack> symbols=new HashMap<>();
    private final Map<String,String> labels=new HashMap<>();
    private int x,y,w,h,vx,vy,vw,vh,foot,legendX;
    private float yaw=-33f,pitch=27f;
    private static int page,step;
    private boolean moving,sliding;
    private float panX,panY,zoom=1;
    private String hovered;
    private boolean indexOpen;
    private int cursor;
    private Component detail;
    private String hint="";
    private long stepStart;
    static void selected(int selectedPage,int selectedStep){page=selectedPage;step=selectedStep;}
    private void project(){
        hint=FieldPlan.toggle(lesson(),page,step);
        if(hint.isEmpty())onClose();
    }
    private final List<ItemStack> covers=guides.stream().map(g->Industry.item(g.icon).getDefaultInstance()).toList();
    public WorkshopScreen(Screen parent){super(Component.literal("装配图解"));back=parent;}
    private Lesson lesson(){return views.computeIfAbsent(page,n->FieldPlan.forBook(guides.get(n),n));}
    @Override protected void init(){
        w=Math.min(660,width-10);h=Math.min(412,height-10);
        x=(width-w)/2;y=(height-h)/2;foot=y+h-77;
        vx=x+7;vy=y+31;vw=w-Mth.clamp(w/3,101,147)-12;vh=foot-vy-5;
        legendX=vx+vw+6;
        update();
    }
    private void update(){
        hint="";
        step=Mth.clamp(step,0,lesson().steps.size()-1);legend.clear();symbols.clear();labels.clear();
        stepStart=net.minecraft.Util.getMillis();
        if(cue()!=GuideLayout.Cue.NONE)resetView();
        int rows=font.split(Component.literal(lesson().instructions(step)),w-21).size();
        foot=y+h-Math.max(77,47+rows*10);
        vh=foot-vy-5;
        restrainPan();
        for(var block:lesson().blocks)if(block.step()==step){
            String id=block.key();
            if(id.equals("pylon_column"))continue;
            legend.merge(id,1,Integer::sum);
            String label=block.label();
            labels.put(id,label);
            var item=switch(id){
                case "water"->Items.WATER_BUCKET;case "lava"->Items.LAVA_BUCKET;
                default->block.state().getBlock().asItem();
            };
            symbols.put(id,new ItemStack(item));
        }
        if(cue().hands()){
            symbols.put("main",Industry.item("router").getDefaultInstance());
            symbols.put("off",Industry.item("belt").getDefaultInstance());
        }
    }
    private GuideLayout.Cue cue(){return lesson().steps.get(step).cue();}
    private void go(int n){page=Math.floorMod(n,guides.size());step=0;resetView();update();}
    private void change(int n){
        if(n>=lesson().steps.size()){go(page+1);return;}
        if(n<0){go(page-1);n=lesson().steps.size()-1;}
        step=n;update();
    }
    private static boolean hit(double mx,double my,int left,int top,int length,int height){
        return mx>=left&&mx<left+length&&my>=top&&my<top+height;
    }
    private void text(GuiGraphics g,String msg,int left,int top,int color){g.drawString(font,msg,left,top,color,false);}
    private void area(GuiGraphics g,int left,int top,int length,int height,int color){g.fill(left,top,left+length,top+height,color);}
    private void center(GuiGraphics g,String msg,int mid,int top,int color){text(g,msg,mid-font.width(msg)/2,top,color);}
    private void key(GuiGraphics g,int mx,int my,int left,int top,int length,String msg,boolean accent){
        boolean hover=hit(mx,my,left,top,length,17);
        dev.frontier.client.FrontierUi.button(g,left,top,length,17,hover?1:(accent?2:0));
        center(g,msg,left+length/2,top+4,accent?MINT:BRIGHT);
    }
    private boolean overhead(){return pitch==90f&&yaw==0f;}
    private void angle(){
        if(overhead())resetView();else{pitch=90;yaw=0;panX=panY=0;zoom=1f;}
    }
    private int column(){return (w-20)/2;}
    private int rowHeight(){return Math.min(39,(h-64)/((guides.size()+1)/2));}
    private int menuItem(double u,double v){
        for(int i=0;i<guides.size();i++){
            if(hit(u,v,x+8+i%2*(column()+4),y+33+i/2*rowHeight(),column(),rowHeight()-3))return i;
        }
        return -1;
    }
    private void index(GuiGraphics g,int mx,int my){
        key(g,mx,my,x+8,y+5,50,"返回",true);
        center(g,"装配图解  /  选一节",x+w/2,y+10,BRIGHT);
        int hover=menuItem(mx,my);
        for(int i=0;i<guides.size();i++){
            Lesson entry=guides.get(i);
            int a=x+8+i%2*(column()+4),b=y+33+i/2*rowHeight(),bar=rowHeight()-3;
            int mid=b+bar/2;
            int active=hover>=0?hover:cursor;
            area(g,a,b,column(),bar,i==active?SELECT:i==page?PLATE:INK);
            if(i==page)area(g,a,b,2,bar,GOLD);
            text(g,(i<9?"0":"")+(i+1),a+7,mid-4,i==page?GOLD:SUB);
            if(bar>=16)g.renderItem(covers.get(i),a+25,mid-8);
            else {
                g.pose().pushPose();g.pose().translate(a+27,mid-6,0);
                g.pose().scale(.75f,.75f,1);g.renderItem(covers.get(i),0,0);g.pose().popPose();
            }
            text(g,entry.name,a+46,mid-4,BRIGHT);
            if(column()>166){
                String n=entry.steps.size()+" 步";
                text(g,n,a+column()-font.width(n)-9,mid-4,i==active?MINT:SUB);
            }
        }
        center(g,"方向键选择   ·   回车打开   ·   Tab 返回",x+w/2,y+h-20,SUB);
    }
    private void toggleIndex(){indexOpen=!indexOpen;cursor=page;moving=false;}
    private void moveRow(int delta){
        int col=cursor%2,rows=(guides.size()+1-col)/2;
        cursor=2*Math.floorMod(cursor/2+delta,rows)+col;
    }
    private int stepAt(double mx,double my){
        for(int i=0;i<lesson().steps.size();i++)
            if(hit(mx,my,x+w-9-(lesson().steps.size()-i)*13,foot+3,12,15))return i;
        return -1;
    }
    private static String delta(int value){return value>0?"+"+value:Integer.toString(value);}
    private String position(BlockPos target){
        var p=target.subtract(lesson().blocks.getFirst().anchor());
        return "  Δ "+delta(p.getX())+" "+delta(p.getY())+" "+delta(p.getZ());
    }
    private void routeMap(GuiGraphics g,float fit,float zeroX,float zeroZ,int mx,int my){
        Component pick=null;
        int highest=Integer.MIN_VALUE;
        boolean ports=false, onMap=hit(mx,my,vx,vy,vw,vh);
        g.pose().pushPose();
        g.pose().translate(0,0,450);
        for(var part:lesson().blocks){
            if(part.step()>step)continue;
            float cx=zeroX+(part.x()+.5f)*fit,cy=zeroZ+(part.z()+.5f)*fit;
            int px=Math.round(cx),py=Math.round(cy);
            var bounds=part.hull();
            boolean over=onMap&&mx>=zeroX+fit*bounds.minX&&mx<zeroX+fit*bounds.maxX
                &&my>=zeroZ+fit*bounds.minZ&&my<zeroZ+fit*bounds.maxZ;
            String label=part.label();
            var target=part.anchor();
            if(part.large()){
                ports=true;
                int l=Math.round(zeroX+(float)bounds.minX*fit),r=Math.round(zeroX+(float)bounds.maxX*fit);
                int t=Math.round(zeroZ+(float)bounds.minZ*fit),b=Math.round(zeroZ+(float)bounds.maxZ*fit);
                int line=part.step()==step?0xe3ffd39b:0x9972cfcc;
                area(g,l,t,r-l,1,line);area(g,l,b-1,r-l,1,line);
                area(g,l,t,1,b-t,line);area(g,r-1,t,1,b-t,line);
                // The white pin marks one placement, the edge tabs are the physical ports.
                int pin=Math.clamp((int)(fit/5),1,3);
                area(g,px-pin-1,py-pin-1,pin*2+3,pin*2+3,0xdd07141b);
                area(g,px-pin,py-pin,pin*2+1,pin*2+1,BRIGHT);
                String marker=Math.abs(mx-px)<=pin+1&&Math.abs(my-py)<=pin+1?"放置点":"";
                for(var port:part.ports()){
                    int dx=port.face().getStepX(),dz=port.face().getStepZ();
                    int x=Math.round(zeroX+(port.pos().getX()+.5f+.37f*dx)*fit);
                    int y=Math.round(zeroZ+(port.pos().getZ()+.5f+.37f*dz)*fit);
                    int half=Math.clamp((int)(fit*.32),1,5),a=dx==0?half:1,c=dz==0?half:1;
                    area(g,x-a-1,y-c-1,a*2+3,c*2+3,0xf607171c);
                    area(g,x-a,y-c,a*2+1,c*2+1,0xff000000|Lesson.portColor(port));
                    if(Math.abs(mx-x)<=a+1&&Math.abs(my-y)<=c+1){
                        marker=Lesson.connection(port)+" · 接在";
                        target=port.pos().relative(port.face());
                    }
                }
                label+=" · "+(marker.isEmpty()?part.dimensions():marker);
            }else if(part.state().getBlock() instanceof LineBlock){
                var face=part.state().getValue(LineBlock.FACE);
                label+=" · 朝"+Lesson.compass(face);
                if(fit>=6&&face.getAxis().isHorizontal()){
                    int dx=face.getStepX(),dy=face.getStepZ();
                    area(g,px-3,py-3,7,7,0xd80a1720);
                    int fg=part.step()==step?GOLD:MINT;
                    for(int n=-2;n<=2;n++)area(g,px+n*dx,py+n*dy,1,1,fg);
                    for(int sign:new int[]{-1,1})for(int n=1;n<=2;n++)
                        area(g,px+(2-n)*dx+sign*n*dy,py+(2-n)*dy+sign*n*dx,1,1,fg);
                }
            }else if(!part.stock().isEmpty())label+=" · "+part.cargo();
            if(over&&part.y()>=highest){
                highest=part.y();
                pick=Component.literal(label+position(target));
            }
        }
        if(ports){
            String[] names={"放置点","电","进料","出料","进液","出液"};
            int[] colors={BRIGHT,0xffffdc44,0xff49dfab,0xffff9c41,0xff62c7ff,0xffd995ff};
            int cursor=vx+5;
            area(g,vx,vy+vh-15,vw,15,0xe90a2029);
            for(int i=0;i<names.length;i++){
                area(g,cursor,vy+vh-10,4,4,colors[i]);
                text(g,names[i],cursor+6,vy+vh-12,colors[i]);
                cursor+=font.width(names[i])+11;
            }
        }
        g.pose().popPose();
        if(pick!=null)detail=pick;
    }
    private void resetView(){
        // Expose the inner face of the barrel currently being clicked.
        yaw=switch(cue()){case AIM,OPTIONS,FINISH->33;default->-33;};
        pitch=cue()==GuideLayout.Cue.NONE?27:16;zoom=1f;panX=panY=0;
    }
    private void restrainPan(){
        float xspan=vw*(zoom-.6f)/2,yspan=vh*(zoom-.6f)/2;
        panX=Mth.clamp(panX,-xspan,xspan);panY=Mth.clamp(panY,-yspan,yspan);
    }
    // Animated belts, shafts and wheels are separate baked parts in the real
    // renderer. Render those pieces on the same pivot, even at the title menu.
    private void motion(Lesson.Part p,PoseStack pose,MultiBufferSource buffers,double age){
        var d=Mill.design(p.state());
        if(d==null||d.motion==null||d.motion.length==0)return;
        var renderer=minecraft.getBlockRenderer().getModelRenderer();
        var rand=net.minecraft.util.RandomSource.create(42);
        boolean mirrored=Mill.mirrored(p.state());
        pose.pushPose();
        pose.translate(p.x(),p.y(),p.z());
        MillRenderer.orient(pose,d,Mill.facing(p.state()),mirrored);
        for(var member:d.motion){
            if(member.idleOnly)continue;
            double cycles=age/member.period+member.phase;
            float t=(float)(cycles-Math.floor(cycles));
            if(member.pulse!=null&&(t<member.pulse[0]||t>=member.pulse[1]))continue;
            var model=MillRenderer.model(member,mirrored);
            if(model==null)continue;
            pose.pushPose();
            MillRenderer.transform(pose,member,t,mirrored);
            for(RenderType rt:model.getRenderTypes(p.state(),rand,ModelData.EMPTY)){
                var buf=buffers.getBuffer(rt==RenderType.translucent()?Sheets.translucentCullBlockSheet():Sheets.cutoutBlockSheet());
                renderer.renderModel(pose.last(),buf,p.state(),model,1,1,1,LightTexture.FULL_BRIGHT,OverlayTexture.NO_OVERLAY,ModelData.EMPTY,rt);
            }
            pose.popPose();
        }
        pose.popPose();
    }
    // Step 5 cycles through the router's three real choices and clearing the mark.
    // This affects the drawing only. The bill and the final P projection are the
    // default three inclined belts, never the temporary scaffolding or shaft.
    private int routeFrame(){
        return cue()==GuideLayout.Cue.OPTIONS?(int)((net.minecraft.Util.getMillis()-stepStart)/2100%4):0;
    }
    private void drawPractice(PoseStack pose,VertexConsumer out,int frame,double age){
        var cue=cue();
        if(cue==GuideLayout.Cue.NONE||cue==GuideLayout.Cue.LOW||cue==GuideLayout.Cue.FINISH||frame==3)return;
        var low=lesson().blocks.getFirst().anchor();
        var high=lesson().blocks.get(1).anchor();
        if(cue==GuideLayout.Cue.HIGH){
            for(int y=low.getY();y<high.getY();y++)
                LevelRenderer.renderLineBox(pose,out,new AABB(high.atY(y)).deflate(.028),.64f,.86f,1,.9f);
            for(int x=low.getX()+1;x<high.getX();x++)
                LevelRenderer.renderLineBox(pose,out,new AABB(new BlockPos(x,low.getY(),low.getZ())).deflate(.025).setMaxY(low.getY()+.06),.64f,.86f,1,.85f);
            return;
        }
        Vec3 a=low.getCenter().add(.515,0,0),b=high.getCenter().add(-.515,0,0);
        boolean start=cue==GuideLayout.Cue.START;
        Vec3 target=start?a:b;
        for(double span:new double[]{.84,.74,.16})
            LevelRenderer.renderLineBox(pose,out,AABB.ofSize(target,.025,span,span),start?1:.35f,start?.67f:1,start?.22f:.62f,1);
        double pulse=.26+.42*(age%24)/24;
        LevelRenderer.renderLineBox(pose,out,AABB.ofSize(target,.04,pulse,pulse),1,1,1,.85f);
        if(start)return;
        // A short moving trail makes the direction readable even in the top view.
        double pivot=frame==1?a.x+1.5:a.x+2.5;
        for(int i=0;i<25;i++){
            double t=(i/25d+age/48)%1;
            Vec3 v;
            if(frame==0)v=a.lerp(b,t);
            else{
                double distance=t*((b.x-a.x)+(b.y-a.y));
                v=new Vec3(Math.min(a.x+distance,pivot)+Math.max(0,distance-(pivot-a.x)-(b.y-a.y)),
                    Mth.clamp(a.y+distance-(pivot-a.x),a.y,b.y),a.z);
            }
            boolean head=i%8==0&&i!=24;
            double size=head?.12:.045;
            LevelRenderer.renderLineBox(pose,out,AABB.ofSize(v,size,size,size),head?1:.31f,head?.82f:1,head?.38f:.84f,1);
        }
    }
    private void practiceBadge(GuiGraphics g,int frame){
        String caption=switch(cue()){
            case HIGH->"空 3 格  ·  垫高 3 格";
            case START->"右击橙框  ·  低桶出料";
            case AIM->"瞄准绿框  ·  斜坡预览 ×3";
            case OPTIONS->switch(frame){
                case 1->"换路线  ·  中间爬升 ×6";
                case 2->"再换一次  ·  末端爬升 ×6";
                case 3->"对空取消  ·  起点已清除";
                default->"默认路线  ·  斜坡 ×3";
            };
            case FINISH->"低桶 → 高桶";
            default->"";
        };
        if(caption.isEmpty())return;
        area(g,vx,vy,font.width(caption)+12,15,0xed091a23);
        text(g,caption,vx+6,vy+3,cue()==GuideLayout.Cue.START?GOLD:MINT);
    }
    private void paintStage(GuiGraphics g,int mx,int my){
        g.flush();g.enableScissor(vx,vy,vx+vw,vy+vh);
        area(g,vx,vy,vw,vh,INK);
        for(int i=vx+10;i<vx+vw;i+=12)for(int j=vy+10;j<vy+vh;j+=12)area(g,i,j,1,1,0xff28505b);
        g.flush();
        var rot=new Quaternionf().rotateX((float)Math.toRadians(pitch)).rotateY((float)Math.toRadians(yaw));
        var v=new Vector3f();
        float xmin=1000,xmax=-1000,ymin=1000,ymax=-1000,zmin=1000,zmax=-1000;
        for(var part:lesson().blocks){
            var box=part.hull();
            for(int mask=0;mask<8;mask++){
                v.set((float)((mask&1)==0?box.minX:box.maxX),(float)((mask&2)==0?box.minY:box.maxY),
                    (float)((mask&4)==0?box.minZ:box.maxZ));
                rot.transform(v);
                xmin=Math.min(xmin,v.x());xmax=Math.max(xmax,v.x());
                ymin=Math.min(ymin,v.y());ymax=Math.max(ymax,v.y());
                zmin=Math.min(zmin,v.z());zmax=Math.max(zmax,v.z());
            }
        }
        boolean showPorts=overhead()&&lesson().blocks.stream().anyMatch(part->part.step()<=step&&part.large());
        int room=vh-(showPorts?15:0);
        float fit=zoom*Math.min(59f,Math.min((vw-16)/(xmax-xmin),(room-15)/(ymax-ymin)));
        float depth=Math.min(fit,334f/(zmax-zmin));
        float zeroX=vx+vw*.5f-(xmin+xmax)*fit*.5f+panX;
        float zeroZ=vy+room*.5f+(ymin+ymax)*fit*.5f+panY;
        var pose=g.pose();
        pose.pushPose();
        pose.translate(zeroX,zeroZ,211-(zmin+zmax)*depth*.5f);
        pose.scale(fit,-fit,depth);pose.mulPose(rot);
        Lighting.setupFor3DItems();
        var render=minecraft.getBlockRenderer();
        var buffer=g.bufferSource();
        double age=net.minecraft.Util.getMillis()/50.0;
        for(var part:lesson().blocks){
            if(part.step()>step)continue;
            for(var entry:part.body().entrySet()){
                var p=entry.getKey();
                pose.pushPose();pose.translate(p.getX(),p.getY(),p.getZ());
                render.renderSingleBlock(entry.getValue(),pose,buffer,LightTexture.FULL_BRIGHT,OverlayTexture.NO_OVERLAY,ModelData.EMPTY,null);
                pose.popPose();
            }
            if(part.large())motion(part,pose,buffer,age);
        }
        for(var wire:lesson().cables)if(wire.visible(step)){
            var out=buffer.getBuffer(RenderType.lines());
            for(int i=0;i<24;i++){
                for(int j=0;j<2;j++){
                    double f=(i+j)/24d;
                    out.addVertex(pose.last(),(float)Mth.lerp(f,wire.x(),wire.x2()),(float)(Mth.lerp(f,wire.y(),wire.y2())-.8*f*(1-f)),(float)Mth.lerp(f,wire.z(),wire.z2()))
                        .setColor(wire.removal()==step?0xffff805e:wire.step()==step?GOLD:SUB).setNormal(pose.last(),(float)(wire.x2()-wire.x()),(float)(wire.y2()-wire.y()-.8+1.6*f),(float)(wire.z2()-wire.z()));
                }
            }
        }
        if(cue()==GuideLayout.Cue.FINISH){
            // One visual cargo sample above the incline, with no entities or level access.
            var source=lesson().blocks.getFirst().anchor().getCenter().add(.5,.23,0);
            var sink=lesson().blocks.get(1).anchor().getCenter().add(-.5,.23,0);
            Vec3 vCargo=source.lerp(sink,(age%48)/48);
            pose.pushPose();
            pose.translate(vCargo.x-.16,vCargo.y-.16,vCargo.z-.16);
            pose.scale(.32f,.32f,.32f);
            render.renderSingleBlock(net.minecraft.world.level.block.Blocks.COBBLESTONE.defaultBlockState(),pose,buffer,
                LightTexture.FULL_BRIGHT,OverlayTexture.NO_OVERLAY,ModelData.EMPTY,null);
            pose.popPose();
        }
        int frame=routeFrame();
        if((cue()==GuideLayout.Cue.AIM||cue()==GuideLayout.Cue.OPTIONS)&&frame<lesson().routes.size()){
            var ghost=buffer.getBuffer(RenderType.entityTranslucentCull(net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS));
            MillPreview.ghost(minecraft,pose,ghost,null,BlockPos.ZERO,net.minecraft.core.Direction.EAST,
                lesson().routes.get(frame),Set.of(),true,0x74f1e8,.35f);
        }
        var out=buffer.getBuffer(RenderType.lines());
        drawPractice(pose,out,frame,age);
        for(var part:lesson().blocks)if(part.step()==step&&!part.key().equals("pylon_column")){
            if(hovered!=null&&hovered.equals(part.key()))
                LevelRenderer.renderLineBox(pose,out,part.hull().inflate(.018),.3f,1,.8f,1);
            else if(part.large()&&!overhead())
                LevelRenderer.renderLineBox(pose,out,part.hull().inflate(.006),.65f,.94f,.91f,.45f);
        }
        pose.popPose();g.flush();
        if(overhead())routeMap(g,fit,zeroX,zeroZ,mx,my);
        pose.pushPose();pose.translate(0,0,450);
        String orientation=overhead()?"北 ↑":"";
        if(zoom>1f)orientation+="  "+Math.round(zoom*100)+"%";
        if(!orientation.isBlank()){
            area(g,vx,vy,font.width(orientation)+12,14,0xe4091a23);
            text(g,orientation,vx+5,vy+3,SUB);
        }else practiceBadge(g,frame);
        if(!hint.isEmpty()){
            var lines=font.split(Component.literal(hint),vw-14);
            area(g,vx,vy,vw,lines.size()*11+8,0xf4091a23);
            for(int i=0;i<lines.size();i++)g.drawString(font,lines.get(i),vx+6,vy+5+i*11,GOLD,false);
        }
        pose.popPose();
        g.flush();g.disableScissor();
    }
    @Override public void render(GuiGraphics g,int mx,int my,float partial){
        if(minecraft.level==null)Landing.backdrop(g,width,height);
        g.fill(0,0,width,height,0x9906181e);
        dev.frontier.client.FrontierUi.panel(g,x,y,w,h);
        dev.frontier.client.FrontierUi.header(g,x+2,y+2,w-4,24);
        key(g,mx,my,x+w-27,y+5,19,"×",false);
        detail=null;
        if(indexOpen){index(g,mx,my);return;}
        key(g,mx,my,x+8,y+5,50,"图解目录",true);
        int mid=x+w/2;
        key(g,mx,my,mid-91,y+5,18,"<",false);key(g,mx,my,mid+73,y+5,18,">",false);
        center(g,(page+1)+" / "+guides.size()+"   "+lesson().name,mid,y+10,BRIGHT);
        int side=x+w-legendX-7;
        dev.frontier.client.FrontierUi.card(g,legendX,vy,side,vh);
        text(g,cue().hands()?"手持物品":"本步新增",legendX+8,vy+7,MINT);
        if(lesson().hasMills){
            key(g,mx,my,x+w-50,vy+2,39,lesson().mirrored?"镜像图":"普通图",lesson().mirrored);
            if(hit(mx,my,x+w-50,vy+2,39,17))detail=Component.literal(FieldPlan.on(page)?
                "本图已投影，按 P 取消后可切换。":
                "点一下左右翻转图纸。瞄准图中独有的机器定位时沿用实际方向。放置前手持整机按 "+MillPreview.mirrorKeyName()+" 切换。");
        }
        int index=0,row=Math.clamp((vh-23)/Math.max(1,legend.size()),14,20);hovered=null;
        if(cue().hands()){
            for(int i=0;i<2;i++){
                int top=vy+22+i*29;
                var stack=symbols.get(i==0?"main":"off");
                g.renderItem(stack,legendX+6,top+3);
                text(g,i==0?"主手":"副手 ×3",legendX+26,top,i==0?GOLD:MINT);
                text(g,stack.getHoverName().getString(),legendX+26,top+12,BRIGHT);
            }
            index=3;
        }
        for(var id:legend.keySet()){
            int top=vy+22+index++*row;
            if(hit(mx,my,legendX+4,top,side-8,19)){hovered=id;area(g,legendX+4,top,side-8,19,SELECT);}
            var stack=symbols.get(id);
            if(!stack.isEmpty())g.renderItem(stack,legendX+6,top+1);
            else text(g,"◆",legendX+9,top+5,GOLD);
            text(g,font.plainSubstrByWidth(labels.get(id),side-51),legendX+25,top+5,BRIGHT);
            String count="×"+legend.get(id);
            text(g,count,legendX+side-font.width(count)-6,top+5,GOLD);
        }
        long wiring=lesson().cables.stream().filter(c->c.action(step)).count();
        if(wiring>0&&vh>=43+row*index){
            boolean cut=lesson().cables.stream().anyMatch(c->c.removal()==step);
            text(g,cut?"拆线 ×"+wiring+" 段":"导线 ×"+wiring+" 根",legendX+8,vy+26+row*index,cut?0xffff805e:GOLD);
            if(hit(mx,my,legendX+4,vy+22+row*index,side-8,17))
                detail=Component.literal(cut?"用架线盘右击一端，再潜行右击另一端。":"用架线盘依次右击两端，每段线消耗 1 根导线。");
            index++;
        }
        if(vh>=22+row*index+43)text(g,overhead()?"悬停看接口":"左键拖动旋转",legendX+8,vy+vh-37,SUB);
        if(vh>=22+row*index+31)text(g,"Shift 滚轮缩放",legendX+8,vy+vh-26,SUB);
        if(vh>=22+row*index+20)text(g,zoom>1?"中键移 · 右键复位":"V 切换视角",legendX+8,vy+vh-15,SUB);
        paintStage(g,mx,my);
        var stage=lesson().steps.get(step);
        area(g,x+7,foot,w-14,1,LINE);
        text(g,(step+1)+" / "+lesson().steps.size(),x+10,foot+6,MINT);
        text(g,stage.name(),x+52,foot+6,BRIGHT);
        int selectedStep=stepAt(mx,my);
        if(selectedStep>=0)detail=Component.literal(lesson().steps.get(selectedStep).name());
        int bar=13;
        for(int i=0;i<lesson().steps.size();i++)area(g,x+w-9-(lesson().steps.size()-i)*bar,foot+9,bar-3,3,i==selectedStep?GOLD:i<=step?MINT:PLATE);
        var lines=font.split(Component.literal(lesson().instructions(step)),w-21);
        for(int i=0;i<lines.size();i++)g.drawString(font,lines.get(i),x+10,foot+20+i*10,SUB,false);
        key(g,mx,my,x+8,y+h-23,61,"上一步",false);
        int start=minecraft.level==null?mid-32:mid-66;
        key(g,mx,my,start,y+h-23,64,overhead()?"立体视图":"俯视接线",false);
        if(minecraft.level!=null){
            key(g,mx,my,mid+2,y+h-23,64,FieldPlan.on(page)?"取消投影":"施工投影",true);
            if(hit(mx,my,mid+2,y+h-23,64,17)){
                detail=Component.literal(!hint.isEmpty()?hint:FieldPlan.on(page)?"P 清除投影":lesson().mirrored?
                    "按 P 在准星处投影，图中东面朝你看的方向 · Alt + 滚轮换步":
                    "按 P 在准星处按朝向投影 · Alt + 滚轮换步");
            }
        }
        if(hit(mx,my,start,y+h-23,64,17))detail=Component.literal("V 俯视 · Shift 滚轮缩放 · 中键拖动 · 右键复位");
        if(hit(mx,my,x+8,y+5,50,17))detail=Component.literal("Tab 选节 · 上下键切换");
        key(g,mx,my,x+w-69,y+h-23,61,step+1==lesson().steps.size()?"下一节":"下一步",true);
        if(hovered!=null){
            String label=labels.get(hovered);
            for(var part:lesson().blocks)if(part.step()==step&&part.key().equals(hovered)){
                if(part.large())label+=" · 宽×深×高 "+part.dimensions();
                break;
            }
            g.renderTooltip(font,Component.literal(label),mx,my);
        }
        else if(detail!=null)g.renderTooltip(font,font.split(detail,Math.min(270,width-28)),mx,my);
    }
    @Override public boolean mouseClicked(double mx,double my,int button){
        if(indexOpen){
            int n=menuItem(mx,my);
            if(button==1||hit(mx,my,x+8,y+5,50,17))toggleIndex();
            else if(button==0&&hit(mx,my,x+w-27,y+5,19,17))onClose();
            else if(button==0&&n>=0){toggleIndex();if(n!=page)go(n);}
            return true;
        }
        if(button==1){resetView();return true;}
        if((button==2||button==0&&hasShiftDown())&&hit(mx,my,vx,vy,vw,vh)){sliding=true;return true;}
        if(button!=0)return super.mouseClicked(mx,my,button);
        if(hit(mx,my,x+w-27,y+5,19,17))onClose();
        else if(hit(mx,my,x+8,y+5,50,17))toggleIndex();
        else if(lesson().hasMills&&hit(mx,my,x+w-50,vy+2,39,17)){
            if(!FieldPlan.on(page)){
                views.put(page,lesson().version(!lesson().mirrored));
                update();
            }
        }
        else if(minecraft.level!=null&&hit(mx,my,x+w/2+2,y+h-23,64,17))project();
        else if(hit(mx,my,x+w/2-(minecraft.level==null?32:66),y+h-23,64,17))angle();
        else if(stepAt(mx,my)>=0)change(stepAt(mx,my));
        else if(hit(mx,my,x+w/2-91,y+5,18,17))go(page-1);
        else if(hit(mx,my,x+w/2+73,y+5,18,17))go(page+1);
        else if(hit(mx,my,x+8,y+h-23,61,17))change(step-1);
        else if(hit(mx,my,x+w-69,y+h-23,61,17))change(step+1);
        else if(hit(mx,my,vx,vy,vw,vh))moving=true;
        return true;
    }
    @Override public boolean mouseReleased(double x,double y,int button){moving=sliding=false;return super.mouseReleased(x,y,button);}
    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy){
        if(sliding){panX+=(float)dx;panY+=(float)dy;restrainPan();return true;}
        if(button==0&&moving){yaw+=(float)dx*.9f;pitch=Mth.clamp(pitch+(float)dy*.75f,-75f,85f);return true;}
        return false;
    }
    @Override public boolean mouseScrolled(double x,double y,double horizontal,double vertical){
        if(indexOpen)moveRow(-(int)Math.signum(vertical));
        else if(hasShiftDown()&&hit(x,y,vx,vy,vw,vh)){
            float old=zoom;
            zoom=Mth.clamp(zoom*(float)Math.pow(1.22,vertical),1f,4f);
            float dx=(float)x-vx-vw*.5f,dy=(float)y-vy-vh*.5f;
            panX=zoom==1?0:dx-(dx-panX)*zoom/old;panY=zoom==1?0:dy-(dy-panY)*zoom/old;
            restrainPan();
        }else change(step-(int)Math.signum(vertical));
        return true;
    }
    private boolean otherKey(int key,int scan,int mods){
        if(minecraft.level!=null&&minecraft.options.keyInventory.matches(key,scan)){onClose();return true;}
        return super.keyPressed(key,scan,mods);
    }
    @Override public boolean keyPressed(int key,int scan,int mods){
        if(IndustryClient.GUIDE.matches(key,scan)){onClose();return true;}
        if(key==GLFW.GLFW_KEY_TAB){toggleIndex();return true;}
        if(indexOpen){
            switch(key){
                case GLFW.GLFW_KEY_ESCAPE->toggleIndex();
                case GLFW.GLFW_KEY_UP->moveRow(-1);
                case GLFW.GLFW_KEY_DOWN->moveRow(1);
                case GLFW.GLFW_KEY_LEFT->cursor=Math.floorMod(cursor-1,guides.size());
                case GLFW.GLFW_KEY_RIGHT->cursor=(cursor+1)%guides.size();
                case GLFW.GLFW_KEY_SPACE,GLFW.GLFW_KEY_ENTER->{int n=cursor;toggleIndex();if(n!=page)go(n);}
                default->{return otherKey(key,scan,mods);}
            }
            return true;
        }
        switch(key){
            case GLFW.GLFW_KEY_V->angle();
            case GLFW.GLFW_KEY_P->{if(minecraft.level!=null)project();}
            case GLFW.GLFW_KEY_RIGHT,GLFW.GLFW_KEY_SPACE->change(step+1);
            case GLFW.GLFW_KEY_LEFT->change(step-1);
            case GLFW.GLFW_KEY_UP->go(page-1);
            case GLFW.GLFW_KEY_DOWN->go(page+1);
            default->{return otherKey(key,scan,mods);}
        }
        return true;
    }
    @Override public void onClose(){FieldPlan.step(page,step);minecraft.setScreen(back);}
    @Override public boolean isPauseScreen(){return false;}
}

