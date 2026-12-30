package dev.frontier.industry;

import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.core.*;
import net.minecraft.core.particles.*;
import net.minecraft.sounds.*;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** Local exhaust and tool cues only. A full plant shares a small fixed budget.
 * Queue from visible controllers and commit cosmetics outside the render pass. */
@EventBusSubscriber(modid="frontier",value=Dist.CLIENT)
public final class MillEffects {
    private MillEffects(){}
    private record Puff(Vec3 location,SimpleParticleType kind,SoundEvent sound,float pitch){}
    private static final List<Puff> pending=new ArrayList<>(12);
    private static long lastClick;
    private static Vec3 pixel(Mill.Design d,BlockPos at,Direction face,int x,int y,int z) {
        Direction east=face.getClockWise(),south=face.getOpposite();
        return Vec3.atBottomCenterOf(at).add(0,y/16d-d.core.y,0)
            .relative(east,x/16d-d.core.x-.5).relative(south,z/16d-d.core.z-.5);
    }
    static void sample(Mill.Design d,BlockPos a,Direction facing,double prev,double now) {
        if(pending.size()>=10||now<=prev||now-prev>3)return;
        var mc=Minecraft.getInstance();
        if(mc.isPaused()||mc.level==null||mc.player==null||!a.closerToCenterThan(mc.player.position(),24))return;
        int offset=Math.floorMod(a.hashCode(),31);
        double cycle=d.motion[0].period;
        boolean beat=Math.floor(now/cycle+.25)!=Math.floor(prev/cycle+.25);
        long tick=(long)now+offset;
        if((long)prev==(long)now&&!beat)return;
        switch(d.key){
            case "kiln"->{
                if(tick%12==0){
                    boolean left=tick%24==0;
                    pending.add(new Puff(pixel(d,a,facing,left?13:35,left?65:61,34),ParticleTypes.SMOKE,
                        tick%96==0?SoundEvents.BLASTFURNACE_FIRE_CRACKLE:null,1.05f));
                }
            }
            case "refinery"->{
                if(tick%32==0)pending.add(new Puff(pixel(d,a,facing,27,110,49),ParticleTypes.CLOUD,null,1));
            }
            case "fuel_turbine"->{
                if(tick%15==0)pending.add(new Puff(pixel(d,a,facing,tick%30==0?53:68,65,31),ParticleTypes.SMOKE,null,1));
            }
            case "quench"->{
                if(beat)pending.add(new Puff(pixel(d,a,facing,24,48,23),ParticleTypes.CLOUD,SoundEvents.FIRE_EXTINGUISH,1.42f));
            }
            case "uplink"->{
                if(beat)for(int x:new int[]{41,71})pending.add(new Puff(pixel(d,a,facing,x,39,31),ParticleTypes.ELECTRIC_SPARK,SoundEvents.SMITHING_TABLE_USE,1.18f));
            }
            case "roller"->{
                if(beat)pending.add(new Puff(pixel(d,a,facing,35,30,24),null,SoundEvents.GRINDSTONE_USE,.75f));
            }
            case "loom","weaver","retort"->{
                if(beat)pending.add(new Puff(Vec3.atCenterOf(a.above()),null,SoundEvents.PISTON_CONTRACT,1.25f));
            }
            default->{}
        }
    }
    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if(pending.isEmpty())return;
        var mc=Minecraft.getInstance();
        Level level=mc.level;
        if(level!=null&&mc.player!=null&&!mc.isPaused())for(var fx:pending){
            var p=fx.location;
            if(!p.closerThan(mc.player.position(),25))continue;
            if(fx.kind!=null)level.addParticle(fx.kind,p.x,p.y,p.z,0,fx.kind==ParticleTypes.CLOUD?.035:.048,0);
            if(fx.sound!=null && p.closerThan(mc.player.position(),6)
                    && (lastClick+25<=level.getGameTime()||lastClick>level.getGameTime())){
                level.playLocalSound(p.x,p.y,p.z,fx.sound,SoundSource.BLOCKS,.105f,fx.pitch,false);
                lastClick=level.getGameTime();
            }
        }
        pending.clear();
    }
}

