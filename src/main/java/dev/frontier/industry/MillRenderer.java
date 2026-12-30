package dev.frontier.industry;

import com.mojang.blaze3d.vertex.*;
import com.mojang.math.Axis;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.*;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.*;
import net.minecraft.core.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.*;
import net.neoforged.neoforge.client.event.*;

/**
 * Static steel, windows and pipework stay in the chunk. One small, lit vanilla
 * atlas batch for the moving assemblies. No extra entities or per-frame packets.
 */
@net.neoforged.fml.common.EventBusSubscriber(modid="frontier",value=net.neoforged.api.distmarker.Dist.CLIENT)
public class MillRenderer<T extends BlockEntity> implements BlockEntityRenderer<T> {
    private record Mesh(ModelResourceLocation normal,ModelResourceLocation mirror) {
        static Mesh register(ModelEvent.RegisterAdditional event,String path) {
            var normal=ModelResourceLocation.standalone(ResourceLocation.parse(path));
            var mirror=ModelResourceLocation.standalone(ResourceLocation.parse(path+"_mirror"));
            event.register(normal);
            event.register(mirror);
            return new Mesh(normal,mirror);
        }
        ModelResourceLocation select(boolean mirrored){return mirrored?mirror:normal;}
    }
    private static final Map<Mill.Motion,Mesh> MODELS=new IdentityHashMap<>();
    private static final Map<Mill.Motion,Mesh> LOW=new IdentityHashMap<>();
    private static final Map<Mill.Design,AABB[]> BOUNDS=new IdentityHashMap<>();
    private static final org.joml.Quaternionf[] ROTATIONS={
        Axis.YP.rotationDegrees(0),Axis.YP.rotationDegrees(-90),Axis.YP.rotationDegrees(-180),Axis.YP.rotationDegrees(-270)};
    private final Map<T,Drive> motors=new WeakHashMap<>();
    private static final class Drive {
        double elapsed, stamp;
        float speed;
        long lightTick=Long.MIN_VALUE;
        int upperLight;
        boolean distant;
        Drive(double time,boolean running,int phase) {
            stamp=time;
            elapsed=running?(time+phase):0;
            speed=running?1:0;
        }
        void rotate(double time,boolean running,float factor) {
            double delta=time-stamp;
            if(delta<=0)return;
            stamp=time;
            float next=running?factor:0;
            if(delta>8) {
                speed=next;
                elapsed+=delta*next;
                return;
            }
            // Kinetic coast when the feed runs dry. Avoid instantly resetting to zero.
            float old=speed;
            speed=Mth.lerp((float)(1-Math.exp(-delta*.38)),old,next);
            if(Math.abs(speed-next)<.0004f)speed=next;
            elapsed+=delta*(old+speed)*.5;
        }
    }
    @net.neoforged.bus.api.SubscribeEvent
    public static void registerModels(ModelEvent.RegisterAdditional event) {
        MODELS.clear();LOW.clear();BOUNDS.clear();
        for(var d:Mill.DESIGNS.values()) {
            var boxes=new AABB[8];
            for(Direction side:Direction.Plane.HORIZONTAL){
                boxes[Mill.rotation(side,false)]=Mill.bounds(d.key,BlockPos.ZERO,side,false).inflate(.21);
                boxes[Mill.rotation(side,true)]=Mill.bounds(d.key,BlockPos.ZERO,side,true).inflate(.21);
            }
            BOUNDS.put(d,boxes);
            for(var part:d.motion) {
                var near=Mesh.register(event,part.model);
                MODELS.put(part,near);
                LOW.put(part,part.far==null?near:Mesh.register(event,part.far));
            }
        }
    }
    @net.neoforged.bus.api.SubscribeEvent
    public static void register(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(Industry.PLANT.get(),ctx->new MillRenderer<>());
        event.registerBlockEntityRenderer(dev.frontier.field.Field.DRILL_ENTITY.get(),ctx->new MillRenderer<>());
    }
    @Override public int getViewDistance(){return 112;}
    @Override public boolean shouldRender(T entity,Vec3 eye) {
        return Mill.formed(entity.getBlockState()) && entity.getBlockPos().closerToCenterThan(eye,getViewDistance());
    }
    @Override public AABB getRenderBoundingBox(T entity) {
        var state=entity.getBlockState();
        var d=Mill.formed(state)?Mill.design(state):null;
        if(d==null)return new AABB(entity.getBlockPos());
        var boxes=BOUNDS.get(d);
        if(boxes==null)return new AABB(entity.getBlockPos()).inflate(8);
        return boxes[Mill.rotation(Mill.facing(state),Mill.mirrored(state))].move(entity.getBlockPos());
    }
    @Override public void render(T entity,float partial,PoseStack stack,MultiBufferSource buffers,int packed,int overlay) {
        var state=entity.getBlockState();
        if(!Mill.formed(state)||entity.getLevel()==null)return;
        var d=Mill.design(state);
        if(d==null)return;
        var w=entity.getLevel();
        var a=entity.getBlockPos();
        double time=w.getGameTime()+(double)partial;
        boolean running=state.getValue(Mill.LIT);
        var face=Mill.facing(state);
        boolean mirrored=Mill.mirrored(state);
        var motor=motors.get(entity);
        if(motor==null) {
            motor=new Drive(time,running,Math.floorMod(a.hashCode(),67));
            motors.put(entity,motor);
        }
        double lastTime=motor.elapsed;
        motor.rotate(time,running,entity instanceof PlantEntity plant && plant.fastMotor()?1.62f:1f);
        if(running)MillEffects.sample(d,a,Mill.rotation(face,mirrored),lastTime,motor.elapsed);
        if(w.getGameTime()-motor.lightTick>=8||motor.lightTick==Long.MIN_VALUE) {
            BlockPos top=a.above(d.h);
            motor.upperLight=LevelRenderer.getLightColor(w,top);
            motor.lightTick=w.getGameTime();
        }
        int light=LightTexture.pack(Math.max(LightTexture.block(packed),LightTexture.block(motor.upperLight)),
                                          Math.max(LightTexture.sky(packed),LightTexture.sky(motor.upperLight)));
        stack.pushPose();
        orient(stack,d,face,mirrored);
        var mc=Minecraft.getInstance();
        // A hysteresis band avoids toggling between meshes on every camera bob.
        // Both meshes use the same pivots, easing, cycle time and light samples.
        var eye=mc.gameRenderer.getMainCamera().getPosition();
        motor.distant=!a.closerToCenterThan(eye,motor.distant?32:36);
        var models=motor.distant?LOW:MODELS;
        var renderer=mc.getBlockRenderer().getModelRenderer();
        var rand=net.minecraft.util.RandomSource.create(42);
        for(var part:d.motion) {
            if(part.activeOnly&&!running || part.idleOnly&&running)continue;
            double cycle=motor.elapsed/part.period+part.phase;
            float t=(float)(cycle-Math.floor(cycle));
            if(part.pulse!=null && (t<part.pulse[0]||t>=part.pulse[1]))continue;
            var mesh=models.get(part);
            if(mesh==null)continue;
            BakedModel model=mc.getModelManager().getModel(mesh.select(mirrored));
            stack.pushPose();
            transform(stack,part,t,mirrored);
            int useLight=part.emissive?LightTexture.FULL_BRIGHT:light;
            for(RenderType rt:model.getRenderTypes(state,rand,net.neoforged.neoforge.client.model.data.ModelData.EMPTY)) {
                var buf=buffers.getBuffer(rt==RenderType.translucent()?Sheets.translucentCullBlockSheet():Sheets.cutoutBlockSheet());
                renderer.renderModel(stack.last(),buf,state,model,1,1,1,useLight,OverlayTexture.NO_OVERLAY,net.neoforged.neoforge.client.model.data.ModelData.EMPTY,rt);
            }
            stack.popPose();
        }
        stack.popPose();
    }
    static BakedModel model(Mill.Motion part,boolean mirrored) {
        var mesh=MODELS.get(part);
        return mesh==null?null:Minecraft.getInstance().getModelManager().getModel(mesh.select(mirrored));
    }
    /** World renderer, placement ghost and handbook all start at the anchor block's origin. */
    static void orient(PoseStack stack,Mill.Design d,Direction face,boolean mirrored) {
        stack.translate(.5,0,.5);
        stack.mulPose(ROTATIONS[Mill.rotation(face)]);
        // Each mirrored mesh already maps x to 1-x in its own model coordinates.
        stack.translate((mirrored?d.core.x:-d.core.x)-.5,-d.core.y,-d.core.z-.5);
    }
    static void transform(PoseStack stack,Mill.Motion part,float t,boolean mirrored) {
        float swing=Mth.sin((float)(t*Math.PI*2));
        float travel=(part.kind.equals("slide")?part.amplitude:part.torque)*swing/16f;
        float originX=part.origin[0]/16f+(part.axis.equals("x")?travel:0);
        stack.translate(mirrored?-originX:originX,part.origin[1]/16f+(part.axis.equals("y")?travel:0),
                        part.origin[2]/16f+(part.axis.equals("z")?travel:0));
        if(part.kind.equals("spin")||part.kind.equals("swing")) {
            float degrees=part.amplitude*(part.kind.equals("spin")?t:swing);
            float x=part.pivot[0]/16f,y=part.pivot[1]/16f,z=part.pivot[2]/16f;
            // Reflection reverses rotations about Y/Z only. Keep the pose right-handed
            // so culling, normals and shader tangents agree with the baked mesh.
            if(mirrored) {
                x=1-x;
                if(!part.axis.equals("x"))degrees=-degrees;
            }
            stack.translate(x,y,z);
            stack.mulPose((switch(part.axis){case "x"->Axis.XP;case "y"->Axis.YP;default->Axis.ZP;}).rotationDegrees(degrees));
            stack.translate(-x,-y,-z);
        }
    }
}

