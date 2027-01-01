package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.TransferAccess;
import dev.frontier.sky.ClientChunks;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredRegister;

/** A slope is one paid conveyor and one packet. Only its low cell owns the line entity.
 * Endpoint positions are occupied cells, not the positions of neighbouring machines. */
public final class BeltSlope {
    private BeltSlope() {}
    public enum Grade implements StringRepresentable {
        FLAT(0), UP(1), DOWN(-1);
        final int rise;
        Grade(int rise) { this.rise=rise; }
        @Override public String getSerializedName() { return name().toLowerCase(Locale.ROOT); }
    }
    public static final EnumProperty<Grade> SLOPE=EnumProperty.create("slope",Grade.class);
    private static final DeferredRegister.Blocks BLOCKS=DeferredRegister.createBlocks(Industry.ID);
    private static final DeferredBlock<SlopeCapBlock> CAP=BLOCKS.register("belt_slope_cap",SlopeCapBlock::new);

    public static void init(IEventBus bus) {
        BLOCKS.register(bus);
        bus.addListener(BeltSlope::ports);
        NeoForge.EVENT_BUS.addListener(SlopePlacement::place);
        NeoForge.EVENT_BUS.addListener(SlopeRecovery::protect);
    }
    private static void ports(RegisterCapabilitiesEvent event) {
        event.registerBlock(Capabilities.ItemHandler.BLOCK,(level,pos,state,be,side)->{
            var line=owner(level,pos,state);
            return line==null ? null : TransferAccess.items(line,pos,side,line.items(side,true));
        },CAP.get());
    }

    public static boolean isCap(BlockState s) { return s.getBlock() instanceof SlopeCapBlock; }
    public static int rise(BlockState s) {
        if (!s.hasProperty(SLOPE)) return 0;
        if (!isCap(s) && s.getValue(LineBlock.FACE).getAxis().isVertical()) return 0;
        return s.getValue(SLOPE).rise;
    }
    public static BlockState withRise(BlockState state,int rise) {
        if (rise!=0 && !state.getValue(LineBlock.FACE).getAxis().isHorizontal()) throw new IllegalArgumentException("Vertical slope");
        return state.setValue(SLOPE,switch(rise) {
            case 1 -> Grade.UP;
            case -1 -> Grade.DOWN;
            case 0 -> Grade.FLAT;
            default -> throw new IllegalArgumentException("Grade "+rise);
        });
    }
    public static BlockPos root(BlockPos pos,BlockState state) { return isCap(state) ? pos.below() : pos; }
    public static BlockPos input(BlockPos root,BlockState state) { return rise(state)<0 ? root.above() : root; }
    public static BlockPos output(BlockPos root,BlockState state) { return rise(state)>0 ? root.above() : root; }
    public static BlockState cap(BlockState state) {
        return CAP.get().defaultBlockState().setValue(SlopeCapBlock.FACE,state.getValue(LineBlock.FACE))
            .setValue(SLOPE,state.getValue(SLOPE));
    }
    public static boolean paired(BlockState lower,BlockState upper) {
        return lower.getBlock() instanceof BeltBlock && rise(lower)!=0 && isCap(upper)
            && lower.getValue(SLOPE)==upper.getValue(SLOPE)
            && lower.getValue(LineBlock.FACE)==upper.getValue(SlopeCapBlock.FACE);
    }
    static LineEntity owner(Level w,BlockPos upper,BlockState state) {
        var base=upper.below();
        return ClientChunks.loaded(w,base) && paired(w.getBlockState(base),state)
            && w.getBlockEntity(base) instanceof LineEntity line && !line.isRemoved() ? line : null;
    }
    static boolean editable(Player p,BlockPos root) {
        return ClaimAccess.canEdit(p,root) && ClaimAccess.canEdit(p,root.above());
    }
    static boolean loaded(Level level,BlockPos p) {
        return level instanceof ServerLevel w ? w.getChunkSource().getChunkNow(p.getX()>>4,p.getZ()>>4)!=null
            : ClientChunks.loaded(level,p);
    }
    // A block update on the edge must not request a missing chunk.
    static boolean surrounded(Level w,BlockPos p) {
        int x=p.getX()&15,z=p.getZ()&15;
        int dx=x==0 ? -1 : x==15 ? 1 : 0, dz=z==0 ? -1 : z==15 ? 1 : 0;
        return loaded(w,p) && (dx==0 || loaded(w,p.offset(dx,0,0))) && (dz==0 || loaded(w,p.offset(0,0,dz)))
            && (dx==0 || dz==0 || loaded(w,p.offset(dx,0,dz)));
    }
    static boolean signalAreaLoaded(ServerLevel w,BlockPos p) {
        // Weak power can inspect one more neighbour behind an adjacent conductor.
        int x=p.getX()&15,z=p.getZ()&15;
        if (x>=2 && x<14 && z>=2 && z<14) return true;
        int dx=x<2 ? -2 : x>=14 ? 2 : 0,dz=z<2 ? -2 : z>=14 ? 2 : 0;
        return (dx==0 || loaded(w,p.offset(dx,0,0))) && (dz==0 || loaded(w,p.offset(0,0,dz)))
            && (dx==0 || dz==0 || loaded(w,p.offset(dx,0,dz)));
    }
    // On a slope the upper half is a real sided port. No vertical access through the deck.
    public static boolean port(BlockState cell,Direction side,boolean outbound) {
        int grade=rise(cell);
        if (grade==0) return false;
        var direction=cell.getValue(isCap(cell) ? SlopeCapBlock.FACE : LineBlock.FACE);
        return side==(outbound ? direction : direction.getOpposite()) && isCap(cell)==(outbound ? grade>0 : grade<0);
    }

    // Cache the eight clips. Collision and outline are derived from the same sloping deck.
    private static final class Clips {
        static final VoxelShape[][] SHAPES=new VoxelShape[4][2];
        static {
            for (var d : Direction.Plane.HORIZONTAL) {
                for (int half=0;half<2;half++) SHAPES[d.get2DDataValue()][half]=build(d,half);
            }
        }
        static VoxelShape build(Direction high,int half) {
            VoxelShape shape=Shapes.empty();
            for (int i=0;i<16;i++) {
                int low=Math.max(0,i-16*half), top=Math.min(16,i+7-16*half);
                if (low>=top) continue;
                int t=high.getAxisDirection()==Direction.AxisDirection.POSITIVE ? i : 15-i;
                shape=Shapes.or(shape,high.getAxis()==Direction.Axis.X
                    ? Block.box(t,low,0,t+1,top,16) : Block.box(0,low,t,16,top,t+1));
            }
            return shape.optimize();
        }
    }
    static VoxelShape shape(BlockState s) {
        boolean upper=isCap(s);
        var face=s.getValue(upper ? SlopeCapBlock.FACE : LineBlock.FACE);
        var high=rise(s)>0 ? face : face.getOpposite();
        return Clips.SHAPES[high.get2DDataValue()][upper ? 1 : 0];
    }
}
