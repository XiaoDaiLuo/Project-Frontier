package dev.frontier.industry;

import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.function.IntBinaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.phys.AABB;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;
import org.joml.Matrix4f;

/** A single lit, cutout atlas pass for all visible cargo. No entity, private GL
 * state, off-screen target, custom shader, or per-belt renderer is involved. */
@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class CargoRenderer {
    private static final ResourceLocation BASE=Industry.id("block/shop/base");
    private static final ResourceLocation RAIL=Industry.id("block/shop/orange");
    private static final ResourceLocation SCALE=Industry.id("block/shop/lit");
    private static final ResourceLocation STEEL=Industry.id("block/shop/steel");
    private static final ResourceLocation MATTE=ResourceLocation.withDefaultNamespace("block/snow");
    private static final boolean LEGACY=Boolean.getBoolean("frontier.cargo.v1");
    private static final IdentityHashMap<Item,Material> PRODUCTS=new IdentityHashMap<>();
    private static final Painter PAINTER=new Painter();
    private static TextureAtlasSprite base,rail,scale,steel,matte;
    private static final class Material {
        final TextureAtlasSprite sprite;
        final boolean solid;
        final TextureAtlasSprite[] surfaces;
        final Profile profile;
        final Face[][] variants;
        Material(Item item,TextureAtlasSprite sprite,boolean solid){
            this.sprite=sprite;this.solid=solid;
            if(LEGACY){surfaces=null;profile=null;variants=null;return;}
            surfaces=new TextureAtlasSprite[]{base,rail,scale,steel,matte,sprite};
            variants=new Face[9][];
            String key=BuiltInRegistries.ITEM.getKey(item).getPath();
            Profile p;
            try{
                var contents=sprite.contents();
                p=Profile.read(key,solid,contents.width(),contents.height(),(u,v)->sprite.getPixelRGBA(0,u,v));
            }catch(IllegalArgumentException|IllegalStateException unavailable){
                // A resource pack may discard the CPU copy of an atlas image.
                p=Profile.read(key,solid,1,1,(u,v)->0xffb1a285);
            }
            profile=p;
        }
        Face[] mesh(int units,double distance){
            int lod=distance<=81?0:distance<=289?1:2;
            int tier=units<=1?0:units<=4?1:units<=8?2:3;
            int slot=lod==2?8:lod*4+tier;
            var cached=variants[slot];
            if(cached==null)variants[slot]=cached=Mesh.build(profile,lod,lod==2?0:tier);
            return cached;
        }
    }
    private static Material material(Minecraft client,CargoMotion.Entry e){
        var mat=PRODUCTS.get(e.item);
        if(mat==null){
            var model=client.getItemRenderer().getModel(e.owner.display(),client.level,null,0);
            var sprite=model.getParticleIcon(ModelData.EMPTY);
            mat=new Material(e.item,sprite,e.item instanceof BlockItem&&model.isGui3d());
            PRODUCTS.put(e.item,mat);
        }
        return mat;
    }

    @SubscribeEvent
    public static void draw(RenderLevelStageEvent e){
        if(e.getStage()!=RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES)return;
        var page=CargoMotion.page();
        if(page.size==0)return;
        var mc=Minecraft.getInstance();
        var level=mc.level;
        if(level==null||level.getGameTime()-page.local>=45)return;
        var atlas=mc.getTextureAtlas(InventoryMenu.BLOCK_ATLAS);
        var current=atlas.apply(BASE);
        if(current!=base){
            // Sprite UVs may move when packs are reloaded.
            base=current;rail=atlas.apply(RAIL);scale=atlas.apply(SCALE);
            if(!LEGACY){steel=atlas.apply(STEEL);matte=atlas.apply(MATTE);}
            PRODUCTS.clear();
        }
        var eye=e.getCamera().getPosition();
        long now=level.getGameTime();
        double fraction=page.fraction(now,e.getPartialTick().getGameTimeDeltaPartialTick(false));
        var buffers=mc.renderBuffers().bufferSource();
        var type=Sheets.cutoutBlockSheet();
        var painter=PAINTER;
        var pose=e.getPoseStack().last().pose();
        int shown=0;
        for(int i=0;i<page.size;i++){
            var load=page.slots[i];
            if(load.owner.isRemoved()||load.owner.getLevel()!=level)continue;
            double dx=load.x-eye.x,dy=load.y-eye.y,dz=load.z-eye.z;
            double distance=dx*dx+dy*dy+dz*dz;
            if(distance>30*30)continue;
            if(!e.getFrustum().isVisible(new AABB(load.x-1.3,load.y-1.3,load.z-1.3,load.x+1.3,load.y+1.3,load.z+1.3)))continue;
            if(load.light<0){
                load.light=LevelRenderer.getLightColor(level,load.owner.getBlockPos());
                load.lit=now;
            }
            if(shown++==0){painter.out=buffers.getBuffer(type);painter.matrix=pose;}
            load.sample(fraction,painter.xyz);
            painter.move(eye.x,eye.y,eye.z,load.light);
            painter.paint(material(mc,load),load.units,distance);
        }
        if(shown!=0){
            buffers.endBatch(type);
            painter.out=null;
            painter.matrix=null;
        }
    }


    enum Shape { BLOCK, BAR, PLATE, ROCK, SPOOL, PART }

    /** Reduced once per item and atlas generation. Bound the cost even with a
     * high-resolution resource pack. NeoForge returns ABGR, vertices take ARGB. */
    record Profile(Shape shape,int tone,int glint,int accent,int[] tiles,int[] coverage) {
        private static Shape kind(String name,boolean solid){
            if(solid)return Shape.BLOCK;
            if(name.endsWith("_ingot")||name.equals("brick")||name.equals("nether_brick"))return Shape.BAR;
            if(name.endsWith("_plate")||name.endsWith("_sheet")||name.equals("laminate")||
                name.equals("ceramic")||name.equals("composite")||name.equals("heat_shield"))return Shape.PLATE;
            if(name.startsWith("raw_")||name.endsWith("_dust")||name.endsWith("_nugget"))return Shape.ROCK;
            return switch(name){
                case "coal","charcoal","graphite","bitumen","slag","scrap","alumina","salt","quartz",
                    "diamond","emerald","redstone","lapis_lazuli","amethyst_shard","gunpowder","clay_ball"->Shape.ROCK;
                case "copper_coil","wire","stator","piston_ring","coupler","superconductor"->Shape.SPOOL;
                default->Shape.PART;
            };
        }
        static int shift(int rgb,float scale){
            int r=Math.min(255,(int)((rgb>>16&255)*scale));
            int g=Math.min(255,(int)((rgb>>8&255)*scale));
            int b=Math.min(255,(int)((rgb&255)*scale));
            return 0xff000000|r<<16|g<<8|b;
        }
        static Profile read(String key,boolean solid,int w,int h,IntBinaryOperator pixel){
            var shape=kind(key,solid);
            if(shape==Shape.BLOCK)return new Profile(shape,-1,-1,-1,null,null);
            int[] ore=shape==Shape.ROCK?new int[18*18]:null;
            int samples=0;
            int[] red=new int[10],green=new int[10],blue=new int[10],weight=new int[10];
            int[] tile=new int[9],cover=new int[9];
            int accent=0,glint=0,best=-1,bright=-1;
            // 6x6 samples in each of the nine relief cells.
            for(int z=0;z<18;z++)for(int x=0;x<18;x++){
                int argb=pixel.applyAsInt((2*x+1)*w/36,(2*z+1)*h/36);
                if((argb>>>24)<100)continue;
                int r=argb&255,g=argb>>8&255,b=argb>>16&255;
                int lum=(r*3+g*6+b)/10;
                int sat=Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b));
                int color=0xff000000|r<<16|g<<8|b;
                if(ore!=null)ore[samples++]=color;
                if(lum>bright){glint=color;bright=lum;}
                int score=sat*3+lum;
                if(score>best){accent=color;best=score;}
                int cell=z/6*3+x/6;
                cover[cell]++;
                int wt=8+Math.max(0,lum-35)+sat;
                red[cell]+=r*wt;green[cell]+=g*wt;blue[cell]+=b*wt;weight[cell]+=wt;
                red[9]+=r*wt;green[9]+=g*wt;blue[9]+=b*wt;weight[9]+=wt;
            }
            int tone=0xff8ea7b9;
            for(int i=9;i>=0;i--){
                int n=weight[i];
                int rgb=n==0?tone:0xff000000|(red[i]/n)<<16|(green[i]/n)<<8|blue[i]/n;
                if(i==9)tone=shift(rgb,1.10f);else tile[i]=shift(rgb,1.08f);
            }
            if(weight[9]==0){
                accent=0xff75ddc9;glint=0xffd8e8ec;
                java.util.Arrays.fill(cover,36);
            }
            // Preserve small, distinctive mineral inclusions such as the
            // blue-green copper patina rather than tinting every piece brown.
            int rg=(tone>>16&255)-(tone>>8&255),bg=(tone&255)-(tone>>8&255);
            best=-1;
            for(int i=0;i<samples;i++){
                int c=ore[i],r=c>>16&255,g=c>>8&255,b=c&255;
                int sat=Math.max(r,Math.max(g,b))-Math.min(r,Math.min(g,b));
                int score=3*(Math.abs(r-g-rg)+Math.abs(b-g-bg))+2*sat+(r*3+g*6+b)/10;
                if(score>best){best=score;accent=c;}
            }
            return new Profile(shape,tone,glint,accent,tile,cover);
        }
    }

    /** Coordinates are specified in model pixels and baked once, including
     * normals, the back-face test plane, and UV fractions for relief tiles. */
    static final class Face {
        final int surface,color;
        final float[] p;
        final float nx,ny,nz,plane;
        final float u0,v0,u1,v1;
        Face(int surface,int color,float u0,float v0,float u1,float v1,float... p){
            this.surface=surface;this.color=color;this.p=p;
            this.u0=u0;this.v0=v0;this.u1=u1;this.v1=v1;
            for(int i=0;i<p.length;i++)p[i]*=.0625f;
            float ax=p[3]-p[0],ay=p[4]-p[1],az=p[5]-p[2];
            float bx=p[6]-p[0],by=p[7]-p[1],bz=p[8]-p[2];
            float x=ay*bz-az*by,y=az*bx-ax*bz,z=ax*by-ay*bx;
            float scale=(float)(1/Math.sqrt(x*x+y*y+z*z));
            nx=x*scale;ny=y*scale;nz=z*scale;
            plane=nx*p[0]+ny*p[1]+nz*p[2];
        }
        boolean faces(float x,float y,float z){return nx*x+ny*y+nz*z>plane;}
    }

    static final class Mesh {
        private static final int BASE=0,ORANGE=1,LAMP=2,STEEL=3,MATTE=4,ITEM=5,WHITE=-1;
        private static final float BED=1.14f;
        private final ArrayList<Face> faces=new ArrayList<>(32);
        private void quad(int surface,int color,float... xyz){
            faces.add(new Face(surface,color,0,0,1,1,xyz));
        }
        private void top(int surface,int color,float x,float z,float X,float Z,float h){
            quad(surface,color,x,h,z,x,h,Z,X,h,Z,X,h,z);
        }
        private void rib(int color,float x,float z,float X,float Z,float low,float high){
            if(high<=low)return;
            quad(MATTE,color,x,high,z,x,low,z,X,low,Z,X,high,Z);
        }
        // An open-bottom rectangular or tapered casting. The belt or the next
        // solid below it closes the bottom, including on vertical conveyors.
        private void cast(int surface,int color,float x,float z,float X,float Z,float low,float high,float bevel){
            float a=x+bevel,b=z+bevel,c=X-bevel,d=Z-bevel;
            int end=Profile.shift(color,.75f),side=Profile.shift(color,.9f);
            top(surface,color,a,b,c,d,high);
            quad(surface,side,a,high,d,x,low,Z,X,low,Z,c,high,d);
            quad(surface,side,c,high,b,X,low,z,x,low,z,a,high,b);
            quad(surface,end,a,high,b,x,low,z,x,low,Z,a,high,d);
            quad(surface,end,c,high,d,X,low,Z,X,low,z,c,high,b);
        }
        private void tray(boolean near,int tier){
            cast(STEEL,WHITE,-4.14f,-4,4.14f,4,0,BED,.09f);
            if(!near){
                top(ORANGE,WHITE,-4,-3.5f,-3.4f,3.5f,BED+.03f);
                top(ORANGE,WHITE,3.4f,-3.5f,4,3.5f,BED+.03f);
                return;
            }
            top(BASE,WHITE,-3.45f,-3.52f,3.45f,3.52f,BED+.01f);
            cast(ORANGE,WHITE,-4.05f,-3.3f,-3.39f,3.3f,BED,1.72f,.06f);
            cast(ORANGE,WHITE,3.39f,-3.3f,4.05f,3.3f,BED,1.72f,.06f);
            for(int i=0;i<=tier;i++){
                float x=-2.55f+i*1.33f;
                top(LAMP,WHITE,x,3.43f,x+1,3.94f,BED+.05f);
            }
        }
        private void bar(Profile p,float low,float high,float x,float z,float width,float depth){
            cast(MATTE,p.tone,x-width,z-depth,x+width,z+depth,low,high,.43f);
            top(MATTE,p.glint,x-width+.67f,z-depth+.56f,x+width-.79f,z-depth+.91f,high+.022f);
        }
        private void product(Profile p,boolean near,int tier){
            int tone=p.tone;
            switch(p.shape){
                case BLOCK->cast(ITEM,WHITE,-2.72f,-2.72f,2.72f,2.72f,BED,tier>0?4.78f:4.05f,0);
                case BAR->{
                    if(near&&tier>0){
                        bar(p,BED,2.9f,-.15f,-.62f,3,2.05f);
                        bar(p,2.9f,4.67f,.15f,.58f,2.88f,1.83f);
                    }else bar(p,BED,tier>0?4.15f:3.54f,0,0,3,1.92f);
                }
                case PLATE->{
                    int layers=near?Math.min(tier+1,3):1;
                    float dh=layers==1?(tier>0?2.28f:1.18f):1.04f;
                    for(int j=0;j<layers;j++){
                        float a=(j-(layers-1)*.5f)*.24f,b=BED+j*dh;
                        cast(MATTE,tone,-2.89f+a,-2.63f-a,2.89f+a,2.63f-a,b,b+dh,.13f);
                    }
                    if(near)top(MATTE,p.glint,-2.3f,-2.15f,1.6f,-1.87f,BED+layers*dh+.025f);
                }
                case ROCK->{
                    if(!near){cast(MATTE,tone,-2.68f,-2.49f,2.68f,2.49f,BED,3.78f,.62f);break;}
                    cast(MATTE,tone,-2.94f,-2.68f,.6f,.63f,BED,3.2f,.51f);
                    cast(MATTE,p.accent,.63f,-2.16f,2.91f,.63f,BED,2.8f,.36f);
                    cast(MATTE,Profile.shift(tone,.86f),-2.16f,.65f,2.7f,2.77f,BED,3.55f,.56f);
                    if(tier>0)cast(MATTE,p.glint,-2.25f,-1.97f,-.15f,-.02f,3.2f,4.42f,.27f);
                }
                case SPOOL->{
                    if(near){
                        cast(STEEL,WHITE,-2.78f,-2.61f,2.78f,2.61f,BED,1.81f,.15f);
                        cast(MATTE,p.accent,-2.26f,-2.07f,2.26f,2.07f,1.81f,3.61f,0);
                        cast(MATTE,tone,-2.78f,-2.61f,2.78f,2.61f,3.61f,4.18f,.14f);
                    }else cast(MATTE,p.accent,-2.6f,-2.44f,2.6f,2.44f,BED,4.18f,.22f);
                    top(BASE,WHITE,-.94f,-.94f,.94f,.94f,4.2f);
                }
                case PART->{
                    if(near)relief(p);
                    else{
                        cast(MATTE,Profile.shift(tone,.8f),-2.61f,-2.61f,2.61f,2.61f,BED,3.08f,.25f);
                        top(ITEM,WHITE,-3.1f,-3.1f,3.1f,3.1f,3.12f);
                    }
                }
            }
        }
        private void relief(Profile p){
            // A 3x3 relief retains the real sprite on top. Shared interior
            // walls stop at the neighbouring height. No per-texel extrusion.
            float[] y=new float[9];
            int used=0;
            for(int i=0;i<9;i++){
                int a=p.coverage[i];
                if(a>=4){
                    y[i]=2.12f+Math.min(3,(a-4)/9)*.5f+(i==4?.65f:0);
                    used++;
                }else y[i]=BED;
            }
            if(used==0){product(p,false,0);return;}
            for(int i=0;i<9;i++){
                float h=y[i];
                if(h==BED)continue;
                int col=i%3,row=i/3;
                float x=(col-1.5f)*2.2f,z=(row-1.5f)*2.2f,X=x+2.2f,Z=z+2.2f;
                int shade=p.tiles[i],end=Profile.shift(shade,.77f);
                faces.add(new Face(ITEM,WHITE,col/3f,row/3f,(col+1)/3f,(row+1)/3f,
                    x,h,z,x,h,Z,X,h,Z,X,h,z));
                rib(shade,x,Z,X,Z,row==2?BED:y[i+3],h);
                rib(shade,X,z,x,z,row==0?BED:y[i-3],h);
                rib(end,x,z,x,Z,col==0?BED:y[i-1],h);
                rib(end,X,Z,X,z,col==2?BED:y[i+1],h);
            }
        }
        static Face[] build(Profile p,int lod,int tier){
            var b=new Mesh();
            if(lod==2){
                b.top(STEEL,WHITE,-4,-4,4,4,BED);
                b.top(ITEM,WHITE,-3.18f,-3.18f,3.18f,3.18f,2.86f);
            }else{
                b.tray(lod==0,tier);
                b.product(p,lod==0,tier);
            }
            return b.faces.toArray(Face[]::new);
        }
    }
    // Local +Y is the belt normal. Vertical conveyor models rotate the same
    // 5/16 deck about X. Bearings, goods and indicators share that transform.
    private static final class Painter {
        final double[] xyz=new double[5];
        VertexConsumer out;
        Matrix4f matrix;
        float x,y,z,s,c,sb,cb;
        int light;
        void move(double eyeX,double eyeY,double eyeZ,int light){
            x=(float)(xyz[0]-eyeX);y=(float)(xyz[1]-eyeY);z=(float)(xyz[2]-eyeZ);
            this.light=light;
            if(xyz[3]==0){s=0;c=1;}
            else{s=(float)Math.sin(xyz[3]);c=(float)Math.cos(xyz[3]);}
            if(xyz[4]==0){sb=0;cb=1;}
            else{sb=(float)Math.sin(xyz[4]);cb=(float)Math.cos(xyz[4]);}
        }
        void paint(Material product,int count,double d2){
            if(!LEGACY){
                // The inverse tilt puts the camera in tray coordinates. Reject
                // hidden faces before touching the shared vertex consumer.
                float ex=-cb*x-sb*y,vY=sb*x-cb*y,ey=c*vY-s*z,ez=-s*vY-c*z;
                for(var face:product.mesh(count,d2)){
                    if(!face.faces(ex,ey,ez))continue;
                    var t=product.surfaces[face.surface];
                    var p=face.p;
                    float u0=t.getU(face.u0),v0=t.getV(face.v0),u1=t.getU(face.u1),v1=t.getV(face.v1);
                    v(p[0],p[1],p[2],u0,v0,face.color,face.nx,face.ny,face.nz);
                    v(p[3],p[4],p[5],u0,v1,face.color,face.nx,face.ny,face.nz);
                    v(p[6],p[7],p[8],u1,v1,face.color,face.nx,face.ny,face.nz);
                    v(p[9],p[10],p[11],u1,v0,face.color,face.nx,face.ny,face.nz);
                }
                return;
            }
            // V1 stays byte-for-byte equivalent in geometry for frame-time comparisons.
            boolean close=d2<=9*9,medium=d2<=17*17;
            // One tray, one load. More pieces add two staggered relief layers
            // at most; neither vertices nor draw calls scale with stack size.
            if(medium)crate(base,.234f,0,.042f,.24f);
            else top(base,-.234f,-.24f,.234f,.24f,.042f,0xffffffff);
            if(close){
                top(rail,-.234f,-.24f,-.207f,.24f,.044f,0xffffffff);
                top(rail,.207f,-.24f,.234f,.24f,.044f,0xffffffff);
                int stripes=count<=1?1:count<=4?2:count<=8?3:4;
                for(int j=0;j<stripes;j++){
                    float u=-.164f+j*.088f;
                    top(scale,u,.208f,u+.064f,.235f,.046f,0xffffffff);
                }
            }
            if(product.solid){
                float height=count>1?.29f:.222f;
                if(medium)crate(product.sprite,.176f,.042f,height,.176f);
                else top(product.sprite,-.176f,-.176f,.176f,.176f,height,0xffffffff);
            }else{
                float surface=.071f;
                if(close){
                    top(product.sprite,-.2f,-.2f,.2f,.2f,.046f,0xff546470);
                    if(count>1){
                        top(product.sprite,-.2f,-.19f,.18f,.19f,.075f,0xffb9c4cc);
                        surface=.105f;
                    }
                    if(count>4){
                        top(product.sprite,-.18f,-.19f,.2f,.19f,.105f,0xffd0dae1);
                        surface=.136f;
                    }
                }
                top(product.sprite,-.202f,-.202f,.202f,.202f,surface,0xffffffff);
            }
        }
        void v(float a,float b,float d,float u,float v,int argb,float nx,float ny,float nz){
            float up=c*b-s*d,normalY=c*ny-s*nz;
            out.addVertex(matrix,x+cb*a-sb*up,y+sb*a+cb*up,z+s*b+c*d)
                .setColor(argb).setUv(u,v).setOverlay(OverlayTexture.NO_OVERLAY)
                .setLight(light).setNormal(cb*nx-sb*normalY,sb*nx+cb*normalY,s*ny+c*nz);
        }
        void top(TextureAtlasSprite t,float x0,float z0,float x1,float z1,float h,int color){
            float u0=t.getU0(),v0=t.getV0(),u1=t.getU1(),v1=t.getV1();
            v(x0,h,z0,u0,v0,color,0,1,0);
            v(x0,h,z1,u0,v1,color,0,1,0);
            v(x1,h,z1,u1,v1,color,0,1,0);
            v(x1,h,z0,u1,v0,color,0,1,0);
        }
        void crate(TextureAtlasSprite t,float a,float b,float h,float d){
            top(t,-a,-d,a,d,h,0xffffffff);
            edge(t,-a,d,a,d,b,h,0,1);
            edge(t,a,-d,-a,-d,b,h,0,-1);
            edge(t,-a,-d,-a,d,b,h,-1,0);
            edge(t,a,d,a,-d,b,h,1,0);
        }
        void edge(TextureAtlasSprite t,float x0,float z0,float x1,float z1,float b,float h,float nx,float nz){
            float u0=t.getU0(),v0=t.getV0(),u1=t.getU1(),v1=t.getV1();
            int color=nx!=0?0xffb4bec6:0xffd6dce0;
            v(x0,h,z0,u0,v0,color,nx,0,nz);
            v(x0,b,z0,u0,v1,color,nx,0,nz);
            v(x1,b,z1,u1,v1,color,nx,0,nz);
            v(x1,h,z1,u1,v0,color,nx,0,nz);
        }
    }
}
