package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import java.util.LinkedHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Fast path visits just the distinct extra chunks of this assembly (0..3).
 * Never requests tickets. A broken cell decommissions the controller at once.
 * Full audits after load and at staggered intervals also catch edited saves.
 */
public final class MillGuard {
    private final BlockEntity owner;
    // Only the small token escapes through a capability. A belt cannot retain
    // the old block entity or its inventory when the core chunk unloads.
    Object epoch=new Object();
    private boolean invalidated;
    public void invalidateHatches(boolean leaving) {
        if(leaving && invalidated)return;
        invalidated=leaving;
        if(leaving)epoch=new Object();
        examineSignal=true;
        auditAt=Long.MIN_VALUE;
        if(!(owner.getLevel() instanceof ServerLevel world)||!Mill.formed(owner.getBlockState()))return;
        Mill.Design plan=Mill.design(owner.getBlockState());
        if(plan==null)return;
        var origin=owner.getBlockPos();
        var orientation=Mill.facing(owner.getBlockState());
        for(var part:plan.ports) {
            if(part==plan.core)continue;
            BlockPos pos=plan.at(origin,orientation,part,Mill.mirrored(owner.getBlockState()));
            // In particular, the *adjacent* port chunk can still be ticking.
            // Invalidation itself doesn't need a loaded chunk or a ticket.
            world.invalidateCapabilities(pos);
        }
    }
    private Mill.Design design;
    private Direction face;
    private boolean mirror;
    private BlockPos[] remote, cells;
    private BlockPos control;
    private boolean examineSignal=true;
    private long auditAt;
    private boolean healthy;
    public MillGuard(BlockEntity owner) {this.owner=owner;}
    private void prepare() {
        design=Mill.design(owner.getBlockState());
        face=Mill.facing(owner.getBlockState());
        mirror=Mill.mirrored(owner.getBlockState());
        healthy=false;
        auditAt=Long.MIN_VALUE;
        if(design==null)return;
        var chunks=new LinkedHashMap<Long,BlockPos>();
        BlockPos pos=owner.getBlockPos();
        cells=new BlockPos[design.cells.length];
        for(var c:design.cells) {
            BlockPos p=design.at(pos,face,c,mirror);
            cells[c.index]=p;
            if((((p.getX()^pos.getX())|(p.getZ()^pos.getZ()))>>4)!=0)chunks.put(ChunkPos.asLong(p),p);
        }
        remote=chunks.values().toArray(BlockPos[]::new);
        control=cells[design.control.index];
        examineSignal=true;
    }
    // One marked, accessible position for redstone on every design, even
    // when the controller is buried underneath a four- or six-block drill.
    void changedSignal(){examineSignal=true;}
    void changedShell(){
        auditAt=Long.MIN_VALUE;
        examineSignal=true;
    }
    public boolean signalPending(){return examineSignal;}
    public boolean powered(net.minecraft.world.level.Level level) {
        examineSignal=false;
        if(Mill.formed(owner.getBlockState()) && control!=null && poweredAt(level,control))return true;
        return poweredAt(level,owner.getBlockPos());
    }
    private static boolean poweredAt(net.minecraft.world.level.Level level,BlockPos p){
        return level.hasChunksAt(p.offset(-2,0,-2),p.offset(2,0,2))&&level.hasNeighborSignal(p);
    }
    public void signalChanged() {
        if(control==null || !Mill.formed(owner.getBlockState()) || owner.isRemoved() ||
              !(owner.getLevel() instanceof ServerLevel level) ||
              !level.hasChunksAt(control.offset(-2,0,-2),control.offset(2,0,2)))return;
        var state=level.getBlockState(control);
        if(design.matches(state,design.control,face,mirror))
            level.updateNeighbourForOutputSignal(control,state.getBlock());
    }
    public boolean ready(ServerLevel level) {
        if(invalidated||owner.isRemoved()||owner.getLevel()!=level)return false;
        var state=owner.getBlockState();
        if(!Mill.formed(state))return true;
        if(design==null || face!=Mill.facing(state) || mirror!=Mill.mirrored(state))prepare();
        if(design==null)return false;
        for(BlockPos p:remote) {
            if(!level.shouldTickBlocksAt(p)||!level.hasChunkAt(p)||!ClaimAccess.sameClaim(level,owner.getBlockPos(),p)) {
                auditAt=Long.MIN_VALUE;
                examineSignal=true;
                return false;
            }
        }
        long now=level.getGameTime();
        if(now>=auditAt) {
            healthy=true;
            for(int i=1;i<cells.length;i++) {
                if(!design.matches(level.getBlockState(cells[i]),design.cells[i],face,mirror)){healthy=false;break;}
            }
            auditAt=now+(healthy?200+Math.floorMod(owner.getBlockPos().hashCode(),73):8);
        }
        return healthy;
    }
    public boolean tick(ServerLevel level) {
        if(ready(level))return true;
        var s=owner.getBlockState();
        if(!owner.isRemoved() && s.getValue(Mill.LIT))
            level.setBlock(owner.getBlockPos(),s.setValue(Mill.LIT,false),Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE);
        return false;
    }
}

