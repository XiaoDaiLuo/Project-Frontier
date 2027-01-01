package dev.frontier.sky;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.jetbrains.annotations.Nullable;

/** Chart projection stays on the last surveyed point so one can actually walk the perimeter. */
@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class SkyProjection {
    private static final int TEAL=0x54efc5,GOLD=0xffbb5e,RED=0xff6752,BLUE=0x6cb6ff,GRAY=0x90aabb;
    private record Probe(BlockPos center,boolean valid,boolean ground,boolean loaded,boolean building,int count,List<BlockPos> conflicts,long until) {}
    private static int scene;
    private static BlockPos pin;
    private static Probe cache;
    private static final List<AABB> CONTOURS=contours();
    private SkyProjection() {}
    private static List<AABB> contours() {
        var result=new ArrayList<AABB>();
        for (int stage=1;stage<25;stage++) {
            var map=new TreeMap<Integer,AABB>();
            for (var c:SkyShape.stage(stage)) {
                // Keep each elevation band discrete. A single huge cuboid hides the inner gantries.
                int split=stage<9 ? 6 : 4;
                int key=c.y()/split;
                map.merge(key,new AABB(c.x(),c.y(),c.z(),c.x()+1,c.y()+1,c.z()+1),AABB::minmax);
            }
            result.addAll(map.values());
        }
        return List.copyOf(result);
    }
    static void pin(Level level,BlockPos at,boolean clear) {
        scene=System.identityHashCode(level);
        pin=clear?null:at.immutable();
        cache=null;
    }
    @Nullable private static Probe view(Minecraft mc) {
        var p=mc.player; var w=mc.level;
        if (w==null || p==null || p.isSpectator() || mc.options.hideGui || mc.screen!=null) return null;
        if (scene!=System.identityHashCode(w)) pin(w,BlockPos.ZERO,true);
        var held=p.getMainHandItem();
        boolean chart=held.is(Sky.CHART.get());
        if (!chart && !held.is(Sky.block("sky_console").asItem())) return null;
        if (pin!=null && !pin.closerToCenterThan(p.position(),128)) pin=null;
        BlockPos candidate=chart?pin:null;
        if (candidate==null) {
            if (!(mc.hitResult instanceof BlockHitResult hit) || hit.getType()!=HitResult.Type.BLOCK) return null;
            if (chart) {
                candidate=hit.getBlockPos();
                if (!w.getBlockState(candidate).is(Sky.block("sky_console"))) candidate=candidate.relative(hit.getDirection());
            } else candidate=new BlockPlaceContext(p,InteractionHand.MAIN_HAND,held,hit).getClickedPos();
        }
        if (cache!=null && cache.center.equals(candidate) && w.getGameTime()<=cache.until) return cache;
        return cache=inspect(w,candidate);
    }
    private static Probe inspect(ClientLevel w,BlockPos p) {
        boolean valid=w.dimension()==Level.OVERWORLD && !w.isOutsideBuildHeight(p.above(SkySite.HEIGHT-1)) &&
            !w.isOutsideBuildHeight(p.below()) && w.getWorldBorder().isWithinBounds(p.offset(-34,0,-34)) &&
            w.getWorldBorder().isWithinBounds(p.offset(34,0,34));
        // Inspect at most 36 chunks once per cached survey. Do not mistake VOID_AIR
        // for free space or a broken structure when the player walks the perimeter.
        if (!valid) return new Probe(p,false,false,false,false,0,List.of(),w.getGameTime()+7);
        for (var at:SkySite.region(p)) {
            if (!ClientChunks.loaded(w,at))
                return new Probe(p,true,false,false,false,0,List.of(),w.getGameTime()+1);
        }
        var support=p.below();
        boolean ground=w.getBlockState(support).isFaceSturdy(w,support,Direction.UP);
        var hits=new ArrayList<BlockPos>();
        int count=0;
        if (!w.isEmptyBlock(p) && !w.getBlockState(p).is(Sky.block("sky_console"))) {
            hits.add(BlockPos.ZERO); count++;
        }
        SkyAssembly site=w.getBlockEntity(p) instanceof SkyCore core ? core.blueprint() : null;
        var q=new BlockPos.MutableBlockPos();
        for (int phase=0;phase<25;phase++) {
            boolean done=site!=null&&site.built(phase), active=site!=null&&site.active()==phase;
            for (var c:SkyShape.stage(phase)) {
                q.setWithOffset(p,c.x(),c.y(),c.z());
                // A live stage accepts the current blueprint or air during animation.
                // Right-click runs the exact paid-prefix check on the server.
                if (!done && w.isEmptyBlock(q)) continue;
                if ((done || active) && w.getBlockState(q).is(Sky.block(c.key()))) continue;
                if (hits.size()<48) hits.add(new BlockPos(c.x(),c.y(),c.z()));
                count++;
            }
        }
        return new Probe(p.immutable(),true,ground,true,site!=null&&site.present(),count,List.copyOf(hits),w.getGameTime()+7);
    }
    private static int color(Probe q) {
        if (!q.valid) return RED;
        if (!q.loaded) return GOLD;
        return !q.ground || q.count>0 ? RED : TEAL;
    }
    private static String status(Probe q) {
        if (!q.valid) return "只能在主世界建，请检查高度或世界边界";
        if (!q.loaded) return "请走近中控台，等周围区块加载";
        if (!q.ground) return "中控台下方需要支撑";
        if (q.count>0) return (q.building?"出问题 ":"阻挡 ")+q.count+" 格 · "+q.center.offset(q.conflicts.getFirst()).toShortString();
        return q.building?"已建部分正确 · 右击再检查工地":"空间够用 · 右击检查领地";
    }
    private static void box(PoseStack poses,VertexConsumer out,AABB area,int rgb,float a) {
        LevelRenderer.renderLineBox(poses,out,area,((rgb>>16)&255)/255f,((rgb>>8)&255)/255f,(rgb&255)/255f,a);
    }
    @SubscribeEvent public static void draw(RenderLevelStageEvent e) {
        if (e.getStage()!=RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
        var mc=Minecraft.getInstance();
        var check=view(mc);
        if (check==null) return;
        var poses=e.getPoseStack();
        var src=mc.renderBuffers().bufferSource();
        var out=src.getBuffer(RenderType.lines());
        var delta=Vec3.atLowerCornerOf(check.center()).subtract(e.getCamera().getPosition());
        poses.pushPose();
        poses.translate(delta.x,delta.y,delta.z);
        int tint=color(check);
        box(poses,out,new AABB(0,0,0,1,1,1).inflate(.012),tint,1);
        box(poses,out,new AABB(-34,.06,-34,35,.095,35),tint,.95f);
        for (int n=0;n<8;n++) {
            var v=SkyOrders.anchor(n);
            var pos=new AABB(-2,0,-2,3,4,1).move(v);
            box(poses,out,pos,n==0?GOLD:TEAL,.94f);
            for (int row=0;row<3;row++) box(poses,out,new AABB(-2,.02,-row,-1,1,1-row).move(v),TEAL,1);
            box(poses,out,new AABB(2,.02,-2,3,1,-1).move(v),BLUE,1);
            box(poses,out,new AABB(2,.02,0,3,1,1).move(v),GOLD,1);
            box(poses,out,new AABB(0,.06,1,1,.18,2).move(v),GOLD,1);
            poses.pushPose();
            poses.translate(.5,0,.5);
            poses.mulPose(com.mojang.math.Axis.YP.rotationDegrees(-n*45));
            box(poses,out,new AABB(-.06,.04,-22,.06,.07,-1),n==0?GOLD:TEAL,.75f);
            poses.popPose();
        }
        for (var area:CONTOURS) box(poses,out,area,area.minY<30?GRAY:area.minY<37?BLUE:GOLD,.56f);
        for (var pos:check.conflicts()) box(poses,out,new AABB(pos).inflate(.021),RED,1);
        poses.popPose();
        src.endBatch(RenderType.lines());
    }
    @SubscribeEvent public static void hud(RenderGuiEvent.Post e) {
        var mc=Minecraft.getInstance();
        var q=view(mc);
        if (q==null || mc.getDebugOverlay().showDebugScreen()) return;
        boolean chart=mc.player.getMainHandItem().is(Sky.CHART.get());
        String status=status(q);
        String title=(chart && pin!=null?"预览已固定":"天穹勘察")+"  "+q.center.toShortString()+"   69×69×57";
        String action=!chart?"放下中控台，拿飞行记录右击登记":pin!=null?"潜行右击取消预览，金色是北港":"右击固定预览，再绕工地看一圈";
        var g=e.getGuiGraphics();
        int width=Math.min(g.guiWidth()-18,14+Math.max(mc.font.width(status),Math.max(mc.font.width(title),mc.font.width(action))));
        dev.frontier.client.FrontierUi.hud(g,7,7,width,42);
        g.fill(9,9,11,47,0xff000000|color(q));
        g.drawString(mc.font,mc.font.plainSubstrByWidth(title,width-12),14,12,0xfff2f5ec,false);
        g.drawString(mc.font,mc.font.plainSubstrByWidth(status,width-12),14,24,0xff000000|color(q),false);
        g.drawString(mc.font,mc.font.plainSubstrByWidth(action,width-12),14,36,0xffb0cbd2,false);
    }
}
