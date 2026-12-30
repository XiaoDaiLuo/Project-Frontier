package dev.frontier.field;

import dev.frontier.sky.ClientChunks;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.industry.Mill;
import dev.frontier.industry.BeltSlope;
import dev.frontier.bridge.BuildSupply;
import dev.frontier.industry.FreightContainer;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.neoforged.neoforge.capabilities.Capabilities;

/** Bounded route preview shared with the server. Only known simple, single-cell
 * construction blocks and passive links can be introduced by a route. */
final class Routing {
    private Routing() {}
    private static final Set<String> FRAMES = Set.of("foundation","steel_deck","girder","gantry","grating",
        "stripe_tile","panel","panel_window","factory_lamp");
    private static final Set<String> BELTS = Set.of("belt","fast_belt","express_belt");
    private static final Set<String> WET = Set.of("pipe","tank","pump","manifold");
    private static final Set<String> DRY = Set.of("belt","fast_belt","express_belt","splitter","merger","sorter","depot","meter");
    // These plants consume fluids but no process in the catalog produces any.
    private static final Set<String> LIQUID_INPUT_ONLY = Set.of("weaver","collider","uplink","quench");

    record Material(Block block, String key, boolean flow, boolean wet) {}
    enum Flag { READY, SHORT, MATCH, BAD }
    record Cell(BlockPos pos, BlockState state, Direction dir, Flag flag) {}
    record Plan(Material material, RoutePath.Pin start, RoutePath.Pin end, RoutePath.Path path, List<Cell> cells, int needed, int available,
                int matched, int blocked, String error, BlockPos firstBad, RouterItem.Mark mark) {
        boolean canBuild() { return error==null && needed<=available && blocked==0; }
        boolean current(ServerPlayer player) {
            return Objects.equals(mark,RouterItem.mark(player.getMainHandItem()))
                && (mark==null || mark.issue(player,material)==null);
        }
    }

    static String id(Block b) {
        var key=BuiltInRegistries.BLOCK.getKey(b);
        return key.getNamespace().equals("frontier") ? key.getPath() : "";
    }
    static Material selected(Player player) {
        var sample=player.getOffhandItem();
        if (!Construction.plain(sample) || !(sample.getItem() instanceof BlockItem bi)) return null;
        Block block=bi.getBlock();
        String name=id(block);
        if (FRAMES.contains(name)) return new Material(block,name,false,false);
        if (BELTS.contains(name) || name.equals("pipe")) return new Material(block,name,true,name.equals("pipe"));
        return null;
    }
    static boolean open(BlockState state) {
        return !state.hasBlockEntity() && (state.isAir() || state.is(Blocks.SHORT_GRASS) || state.is(Blocks.FERN)
            || state.is(Blocks.WATER) || state.is(Blocks.SNOW) && state.canBeReplaced());
    }

    static RoutePath.Pin pin(Player player, Material material, BlockPos hit, Direction face) {
        if (!loaded(player.level(),hit)) return new RoutePath.Pin(hit,null);
        BlockState base=player.level().getBlockState(hit);
        if (BELTS.contains(material.key()) && BeltSlope.isCap(base)
                && player.level().getBlockState(hit.below()).is(material.block())) return new RoutePath.Pin(hit.below(),null);
        if (open(base) || material.flow() && base.is(material.block())) return new RoutePath.Pin(hit,null);
        return new RoutePath.Pin(hit.relative(face), material.flow() && (base.hasBlockEntity() || Mill.formed(base) || BeltSlope.isCap(base)) ? face : null);
    }

    private static boolean loaded(Level level, BlockPos pos) {
        return level instanceof ServerLevel server ?
            server.getChunkSource().getChunkNow(pos.getX()>>4,pos.getZ()>>4)!=null : ClientChunks.loaded(level,pos);
    }

    /** Neighbour notification and shape propagation must not synchronously load the
     * next chunk on a long diagonal through a gap between player loading circles. */
    static boolean surrounded(Level level, BlockPos pos) {
        int x=pos.getX()&15, z=pos.getZ()&15;
        if (x>0 && x<15 && z>0 && z<15) return true;
        int dx=x==0 ? -1 : x==15 ? 1 : 0;
        int dz=z==0 ? -1 : z==15 ? 1 : 0;
        return (dx==0 || loaded(level,pos.offset(dx,0,0))) && (dz==0 || loaded(level,pos.offset(0,0,dz)))
            && (dx==0 || dz==0 || loaded(level,pos.offset(dx,0,dz)));
    }
    static String permission(Player player, BlockPos pos) {
        Level world=player.level();
        if (world.isOutsideBuildHeight(pos) || !world.getWorldBorder().isWithinBounds(pos)) return "bounds";
        if (!loaded(world,pos) || !surrounded(world,pos)) return "unloaded";
        if (!ClaimAccess.canEdit(player,pos) || !player.mayUseItemAt(pos,Direction.UP,player.getOffhandItem())) return "claim";
        return null;
    }
    static boolean linked(Level level, BlockPos a, BlockPos b) {
        return !(level instanceof ServerLevel server) || ClaimAccess.sameClaim(server,a,b);
    }
    /** Junctions push through their output arms and cannot receive there.
     * Match LineEntity.canReceive/branch for all six headings, including the
     * fixed east/west arms of vertical junctions. */
    static String lineIssue(String id, Direction face, Direction side, boolean source) {
        // A downward pipe would replace the still water this pump requires.
        if (id.equals("pump")) return source && face!=Direction.DOWN && side==face ? null : "port";
        Direction right=face.getAxis().isHorizontal() ? face.getClockWise() : Direction.EAST;
        boolean arm=side==right || side==right.getOpposite();
        boolean outlet=side==face || (id.equals("splitter") || id.equals("manifold")) && arm
                || id.equals("sorter") && side==right;
        if (source) return outlet ? null : "port";
        if (side==face) return "port";
        if ((id.equals("meter") || id.equals("manifold")) && face!=side.getOpposite()) return "straight";
        return outlet ? "port" : null;
    }
    static String hostIssue(Player p, RoutePath.Pin pin, Material m, boolean source) {
        BlockPos host=pin.host();
        if (host==null) return null;
        Level level=p.level();
        if (!loaded(level,host) || !surrounded(level,host)) return "unloaded";
        if (!ClaimAccess.canEdit(p,host) || !linked(level,host,pin.pos())) return "claim";
        BlockState state=level.getBlockState(host);
        if (!m.flow()) return "port";
        if (BeltSlope.rise(state)!=0) {
            var root=BeltSlope.root(host,state);
            if (m.wet() || !BeltSlope.port(state,pin.port(),source)
                    || !BeltSlope.paired(level.getBlockState(root),level.getBlockState(root.above()))) return "port";
            return ClaimAccess.canEdit(p,root) && ClaimAccess.canEdit(p,root.above()) ? null : "claim";
        }
        // Every hatch is a physical endpoint, including the un-ticked shell
        // blocks. A slot may be temporarily full or asleep, but its role,
        // outward normal and medium are permanent, also for secondary lanes.
        if (Mill.formed(state)) {
            var hatch=Mill.port(host,state);
            if (hatch==null || hatch.face()!=pin.port()) return "port";
            String role=m.wet()?(source?"fluid_out":"fluid_in"):(source?"item_out":"item_in");
            if (!role.equals(hatch.role())) return "port";
            BlockPos controller=Mill.anchor(host,state);
            if (!loaded(level,controller)) return "unloaded";
            if (!linked(level,host,controller) || !Mill.permits(p,host,state)) return "claim";
            BlockState core=level.getBlockState(controller);
            if (!Mill.key(state).equals(Mill.key(core)) || Mill.facing(state)!=Mill.facing(core)
                    || !Mill.complete(level,controller,core)) return "port";
            return null;
        }
        // A shell cell has no inventory of its own. Both the preview and the
        // server use the same footprint check without exposing stock to clients.
        if (state.getBlock() instanceof FreightContainer) {
            if (m.wet()) return "port";
            var origin=FreightContainer.origin(host,state);
            if (!FreightContainer.assembled(level,origin,state)) return "port";
            return FreightContainer.permits(p,origin,state) ? null : "claim";
        }
        if (!state.hasBlockEntity()) return "port";
        BlockPos other=ClaimAccess.remoteChestHalf(host,state);
        if (other!=null) {
            if (!loaded(level,other)) return "unloaded";
            if (!linked(level,host,other) || !ClaimAccess.canEdit(p,other)) return "claim";
            var mate=level.getBlockState(other);
            if (!mate.is(state.getBlock()) || !host.equals(ClaimAccess.remoteChestHalf(other,mate))) return "port";
        }
        String id=id(state.getBlock());
        boolean wet=WET.contains(id), dry=DRY.contains(id);
        if (wet && !m.wet() || dry && m.wet()) return "port";
        if (wet || dry) {
            if (!state.hasProperty(BlockStateProperties.FACING)) return "port";
            return lineIssue(id,state.getValue(BlockStateProperties.FACING),pin.port(),source);
        }
        // A handler may still exist on a consume-only machine. Ignore transient
        // conditions such as stock, redstone, filters and current recipe locks.
        if (state.getBlock() instanceof DrillBlock && (!source || m.wet())) return "port";
        if (source && (id.equals("dispatch_board") || m.wet() && LIQUID_INPUT_ONLY.contains(id)
                || id.equals("fuel_turbine") || id.equals("fusion_core"))) return "port";
        // The workshop can be wired before switching a dock to unload.
        if (id.equals("rail_dock") && (m.wet() || pin.port()==Direction.UP)) return "port";
        boolean present = m.wet()
            ? level.getCapability(Capabilities.FluidHandler.BLOCK,host,pin.port()) != null
            : level.getCapability(Capabilities.ItemHandler.BLOCK,host,pin.port()) != null;
        return present ? null : "port";
    }
    static String checkStart(Player p, RoutePath.Pin pin, Material material) {
        String issue=permission(p,pin.pos());
        if (issue!=null) return issue;
        issue=hostIssue(p,pin,material,true);
        if (issue!=null) return issue;
        BlockState actual=p.level().getBlockState(pin.pos());
        if (BELTS.contains(material.key()) && BeltSlope.isCap(actual))
            return p.level().getBlockState(pin.pos().below()).is(material.block()) ? null : "obstacle";
        return open(actual) || actual.is(material.block()) ? null : "obstacle";
    }
    static int available(Player player, Material material) {
        return BuildSupply.available(player,material.block().asItem());
    }

    /** Preserve existing links, including any connection state or inventory they hold. */
    private static boolean aligned(BlockState actual, Direction out) {
        if (actual.hasProperty(BlockStateProperties.FACING)) return actual.getValue(BlockStateProperties.FACING)==out;
        if (actual.hasProperty(BlockStateProperties.AXIS)) return actual.getValue(BlockStateProperties.AXIS)==out.getAxis();
        return true;
    }

    private static Direction linkOutput(Level level, Material m, RoutePath.Pin pin) {
        if(!m.flow() || pin.port()!=null || !loaded(level,pin.pos())) return null;
        BlockState state=level.getBlockState(pin.pos());
        return state.is(m.block()) ? state.getValue(BlockStateProperties.FACING) : null;
    }
    private static RoutePath.Step fixed(Level level,Material m,RoutePath.Pin pin) {
        if (!loaded(level,pin.pos())) return null;
        BlockPos root=BeltSlope.root(pin.pos(),level.getBlockState(pin.pos()));
        BlockState state=level.getBlockState(root);
        if (!state.is(m.block())) return null;
        return new RoutePath.Step(root,state.getValue(BlockStateProperties.FACING),BeltSlope.rise(state));
    }
    static RoutePath.Path path(Player player, Material m, RoutePath.Pin start, RoutePath.Pin end, int order) {
        // A held use key fires repeatedly on the same support, including after
        // the interaction cooldown. Keep that mark; do not spend a single link.
        if(start.equals(end)) return new RoutePath.Path(List.of(),1,0,"","same");
        Level level=player.level();
        if (BELTS.contains(m.key()))
            return RoutePath.belts(start,end,order,player.getDirection(),fixed(level,m,start),fixed(level,m,end));
        return RoutePath.between(start,end,order,player.getDirection(),linkOutput(level,m,start),linkOutput(level,m,end));
    }
    static Plan plan(Player player, Material m, RoutePath.Pin start, RoutePath.Pin end, int order) {
        Level level=player.level();
        RoutePath.Path path=path(player,m,start,end,order);
        var mark=RouterItem.mark(player.getMainHandItem());
        if (mark!=null && (!mark.pin().equals(start) || mark.turn()!=order || mark.issue(player,m)!=null))
            return new Plan(m,start,end,path,List.of(),0,0,0,0,"expired",start.pos(),mark);
        int stock=available(player,m);
        if (path.error()!=null) return new Plan(m,start,end,path,List.of(),0,stock,0,0,path.error(),end.pos(),mark);
        List<Cell> cells=new ArrayList<>(path.length());
        int needed=0, matched=0, blocked=0;
        String error=null;
        BlockPos bad=null, prev=null;
        Direction incoming=null;
        var context=CollisionContext.of(player);
        for (int i=0; i<path.length(); ++i) {
            var step=path.steps().get(i);
            BlockPos pos=step.pos();
            Direction out=step.output();
            String issue=permission(player,pos);
            if (issue==null && i==0) issue=hostIssue(player,start,m,true);
            if (issue==null && i==path.length()-1) issue=hostIssue(player,end,m,false);
            if (issue==null && m.flow() && prev!=null && !linked(level,prev,pos)) issue="claim";
            BlockState target=m.block().defaultBlockState();
            if (m.flow()) target=target.setValue(BlockStateProperties.FACING,out);
            if (step.rise()!=0) target=BeltSlope.withRise(target,step.rise());
            if (target.hasProperty(BlockStateProperties.AXIS)) target=target.setValue(BlockStateProperties.AXIS,out.getAxis());
            boolean existing=false;
            if (issue==null) {
                BlockState actual=level.getBlockState(pos);
                if (actual.is(m.block())) {
                    if (aligned(actual,out) && BeltSlope.rise(actual)==step.rise()) {
                        existing=true;
                        target=actual;
                    }
                    else issue="orientation";
                } else if (m.flow() && id(actual.getBlock()).equals(m.wet() ? "manifold" : "meter")) {
                    if (step.rise()==0 && i>0 && i<path.length()-1 && incoming==out && actual.getValue(BlockStateProperties.FACING)==out) {
                        existing=true;
                        target=actual;
                    } else issue="straight";
                } else if (!open(actual) || !target.canSurvive(level,pos) || !level.isUnobstructed(target,pos,context)) {
                    issue="obstacle";
                }
            }
            BlockPos problem=pos;
            if (issue==null && step.rise()!=0) {
                var high=pos.above();
                problem=high;
                issue=permission(player,high);
                if (issue==null) {
                    var actual=level.getBlockState(high);
                    if (existing) {
                        if (!BeltSlope.paired(target,actual)) issue="orientation";
                    } else if (!open(actual) || !level.isUnobstructed(BeltSlope.cap(target),high,context)) issue="obstacle";
                }
            }
            Flag flag;
            if (issue!=null) {
                if (error==null) {error=issue;bad=problem;}
                flag=Flag.BAD; ++blocked;
            } else if (existing) {
                ++matched; flag=Flag.MATCH;
            } else {
                flag=++needed<=stock ? Flag.READY : Flag.SHORT;
            }
            cells.add(new Cell(pos,target,out,flag));
            prev=pos; incoming=out;
        }
        return new Plan(m,start,end,path,cells,needed,stock,matched,blocked,error,bad,mark);
    }
}
