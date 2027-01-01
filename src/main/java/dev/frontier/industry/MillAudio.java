package dev.frontier.industry;

import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.PriorityQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.resources.sounds.AbstractTickableSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.core.BlockPos;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.level.LevelEvent;

/** One listener-local mixer. Only controller lamps drive it, never visibility or server sound packets. */
@EventBusSubscriber(modid="frontier", value=Dist.CLIENT)
public final class MillAudio {
    private MillAudio() {}
    private static final int LIMIT=6, RANGE=22, SEARCH=RANGE+3;
    private static final Map<String,Float> GAIN=Map.ofEntries(
        Map.entry("drill",.32f), Map.entry("turbo_drill",.28f), Map.entry("refinery",.24f),
        Map.entry("fuel_turbine",.28f), Map.entry("collider",.25f), Map.entry("fusion_core",.30f),
        Map.entry("roller",.26f), Map.entry("kiln",.25f), Map.entry("quench",.23f),
        Map.entry("retort",.22f), Map.entry("loom",.20f), Map.entry("weaver",.22f),
        Map.entry("uplink",.27f), Map.entry("greenhouse",.15f));
    private static final Map<BlockPos,Motor> playing=new HashMap<>();
    private static ClientLevel world;
    private static int scanIn;

    // Keep only immutable coordinates and block state. No sound holds a chunk, inventory or world.
    private record Site(BlockPos anchor, BlockState state, String key, Vec3 centre,
                        int minX, int minZ, int maxX, int maxZ) {
        static Site of(BlockPos pos, BlockState state, String key) {
            AABB box=Mill.bounds(key,pos,Mill.facing(state),Mill.mirrored(state));
            return new Site(pos.immutable(),state,key,box.getCenter(),
                Mth.floor(box.minX)>>4,Mth.floor(box.minZ)>>4,
                (Mth.ceil(box.maxX)-1)>>4,(Mth.ceil(box.maxZ)-1)>>4);
        }
        boolean touches(ChunkPos p) {
            return minX<=p.x && p.x<=maxX && minZ<=p.z && p.z<=maxZ;
        }
        boolean loaded() {
            for(int x=minX;x<=maxX;x++)for(int z=minZ;z<=maxZ;z++)
                if(world.getChunkSource().getChunkNow(x,z)==null)return false;
            return true;
        }
        BlockState controller() {
            var chunk=world.getChunkSource().getChunkNow(anchor.getX()>>4,anchor.getZ()>>4);
            if(chunk==null)return null;
            var be=chunk.getBlockEntities().get(anchor);
            if(!(be instanceof MillUnit) || be.isRemoved())return null;
            var current=be.getBlockState();
            return current.is(state.getBlock()) && Mill.formed(current) &&
                Mill.facing(current)==Mill.facing(state) && Mill.mirrored(current)==Mill.mirrored(state) ? current : null;
        }
    }

    private static final class Motor extends AbstractTickableSoundInstance {
        final Site site;
        boolean selected;
        float target;
        Motor(Site site) {
            super(SoundEvent.createVariableRangeEvent(Industry.id("machine."+site.key)),
                  SoundSource.BLOCKS,SoundInstance.createUnseededRandom());
            this.site=site;
            x=site.centre.x; y=site.centre.y; z=site.centre.z;
            looping=true;
            relative=false;
            attenuation=SoundInstance.Attenuation.LINEAR;
            volume=0;
            // Adjacent copies of the same motor should not beat in phase.
            pitch=1f+Math.floorMod(Mth.murmurHash3Mixer(site.anchor.hashCode()),41)*.001f-.020f;
        }
        @Override public boolean canStartSilent() {return true;}
        @Override public void tick() {
            volume+=.55f*(target-volume);
            if(target==0 && volume<.008f)stop();
        }
        void release(SoundManager sounds) {
            target=volume=0;
            stop();
            sounds.stop(this);
        }
    }

    private record Candidate(Site site, double distance) {}
    private static final Comparator<Candidate> ORDER=Comparator.comparingDouble(Candidate::distance)
        .thenComparingLong(c->c.site.anchor.asLong());

    /** Four bounded searches per second, including equipment behind the camera. Never load terrain. */
    private static void select(Vec3 ear, SoundManager sounds) {
        var best=new PriorityQueue<Candidate>(LIMIT+1,ORDER.reversed());
        int x=Mth.floor(ear.x), z=Mth.floor(ear.z);
        for(int cx=(x-SEARCH)>>4;cx<=(x+SEARCH)>>4;cx++)
            for(int cz=(z-SEARCH)>>4;cz<=(z+SEARCH)>>4;cz++) {
                var chunk=world.getChunkSource().getChunkNow(cx,cz);
                if(chunk==null)continue;
                for(var be:chunk.getBlockEntities().values()) {
                    if(!(be instanceof MillUnit) || be.isRemoved())continue;
                    var state=be.getBlockState();
                    if(!Mill.formed(state) || !state.getValue(Mill.LIT))continue;
                    String key=Mill.key(state);
                    if(!GAIN.containsKey(key) || !be.getBlockPos().closerToCenterThan(ear,SEARCH+1))continue;
                    Site site=Site.of(be.getBlockPos(),state,key);
                    double distance=site.centre.distanceTo(ear);
                    if(distance>=RANGE || !site.loaded())continue;
                    // A small preference for a playing source avoids swaps at equal distance.
                    best.add(new Candidate(site,distance-(playing.containsKey(site.anchor)?1.25:0)));
                    if(best.size()>LIMIT)best.remove();
                }
            }
        for(Motor m:playing.values())m.selected=false;
        for(var candidate:best) {
            Site site=candidate.site;
            Motor m=playing.get(site.anchor);
            if(m==null && playing.size()<LIMIT) {
                m=new Motor(site);
                playing.put(site.anchor,m);
                sounds.play(m);
            }
            if(m!=null)m.selected=true;
        }
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        var mc=Minecraft.getInstance();
        if(world!=mc.level)clear();
        if(mc.level==null || mc.player==null || mc.options.getSoundSourceVolume(SoundSource.BLOCKS)<=0 ||
                mc.options.getSoundSourceVolume(SoundSource.MASTER)<=0) {
            if(world!=null)clear();
            return;
        }
        if(mc.isPaused())return;
        world=mc.level;
        var camera=mc.gameRenderer.getMainCamera();
        Vec3 ear=camera.isInitialized()?camera.getPosition():mc.player.getEyePosition();
        var sounds=mc.getSoundManager();
        for(var it=playing.values().iterator();it.hasNext();) {
            Motor m=it.next();
            var state=m.site.controller();
            // Drop stale channels on sound reload. Unloads and dismantling bypass the fade.
            if(state==null || !m.site.loaded() || m.isStopped() || (scanIn<=0 && !sounds.isActive(m))) {
                m.release(sounds);
                it.remove();
                scanIn=0;
            } else if(!state.getValue(Mill.LIT))m.selected=false;
        }
        if(scanIn--<=0) {
            select(ear,sounds);
            scanIn=4;
        }
        float sum=0, squares=0;
        for(Motor m:playing.values()) {
            // Smooth outer falloff in addition to OpenAL's positional attenuation.
            float t=Mth.clamp((RANGE-(float)m.site.centre.distanceTo(ear))/(RANGE-4),0f,1f);
            m.target=m.selected?GAIN.get(m.site.key)*t*t*(3-2*t):0;
            sum+=m.target;
            squares+=m.target*m.target;
        }
        // Limit both combined power and the worst case of coherent signals.
        float divisor=Math.max(1f,Math.max(sum/.64f,Mth.sqrt(squares)/.36f));
        for(Motor m:playing.values())m.target/=divisor;
    }

    @SubscribeEvent public static void unload(ChunkEvent.Unload event) {
        if(!(event.getLevel() instanceof ClientLevel level))return;
        ChunkPos pos=event.getChunk().getPos();
        var mc=Minecraft.getInstance();
        mc.execute(()->{
            if(level!=world)return;
            playing.values().removeIf(m->{
                if(!m.site.touches(pos))return false;
                m.release(mc.getSoundManager());
                return true;
            });
        });
    }

    private static void clear() {
        var sounds=Minecraft.getInstance().getSoundManager();
        for(Motor m:playing.values())m.release(sounds);
        playing.clear();
        world=null;
        scanIn=0;
    }

    @SubscribeEvent public static void leave(ClientPlayerNetworkEvent.LoggingOut event) {clear();}
    @SubscribeEvent public static void unloadLevel(LevelEvent.Unload event) {
        if(event.getLevel() instanceof ClientLevel level)
            Minecraft.getInstance().execute(()->{if(level==world)clear();});
    }
}
