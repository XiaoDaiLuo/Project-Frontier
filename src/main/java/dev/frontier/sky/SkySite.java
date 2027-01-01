package dev.frontier.sky;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.ftb.mods.ftbchunks.api.FTBChunksAPI;
import dev.ftb.mods.ftblibrary.math.ChunkDimPos;
import dev.ftb.mods.ftbteams.api.FTBTeamsAPI;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.util.BlockSnapshot;
import net.neoforged.neoforge.event.EventHooks;

/** World-space placement and interlocks. Reading the controller never loads a new chunk. */
final class SkySite {
    private SkySite(){}
    static final int RADIUS=34, HEIGHT=57, BATCH=32;
    static final int OK=0,NO_WORLD=1,NO_SUPPORT=2,UNLOADED=3,NO_RIGHTS=4,OCCUPIED=5,ENTITY=6,
        DENIED=7,NO_CREW=8,BROKEN=9,MISSING_DOCK=10,CHANGED=11,DELIVERY=12,BAD_HEIGHT=13,BAD_BORDER=14;
    static final String[] FAULT={"施工区域可用","请在主世界露天处建造","中控台下方需要实心支撑","区块尚未全部加载",
        "请检查领地归属和队伍权限","有方块挡住结构","有人或生物挡住施工","放置被其他模组拦截","请队员回到工地",
        "结构受损，请点修复","操作港还没准备好","操作时现场发生了变化","请补齐下一组物资","顶部超出世界高度","超出世界边界"};
    static final boolean HAS_CLAIMS=ModList.get().isLoaded("ftbchunks"),HAS_TEAMS=ModList.get().isLoaded("ftbteams");
    record Problem(int code,BlockPos pos,int count) {
        boolean good(){return code==OK;}
        String text(){
            if(good())return "§a空间够用。建筑宽 69 格、高 57 格，八座港的面板朝南。";
            return "§e"+reason(code)+" · "+pos.toShortString()+(count>1?" 等 "+count+" 处":"");
        }
    }
    static String reason(int code){return code>=0&&code<FAULT.length?FAULT[code]:"检查工地";}
    static final Problem GOOD=new Problem(OK,BlockPos.ZERO,0);
    static Problem issue(int code,BlockPos p){return new Problem(code,p.immutable(),1);}
    static final List<SkyShape.Cell> ALL;
    static final Set<String> SUPPLIES=new HashSet<>();
    static {
        var total=new ArrayList<SkyShape.Cell>();
        var occupied=new HashSet<Long>();
        for(int stage=0;stage<25;stage++)for(var c:SkyShape.stage(stage)){
            if(Math.abs(c.x())>RADIUS||Math.abs(c.z())>RADIUS||c.y()<0||c.y()>=HEIGHT||
                    !occupied.add(BlockPos.asLong(c.x(),c.y(),c.z()))||(c.x()==0&&c.y()==0&&c.z()==0))
                throw new IllegalStateException("Bad sky assembly at "+c);
            total.add(c);
        }
        if(total.isEmpty())throw new IllegalStateException("Empty terminal");
        ALL=List.copyOf(total);
        for(int i=0;i<8;i++)for(int t=1;t<=4;t++)for(int k=0;k<3;k++)SUPPLIES.add(SkyOrders.order(i,t).key(k));
    }
    static boolean supply(String id){return SUPPLIES.contains(id);}
    static BlockPos at(BlockPos p,SkyShape.Cell c){return p.offset(c.x(),c.y(),c.z());}
    static UUID team(ServerPlayer p){
        if(!HAS_TEAMS)return p.getUUID();
        try{return Teams.of(p);}catch(RuntimeException|LinkageError ex){return null;}
    }
    static boolean owns(ServerLevel w,BlockPos p,UUID owner){
        if(!HAS_CLAIMS)return true;
        try{return Teams.owns(w,p,owner);}catch(RuntimeException|LinkageError ex){return false;}
    }
    static boolean dissolved(UUID owner){
        if(!HAS_TEAMS)return false;
        try{return Teams.dissolved(owner);}catch(RuntimeException|LinkageError ex){return false;}
    }
    private static final class Teams {
        static boolean dissolved(UUID owner){
            var api=FTBTeamsAPI.api();
            if(!api.isManagerLoaded())return false;
            return api.getManager().getTeamByID(owner).isEmpty();
        }
        static UUID of(ServerPlayer p){
            var api=FTBTeamsAPI.api();
            if(!api.isManagerLoaded())return null;
            var t=api.getManager().getTeamForPlayer(p);
            return IndustryLedger.holder(t.map(x->x.getId()).orElse(p.getUUID()));
        }
        static boolean owns(ServerLevel w,BlockPos at,UUID id){
            var api=FTBChunksAPI.api();
            if(!api.isManagerLoaded())return false;
            var c=api.getManager().getChunk(new ChunkDimPos(w,at));
            if(c==null)return true;
            var t=c.getTeamData().getTeam();
            return t!=null&&IndustryLedger.same(id,t.getId());
        }
    }
    static List<BlockPos> region(BlockPos center){
        var out=new ArrayList<BlockPos>();
        for(int x=center.getX()-RADIUS>>4;x<=center.getX()+RADIUS>>4;x++)
            for(int z=center.getZ()-RADIUS>>4;z<=center.getZ()+RADIUS>>4;z++)
                out.add(new BlockPos(Math.max(x<<4,center.getX()-RADIUS),center.getY(),Math.max(z<<4,center.getZ()-RADIUS)));
        return List.copyOf(out);
    }
    static Problem limits(ServerLevel world,BlockPos at,List<BlockPos> sections,UUID id,ServerPlayer actor){
        if(world.dimension()!=Level.OVERWORLD)return issue(NO_WORLD,at);
        if(world.isOutsideBuildHeight(at.below())||world.isOutsideBuildHeight(at.above(HEIGHT-1)))
            return issue(BAD_HEIGHT,at.above(HEIGHT-1));
        if(!world.getWorldBorder().isWithinBounds(at.offset(-RADIUS,0,-RADIUS))||
            !world.getWorldBorder().isWithinBounds(at.offset(RADIUS,0,RADIUS)))return issue(BAD_BORDER,at);
        if(id==null||!owns(world,at,id))return issue(NO_RIGHTS,at);
        for(BlockPos probe:sections){
            if(!world.hasChunkAt(probe)||!world.shouldTickBlocksAt(probe))return issue(UNLOADED,probe);
            if(!ClaimAccess.sameClaim(world,at,probe)||(actor!=null&&!ClaimAccess.canEdit(actor,probe)))return issue(NO_RIGHTS,probe);
        }
        if(!world.getBlockState(at.below()).isFaceSturdy(world,at.below(),Direction.UP))return issue(NO_SUPPORT,at.below());
        return GOOD;
    }
    static Problem survey(ServerLevel world,BlockPos center,ServerPlayer actor,boolean withCenter){
        var problem=limits(world,center,region(center),team(actor),actor);
        if(!problem.good())return problem;
        SkyAssembly placed=null;
        if(!withCenter&&world.getBlockEntity(center) instanceof SkyCore core){
            if(!core.allowed(actor))return issue(NO_RIGHTS,center);
            placed=core.blueprint();
        }
        int missing=0,kind=OCCUPIED;BlockPos first=null;
        if(withCenter&&!world.isEmptyBlock(center)){missing++;first=center;}
        var p=new BlockPos.MutableBlockPos();
        for(int phase=0;phase<25;phase++){
            int done=placed==null?0:placed.paid(phase),index=0;
            for(var c:SkyShape.stage(phase)){
                p.setWithOffset(center,c.x(),c.y(),c.z());
                if(index++<done?matches(world,p,c):world.isEmptyBlock(p))continue;
                missing++;
                if(first==null){
                    first=p.immutable();
                    kind=world.isEmptyBlock(p)?BROKEN:OCCUPIED;
                }
            }
        }
        return missing==0?GOOD:new Problem(kind,first,missing);
    }
    static boolean matches(ServerLevel w,BlockPos p,SkyShape.Cell c){return w.getBlockState(p).is(Sky.block(c.key()));}
    record Unit(BlockPos pos,BlockState state){}
    static Problem canPlace(ServerLevel w,ServerPlayer p,BlockPos at){
        if(!w.hasChunkAt(at)||!w.shouldTickBlocksAt(at))return issue(UNLOADED,at);
        if(!w.isEmptyBlock(at)||w.getBlockEntity(at)!=null)return issue(OCCUPIED,at);
        if(!ClaimAccess.canEdit(p,at)||!w.mayInteract(p,at))return issue(NO_RIGHTS,at);
        if(!w.getEntities((net.minecraft.world.entity.Entity)null,new AABB(at),e->e.isAlive()&&!e.isSpectator()&&e.blocksBuilding).isEmpty())return issue(ENTITY,at);
        return GOOD;
    }
    /** One small transactional step. Existing terrain and previous steps are never replaced. */
    static Problem put(ServerLevel w,ServerPlayer actor,BlockPos center,List<Unit> list){
        if(list.isEmpty())return GOOD;
        if(w.captureBlockSnapshots||w.restoringBlockSnapshots||!w.capturedBlockSnapshots.isEmpty())return issue(CHANGED,center);
        List<BlockSnapshot> snaps=new ArrayList<>(list.size());
        boolean committed=false;
        try{
            try{
                w.captureBlockSnapshots=true;
                for(var unit:list){
                    var at=unit.pos;
                    var denied=canPlace(w,actor,at);
                    if(!denied.good())return denied;
                    if(!ClaimAccess.sameClaim(w,center,at))return issue(NO_RIGHTS,at);
                    if(!w.setBlock(at,unit.state,Block.UPDATE_ALL))return issue(CHANGED,at);
                }
            }finally{
                w.captureBlockSnapshots=false;
                snaps.addAll(w.capturedBlockSnapshots);
                w.capturedBlockSnapshots.clear();
            }
            if(snaps.size()!=list.size())return issue(CHANGED,list.getFirst().pos);
            boolean veto=snaps.size()==1?EventHooks.onBlockPlace(actor,snaps.getFirst(),Direction.UP):
                EventHooks.onMultiBlockPlace(actor,List.copyOf(snaps),Direction.UP);
            if(veto)return issue(DENIED,list.getFirst().pos);
            for(var t:list)if(!w.hasChunkAt(t.pos)||!ClaimAccess.sameClaim(w,center,t.pos)||
                    !ClaimAccess.canEdit(actor,t.pos)||w.getBlockState(t.pos)!=t.state)return issue(CHANGED,t.pos);
            committed=true;
        }catch(RuntimeException ex){
            com.mojang.logging.LogUtils.getLogger().warn("Sky assembly interrupted at {}",center,ex);
            return issue(CHANGED,center);
        }finally{
            if(!committed){
                w.restoringBlockSnapshots=true;
                try{
                    for(int i=snaps.size()-1;i>=0;i--){
                        var snap=snaps.get(i);
                        if(w.getBlockState(snap.getPos())!=snap.getState())
                            snap.restore(Block.UPDATE_CLIENTS|Block.UPDATE_KNOWN_SHAPE|Block.UPDATE_SUPPRESS_DROPS);
                    }
                }finally{w.restoringBlockSnapshots=false;}
            }
        }
        for(var snap:snaps){
            var p=snap.getPos();
            var s=w.getBlockState(p);
            s.onPlace(w,p,snap.getState(),false);
            w.markAndNotifyBlock(p,w.getChunkAt(p),snap.getState(),s,snap.getFlags(),512);
        }
        return GOOD;
    }
}
