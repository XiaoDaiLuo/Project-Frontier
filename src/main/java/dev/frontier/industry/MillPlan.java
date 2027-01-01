package dev.frontier.industry;

import dev.frontier.sky.ClientChunks;
import dev.frontier.field.DepositBlock;
import dev.frontier.grid.ClaimAccess;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.shapes.CollisionContext;

/** The preview and the server run the same discrete search, in the same order.
 * Only meaningful connections can move the anchor. A denied claim cannot redirect
 * the server to a different, invisible placement. */
public final class MillPlan {
    final Mill.Design design;
    final BlockPos origin;
    final Direction face;
    final boolean mirrored;
    final String snap;
    final Map<BlockPos,BlockState> states;
    final Map<BlockPos,String> errors=new LinkedHashMap<>();
    int overhang;
    String warning="";
    String mineral="";
    private MillPlan(Mill.Design design,BlockPos anchor,Direction face,boolean mirrored,String snap) {
        this.design=design;
        this.origin=anchor.immutable();
        this.face=face;
        this.mirrored=mirrored;
        this.snap=snap;
        states=Mill.states(design.key,anchor,face,false,mirrored);
    }
    public boolean clear(){return errors.isEmpty()&&!states.isEmpty();}
    public String message(){return errors.isEmpty()?"":errors.values().iterator().next();}
    private static boolean known(Level w,BlockPos p) {
        return !w.isOutsideBuildHeight(p)&&w.getWorldBorder().isWithinBounds(p)&&ClientChunks.loaded(w,p);
    }
    private static boolean seam(BlockState state){return state.getBlock() instanceof DepositBlock;}
    private static boolean molten(BlockState state) {
        var f=state.getFluidState();
        return f.is(Fluids.LAVA)&&f.isSource();
    }
    private static boolean firm(Level w,BlockPos p,BlockState state) {
        return state.isFaceSturdy(w,p,Direction.UP)||seam(state);
    }
    private void check(Player player,boolean enforce,boolean quick) {
        Level w=player.level();
        BlockPos base=origin.below();
        if(!known(w,base))errors.put(origin,"下方区块还没加载");
        else {
            var floor=w.getBlockState(base);
            if(design.key.equals("quench")&&!molten(floor))warning="对准格的下方要有熔岩源";
            if(design.drill()){
                if(floor.getBlock() instanceof DepositBlock deposit){
                    int per=deposit.seam.ticks(design.key.equals("turbo_drill"),floor.getValue(DepositBlock.GRADE));
                    if(per==0){
                        warning="此矿种需要涡轮钻机";
                        if(!player.isCreative())errors.put(origin,warning);
                    } else if(!quick&&w.isClientSide){
                        mineral=floor.getBlock().getName().getString()+" · "+String.format(Locale.ROOT,"%.1f",1200d*deposit.seam.count/per)+" 件/分";
                    }
                }else warning="钻头下方缺少资源点";
            }
            if(design.drill() && !seam(floor) && !player.isCreative())errors.put(origin,"钻头下方需要露天资源点");
            else if(!firm(w,base,floor)&&!(design.key.equals("quench")&&molten(floor)))
                errors.put(origin,"请把机器放在坚固的地面上");
        }
        var ctx=CollisionContext.of(player);
        for(var entry:states.entrySet()) {
            if(quick&&!errors.isEmpty())return;
            BlockPos p=entry.getKey();
            if(!known(w,p)) {errors.put(p,"超出建造高度或区块未加载");continue;}
            var before=w.getBlockState(p);
            if(enforce) {
                if(!ClaimAccess.canEdit(player,p)){errors.put(p,"有些位置你没权限，请换到本队领地或无人地区");continue;}
                if(w instanceof ServerLevel && !ClaimAccess.canLink(player,origin,p)) {
                    errors.put(p,"机器只能放在本队领地或无人地区");continue;
                }
            }
            boolean water=design.drill()&&before.getFluidState().is(Fluids.WATER)&&before.getFluidState().isSource();
            if(before.hasBlockEntity()||!before.canBeReplaced()||(!water&&!before.getFluidState().isEmpty())){
                errors.put(p,"机器和已有方块重叠，请清掉或换个位置");continue;
            }
            if(water)entry.setValue(entry.getValue().setValue(Mill.WET,true));
            if(!w.isUnobstructed(entry.getValue(),p,ctx)) {
                errors.put(p,"有玩家或生物挡住了位置");continue;
            }
            if(!quick && p.getY()==origin.getY()&&!p.equals(origin)) {
                BlockPos under=p.below();
                if(known(w,under)&&!firm(w,under,w.getBlockState(under)))overhang++;
            }
        }
    }
    public static boolean printable(Player player,String key,BlockPos origin,Direction face) {
        return printable(player,key,origin,face,false);
    }
    public static boolean printable(Player player,String key,BlockPos origin,Direction face,boolean mirrored) {
        if(face==null||!face.getAxis().isHorizontal()||!Mill.supports(key))return false;
        var plan=new MillPlan(Mill.DESIGNS.get(key),origin,face,mirrored,"");
        plan.check(player,true,true);
        return plan.clear();
    }
    static MillPlan resolve(BlockPlaceContext click,String key) {
        var design=Mill.DESIGNS.get(key);
        Player player=Objects.requireNonNull(click.getPlayer());
        Level level=player.level();
        BlockPos target=click.getClickedPos();
        // A printed component owns both fields. Old plans only set facing,
        // so a remembered mirror must never leak into an old blueprint.
        var properties=click.getItemInHand().getOrDefault(DataComponents.BLOCK_STATE,BlockItemStateProperties.EMPTY);
        boolean pinned=properties.properties().containsKey("facing");
        Direction face;
        boolean mirrored;
        if(pinned) {
            var saved=properties.apply(design.block().defaultBlockState());
            face=Mill.facing(saved);
            mirrored=Mill.mirrored(saved);
        } else {
            face=Mill.turn(click.getHorizontalDirection().getOpposite(),MillControls.turns(player,key));
            mirrored=MillControls.mirrored(player,key);
        }
        if(!pinned&&key.equals("quench")&&known(level,target)&&molten(level.getBlockState(target)))target=target.above();
        var original=new MillPlan(design,target,face,mirrored,"");
        if(!player.isShiftKeyDown()&&!pinned) {
            List<Suggestion> proposals=new ArrayList<>();
            for(int y=-1;y<=1;y++)for(int x=-2;x<=2;x++)for(int z=-2;z<=2;z++) {
                int dist=Math.abs(x)+Math.abs(z)+Math.abs(y)*2;
                if(dist>2)continue;
                BlockPos at=target.offset(x,y,z);
                if(!known(level,at)||!known(level,at.below())||!player.canInteractWithBlock(at,1.5))continue;
                var guess=suggest(design,level,at,face,mirrored,dist);
                if(guess!=null)proposals.add(guess);
            }
            proposals.sort(Comparator.comparingInt(Suggestion::weight).reversed());
            for(Suggestion prop:proposals) {
                var plan=new MillPlan(design,prop.pos,face,mirrored,prop.note);
                plan.check(player,false,true);
                if(plan.clear()) {
                    plan.check(player,true,false);
                    return plan;
                }
            }
        }
        original.check(player,true,false);
        return original;
    }
    private record Suggestion(BlockPos pos,int weight,String note) {}
    /** The face belongs to the adjacent link. Mill outlets are passive:
     * only a link that pulls from this face can empty one. */
    static boolean lineContact(BlockState link,BlockState otherHalf,Direction toMill,String role) {
        boolean liquid=role.startsWith("fluid_"),out=role.endsWith("_out");
        if(BeltSlope.rise(link)!=0) {
            if(liquid || otherHalf==null || !BeltSlope.port(link,toMill,!out))return false;
            return BeltSlope.isCap(link)?BeltSlope.paired(otherHalf,link):BeltSlope.paired(link,otherHalf);
        }
        if(!(link.getBlock() instanceof LineBlock line) || line.wet!=liquid)return false;
        Direction front=link.getValue(LineBlock.FACE);
        var flow=LinePreviewFlow.of(line.key);
        if(flow!=null)return flow.socket(front,toMill,role)==LinePreviewFlow.Conflict.NONE;
        // A depot's send/receive mode lives only on the server. It cannot
        // redirect a placement based on information absent from the preview.
        if(line.depot)return false;
        return out?!line.pump && front.getOpposite()==toMill:front==toMill;
    }
    static boolean powerContact(String machine,String neighbor,BlockState link,Direction side) {
        return switch(neighbor) {
            case "line_tap","resonant_tap"->link.getValue(BlockStateProperties.FACING)==side;
            case "accumulator","matrix_bank"->true;
            case "hearth_generator","wind_rotor","solar_array"->!machine.equals("fuel_turbine")&&!machine.equals("fusion_core");
            default->false;
        };
    }
    private static Suggestion suggest(Mill.Design d,Level w,BlockPos base,Direction f,boolean mirrored,int distance) {
        int score=0;
        String note="";
        BlockPos below=base.below();
        var floor=w.getBlockState(below);
        if(d.drill()) {
            if(!seam(floor))return null;
            score=2000;note="已对准资源点";
        }
        if(d.key.equals("quench")&&molten(floor)){score=1900;note="已对准熔岩";}
        if(score==0&&!firm(w,below,floor))return null;
        for(var c:d.ports) {
            Direction dir=Mill.turn(c.face,Mill.rotation(f,mirrored));
            BlockPos mouth=d.at(base,f,c,mirrored).relative(dir);
            if(!known(w,mouth))continue;
            var near=w.getBlockState(mouth);
            boolean power=c.role.equals("power");
            if(power) {
                if(near.isAir())continue;
                var id=BuiltInRegistries.BLOCK.getKey(near.getBlock());
                if(!id.getNamespace().equals("frontier"))continue;
                if(powerContact(d.key,id.getPath(),near,dir)){score+=110;if(note.isEmpty())note="电力接口已对上";}
                continue;
            }
            boolean liquid=c.role.startsWith("fluid");
            boolean out=c.role.endsWith("out");
            BlockState mate=null;
            if(BeltSlope.rise(near)!=0) {
                var other=BeltSlope.isCap(near)?mouth.below():mouth.above();
                if(!known(w,other))continue;
                mate=w.getBlockState(other);
            }
            if(lineContact(near,mate,dir.getOpposite(),c.role)) {
                score+=c.lane==0?160:145;
                if(note.isEmpty()||note.equals("电力接口已对上"))note=liquid?"管道已对齐":"传送带已对齐";
            }else if(near.isAir()&&!liquid&&c.lane==0) {
                // One belt or an accessible three-cell service aisle, never a direct
                // inventory-to-inventory connection pretending to be a conveyor.
                for(int span:new int[]{1,3}) {
                    BlockPos far=mouth.relative(dir,span);
                    if(!known(w,far))continue;
                    var port=Mill.port(far,w.getBlockState(far));
                    if(port!=null && port.face()==dir.getOpposite() && port.role().equals(out?"item_in":"item_out") && port.lane()==0) {
                        score+=span==1?72:48;
                        if(note.isEmpty())note="产线对齐 · 间距 "+span;
                        break;
                    }
                }
            }
        }
        return score==0?null:new Suggestion(base,score-distance*8,note);
    }
}

