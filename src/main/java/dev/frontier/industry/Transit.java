package dev.frontier.industry;

import java.util.*;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;

/**
 * Per-world timing wheel. Empty middle links don't tick. The queue contains only actual loads,
 * origin ports and an occasional stalled or newly built link. No global scans and no chunk tickets.
 */
final class Transit {
    private static final int MASK=63;
    private static final Map<ServerLevel,Transit> NETWORKS=new IdentityHashMap<>();
    private final List<ArrayList<LineEntity>> slots=new ArrayList<>();
    private static final byte TICKING=1, SLEEPING=2, DIRTY=4;
    private final Long2ByteOpenHashMap touched=new Long2ByteOpenHashMap();
    private ServerLevel active;
    private long chunk=Long.MIN_VALUE;
    private byte flags;
    private LevelChunk recentChunk;
    // Lifetime is just the post-tick queue. The block states themselves are always read live.
    static LevelChunk adjacent(ServerLevel world,BlockPos pos){
        var n=running;
        if(n==null||n.active!=world)return null;
        int x=pos.getX()>>4,z=pos.getZ()>>4;
        var c=n.recentChunk;
        if(c==null||c.getPos().x!=x||c.getPos().z!=z)
            n.recentChunk=c=world.getChunkSource().getChunkNow(x,z);
        return c;
    }
    private static Transit running;
    private Transit(){for(int i=0;i<=MASK;i++)slots.add(new ArrayList<>());}
    static void init(){
        NeoForge.EVENT_BUS.addListener(Transit::run);
        NeoForge.EVENT_BUS.addListener(Transit::unload);
    }
    private static void unload(LevelEvent.Unload event){
        if(event.getLevel() instanceof ServerLevel s)NETWORKS.remove(s);
    }
    static void wake(LineEntity be,int delay){
        if(!(be.getLevel() instanceof ServerLevel w)||be.isRemoved())return;
        long time=w.getGameTime()+Math.max(1,Math.min(MASK,delay));
        if(be.due<=time)return;
        be.due=time;
        var network=running!=null&&running.active==w?running:NETWORKS.computeIfAbsent(w,k->new Transit());
        network.slots.get((int)time&MASK).add(be);
    }
    private void select(long key){
        if(chunk==key)return;
        chunk=key;
        flags=touched.get(key);
    }
    private boolean ticking(BlockPos pos){
        select(ChunkPos.asLong(pos));
        if((flags&(TICKING|SLEEPING))==0){
            flags|=active.shouldTickBlocksAt(chunk)?TICKING:SLEEPING;
            touched.put(chunk,flags);
        }
        return (flags&TICKING)!=0;
    }
    // Level.blockEntityChanged sets a chunk's unsaved flag. While draining
    // this single post-tick queue we need the first mark per chunk, including
    // the receiving chunk. Hand interactions outside it are never deferred.
    static void dirty(ServerLevel world,BlockPos pos){
        var n=running;
        if(n!=null&&n.active==world){
            n.select(ChunkPos.asLong(pos));
            if((n.flags&DIRTY)!=0)return;
            n.flags|=DIRTY;
            n.touched.put(n.chunk,n.flags);
        }
        world.blockEntityChanged(pos);
    }
    private static void run(LevelTickEvent.Post event){
        if(!(event.getLevel() instanceof ServerLevel world))return;
        Transit network=NETWORKS.get(world);if(network==null)return;
        long tick=world.getGameTime();
        var bucket=network.slots.get((int)tick&MASK);
        if(bucket.isEmpty())return;
        running=network;
        network.active=world;
        try{
            for(int i=0,n=bucket.size();i<n;i++){
                LineEntity be=bucket.get(i);
                if(be.due!=tick||be.isRemoved())continue;
                be.due=Long.MAX_VALUE;
                if(!network.ticking(be.getBlockPos())) {wake(be,31);continue;}
                be.pulse(world,tick);
            }
        }finally{
            bucket.clear();
            network.touched.clear();
            network.chunk=Long.MIN_VALUE;
            network.flags=0;
            network.recentChunk=null;
            network.active=null;
            running=null;
        }
    }
}
