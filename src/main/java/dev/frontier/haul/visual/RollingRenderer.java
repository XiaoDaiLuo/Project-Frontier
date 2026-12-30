package dev.frontier.haul.visual;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import dev.frontier.haul.HaulView;
import dev.frontier.haul.engine.Track.Pose;
import dev.frontier.haul.visual.VehicleScene.Car;
import dev.frontier.sky.ClientChunks;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.ModelResourceLocation;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.model.data.ModelData;

/** One render subscription for the whole consist, including partially visible trains.
 * The atlas is resolved by the model manager on every resource generation. */
@EventBusSubscriber(modid="frontier", value=Dist.CLIENT)
public final class RollingRenderer {
    private static final VehicleScene SCENE = new VehicleScene();
    private static final Map<String,ModelResourceLocation> MODELS = models();
    private static final int BRIGHT = LightTexture.FULL_BRIGHT;
    private static final int[] ENDS = {-1,1};
    private static final float[] HEIGHT = {0,4,8,16};
    private static final float[] GAUGE = {-58,-25,0,58};

    private static Map<String,ModelResourceLocation> models() {
        var models = new HashMap<String,ModelResourceLocation>();
        for (var key : List.of("motor","dry","tank","power","motor_far","dry_far","tank_far","power_far",
                "sill","no_0","no_1","no_2","no_3","no_4","no_5","no_6","bogie","roller","rod","brake",
                "lead","rear","fault","marker","pallets","press","float","needle","bars","brush","flip",
                "tray","hose","plug","motor_windows","tank_windows","power_windows","hood")) {
            models.put(key,ModelResourceLocation.standalone(ResourceLocation.parse("frontier:block/haul_"+key)));
        }
        return Map.copyOf(models);
    }

    @SubscribeEvent
    public static void register(ModelEvent.RegisterAdditional event) {
        MODELS.values().forEach(event::register);
    }

    @SubscribeEvent
    public static void draw(RenderLevelStageEvent event) {
        if (event.getStage()!=RenderLevelStageEvent.Stage.AFTER_BLOCK_ENTITIES) return;
        Minecraft mc = Minecraft.getInstance();
        Level level = mc.level;
        if (level==null || level.dimension()!=Level.OVERWORLD) {
            SCENE.cars.clear();
            return;
        }
        var bodies = HaulView.visible(event.getPartialTick().getGameTimeDeltaPartialTick(false));
        if (bodies.isEmpty()) {
            SCENE.cars.clear();
            return;
        }
        Vec3 eye = event.getCamera().getPosition();
        List<Visible> visible = new ArrayList<>();
        SCENE.begin();
        for (var b : bodies) {
            var cell = BlockPos.containing(b.x(),b.y(),b.z());
            if (!ClientChunks.loaded(level,cell)) continue;
            var box = new AABB(b.x()-4,b.y()-1,b.z()-4,b.x()+4,b.y()+4,b.z()+4);
            boolean onScreen = event.getFrustum().isVisible(box);
            // Keep one extra car of poses so a drawbar can cross the frustum edge.
            if (!onScreen && !event.getFrustum().isVisible(box.inflate(6))) continue;
            var car = SCENE.sample(level,b);
            if (!onScreen) continue;
            double range = eye.distanceToSqr(b.x(),b.y()+1,b.z());
            visible.add(new Visible(car,range>48*48,LevelRenderer.getLightColor(level,cell.above())));
        }
        SCENE.finish();
        if (visible.isEmpty()) return;
        var buffers = mc.renderBuffers().bufferSource();
        var solid = Sheets.cutoutBlockSheet();
        var glass = Sheets.translucentCullBlockSheet();
        RollingRenderer renderer = new RollingRenderer(mc,event.getPoseStack(),eye);
        try {
            renderer.out = buffers.getBuffer(solid);
            for (var v : visible) renderer.body(v);
            buffers.endBatch(solid);
            // Draw glazing after every opaque car and use the engine's sorting and depth state.
            if (visible.stream().anyMatch(Visible::hasGlass)) {
                renderer.out = buffers.getBuffer(glass);
                for (var v : visible) if (v.hasGlass()) renderer.windows(v);
                buffers.endBatch(glass);
            }
        } finally {
            renderer.stack.popPose();
        }
    }

    private record Visible(Car car, boolean far, int light) {
        boolean hasGlass() { return !far && !car.body.kind().equals("dry"); }
    }

    private final Minecraft mc;
    private final PoseStack stack;
    private final Vec3 eye;
    private VertexConsumer out;
    private int light;

    private RollingRenderer(Minecraft mc, PoseStack stack, Vec3 eye) {
        this.mc = mc;
        this.stack = stack;
        this.eye = eye;
        stack.pushPose();
    }

    private void start(double x,double y,double z,double yaw,double pitch) {
        stack.pushPose();
        stack.translate(x-eye.x,y-eye.y,z-eye.z);
        stack.mulPose(Axis.YP.rotationDegrees((float)-yaw));
        stack.mulPose(Axis.XP.rotationDegrees((float)pitch));
        stack.scale(1/16f,1/16f,1/16f);
    }

    private void start(Pose p) {
        start(p.x(),p.y(),p.z(),p.yaw(),p.pitch());
    }

    private void piece(String name) { piece(name,light); }

    private void piece(String name,int packed) {
        // Models have 8 model units per block, with the track origin at (8,0,8).
        stack.pushPose();
        stack.scale(32,32,32);
        stack.translate(-.5,0,-.5);
        var model = mc.getModelManager().getModel(MODELS.get(name));
        mc.getBlockRenderer().getModelRenderer().renderModel(stack.last(),out,null,model,
                1,1,1,packed,OverlayTexture.NO_OVERLAY,ModelData.EMPTY,null);
        stack.popPose();
    }

    private void body(Visible view) {
        var car = view.car;
        var b = car.body;
        light = view.light;
        start(car.chassis.center());
        if (!view.far) piece("sill");
        piece(view.far ? b.kind()+"_far" : b.kind());
        piece("no_"+b.index());
        if (b.fault()) piece("fault",BRIGHT);
        if (b.index()==0 || b.index()==b.count()) {
            boolean motor = b.index()==0;
            stack.pushPose();
            if (!motor) {
                stack.mulPose(Axis.YP.rotationDegrees(180));
                if (!view.far) piece("brake");
            }
            piece(motor!=b.reverse() ? "lead" : "rear",BRIGHT);
            if (motor && !b.reverse()) piece("marker",BRIGHT);
            stack.popPose();
        }
        if (b.kind().equals("dry")) dry(b.load(),view.far ? 0 : ease(b.open()),view.far);
        if (!view.far) {
            switch (b.kind()) {
                case "motor" -> needle(-1,16.5f,34.1f,b.load(),.58f);
                case "power" -> {
                    for (int sign : ENDS) needle(sign,19,33.04f,b.load(),.96f);
                    if (b.load()>0) {
                        stack.pushPose();
                        stack.translate(0,17,0);
                        stack.scale(1,HEIGHT[b.load()]/16,1);
                        piece("bars",BRIGHT);
                        stack.popPose();
                    }
                }
                case "tank" -> {
                    stack.pushPose();
                    stack.translate(0,20+HEIGHT[b.load()]*.625,0);
                    piece("float",BRIGHT);
                    stack.popPose();
                }
            }
            if (car.dock!=0) dock(car,false);
        }
        stack.popPose();
        if (!view.far) {
            bogie(car.chassis.back(),car.angle);
            bogie(car.chassis.front(),car.angle);
        }
        if (b.index()<b.count()) {
            var next = SCENE.cars.get(new VehicleScene.Key(b.line(),b.index()+1));
            if (next!=null) couple(car,next);
        }
    }

    private void bogie(Pose p,float angle) {
        start(p);
        piece("bogie");
        stack.translate(0,RunningGear.HUB*16,0);
        stack.mulPose(Axis.XP.rotation(angle));
        piece("roller");
        stack.popPose();
    }

    private void couple(Car car,Car next) {
        var a = RunningGear.socket(car.chassis.center(),-1);
        var b = RunningGear.socket(next.chassis.center(),1);
        double dx = b.x()-a.x(), dy = b.y()-a.y(), dz = b.z()-a.z(), length = a.distance(b);
        if (length<.05 || length>2.25) return;
        start(a.x(),a.y(),a.z(),Math.toDegrees(Math.atan2(-dx,dz)),
                -Math.toDegrees(Math.atan2(dy,Math.hypot(dx,dz))));
        stack.scale(1,1,(float)length);
        piece("rod");
        stack.popPose();
    }

    private void dry(int load,float open,boolean far) {
        stack.pushPose();
        stack.translate(0,15,0);
        if (load>0) {
            stack.pushPose();
            stack.scale(1,HEIGHT[load]/16,1);
            piece("pallets");
            stack.popPose();
        }
        if (!far) {
            stack.translate(0,HEIGHT[load]+.25+open*4,0);
            piece("press");
        }
        stack.popPose();
    }

    private void needle(int sign,float y,float z,int load,float size) {
        stack.pushPose();
        stack.translate(0,y,sign*z);
        if (sign<0) stack.mulPose(Axis.YP.rotationDegrees(180));
        stack.mulPose(Axis.ZP.rotationDegrees(-GAUGE[load]));
        stack.scale(size,size,size);
        piece("needle");
        stack.popPose();
    }

    private void windows(Visible view) {
        var car = view.car;
        light = view.light;
        start(car.chassis.center());
        piece(car.body.kind()+"_windows");
        if (car.dock!=0 && car.body.kind().equals("power")) dock(car,true);
        stack.popPose();
    }

    private static float ease(float v) {
        float t = Mth.clamp(v,0,1);
        return t*t*(3-2*t);
    }

    private void dock(Car car,boolean shield) {
        stack.pushPose();
        if (car.dock<0) stack.mulPose(Axis.YP.rotationDegrees(180));
        float open = car.body.open();
        float u = ease(open);
        switch (car.body.kind()) {
            case "motor" -> {
                stack.pushPose();
                stack.translate(24,10,0);
                stack.scale(u,1,1);
                piece("brush");
                stack.popPose();
                stack.translate(32,18,0);
                stack.mulPose(Axis.XP.rotationDegrees(180*u));
                piece("flip");
            }
            case "dry" -> {
                stack.translate(35-11*ease((open-.2f)/.8f),13,0);
                piece("tray");
            }
            case "tank" -> {
                stack.translate(24,14,0);
                stack.mulPose(Axis.ZP.rotationDegrees(-68+44*u));
                stack.scale(.24f+.86f*u,1,1);
                piece("hose");
            }
            case "power" -> {
                // Extend the insulating shroud first. Contacts withdraw before it opens.
                float travel = shield ? ease(open*2) : ease(open*2-1);
                if (travel>0) {
                    stack.translate(24,15,0);
                    stack.scale(travel,1,1);
                    piece(shield ? "hood" : "plug");
                }
            }
        }
        stack.popPose();
    }
}
