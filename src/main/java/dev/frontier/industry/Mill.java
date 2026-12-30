package dev.frontier.industry;

import com.google.gson.Gson;
import dev.frontier.grid.ClaimAccess;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.phys.shapes.*;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.BlockEvent;
import net.neoforged.neoforge.registries.*;

/**
 * One controller, one item, one paid operation. Every occupied voxel cell
 * retains its own orientation and offset in chunk data. No proxy entities,
 * id maps in SavedData, chunk loads, or block entity tickers on the housing.
 */
public final class Mill {
    private Mill() {}
    public static final BooleanProperty ASSEMBLED = BooleanProperty.create("assembled");
    static final DirectionProperty FACE = BlockStateProperties.HORIZONTAL_FACING;
    static final BooleanProperty LIT = BlockStateProperties.LIT;
    static final BooleanProperty WET = BlockStateProperties.WATERLOGGED;
    public record Port(BlockPos pos, Direction face, String role, int lane) {}
    static final class Motion {
        String model, far, axis, kind;
        float[] origin, pivot;
        float amplitude, period, phase, torque;
        float[] pulse;
        boolean emissive, activeOnly, idleOnly;
    }
    static final class Cell {
        int x,y,z,lane;
        double[][] boxes;
        String role,side;
        transient int index;
        transient Direction face;
        transient BlockPos[] offsets;
        transient VoxelShape[] volumes;
        void init(Cell core, int index) {
            this.index=index;
            face=side==null?null:Objects.requireNonNull(Direction.byName(side));
            offsets=new BlockPos[4];
            volumes=new VoxelShape[4];
            for(int i=0;i<4;i++) {
                offsets[i]=turn(x-core.x,y-core.y,z-core.z,i);
                var parts=new VoxelShape[boxes.length];
                for(int j=0;j<boxes.length;j++) {
                    double[] b=boxes[j];
                    double x1=b[0],z1=b[2],x2=b[3],z2=b[5];
                    for(int k=0;k<i;k++) {
                        double oldX1=x1,oldX2=x2,oldZ1=z1;
                        x1=16-z2; z1=oldX1; x2=16-oldZ1; z2=oldX2;
                    }
                    parts[j]=Block.box(x1,b[1],z1,x2,b[4],z2);
                }
                volumes[i]=parts.length==0?Shapes.block():parts.length==1?parts[0]:Shapes.or(Shapes.empty(),parts);
            }
        }
    }
    static final class Design {
        String key;
        int w,d,h;
        Cell[] cells;
        Motion[] motion;
        transient Cell core,control;
        transient Cell[] ports;
        transient DeferredBlock<MillShell> shell;
        void init() {
            core=cells[0];
            for(int i=0;i<cells.length;i++) cells[i].init(core,i);
            control=Arrays.stream(cells).filter(c->c.y==0&&c.z==0&&c.x==w/2+1&&c.role==null).findFirst().orElseThrow();
            ports=Arrays.stream(cells).filter(c->c.role!=null).toArray(Cell[]::new);
        }
        Block block() { return BuiltInRegistries.BLOCK.get(Industry.id(key)); }
        boolean drill() { return key.endsWith("drill"); }
        boolean matches(BlockState state, Cell at, Direction direction) {
            if(at==core) return state.is(block()) && formed(state) && facing(state)==direction;
            return state.is(shell.get()) && shell.get().cell(state)==at && facing(state)==direction;
        }
        BlockState state(Cell at, Direction face, boolean lit) {
            if(at==core) {
                BlockState s=block().defaultBlockState().setValue(ASSEMBLED,true).setValue(LIT,lit);
                return s.setValue(s.hasProperty(FACE)?FACE:BlockStateProperties.FACING,face);
            }
            return shell.get().part(at.index-1,face);
        }
        BlockPos at(BlockPos anchor, Direction face, Cell c) {return anchor.offset(c.offsets[rotation(face)]);}
    }
    private static Map<String,Design> read() {
        var all=new LinkedHashMap<String,Design>();
        try(var in=new InputStreamReader(Objects.requireNonNull(Mill.class.getResourceAsStream("/frontier/works.json")),StandardCharsets.UTF_8)){
            for(Design d:new Gson().fromJson(in,Design[].class)) {
                d.init();
                if(all.put(d.key,d)!=null)throw new IllegalStateException(d.key);
            }
        }catch(IOException error){throw new UncheckedIOException(error);}
        return Collections.unmodifiableMap(all);
    }
    static final Map<String,Design> DESIGNS=read();
    static void init(DeferredRegister.Blocks registry,IEventBus bus) {
        for(Design d:DESIGNS.values()) d.shell=registry.register(d.key+"_shell",()->MillShell.create(d));
        bus.addListener(MillPorts::register);
        MillControls.init(bus);
        NeoForge.EVENT_BUS.addListener(Mill::guard);
    }
    public static boolean supports(String key){return DESIGNS.containsKey(key);}
    public static String key(BlockState state) {
        if(state.getBlock() instanceof MillShell s)return s.design.key;
        var id=BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id.getNamespace().equals("frontier") && supports(id.getPath())?id.getPath():"";
    }
    static Design design(BlockState state) {
        return state.getBlock() instanceof MillShell s?s.design:DESIGNS.get(key(state));
    }
    public static boolean formed(BlockState state) {
        return state.getBlock() instanceof MillShell || state.hasProperty(ASSEMBLED) && state.getValue(ASSEMBLED);
    }
    public static Direction facing(BlockState state) {
        if(state.hasProperty(FACE))return state.getValue(FACE);
        if(state.hasProperty(BlockStateProperties.FACING)) {
            Direction f=state.getValue(BlockStateProperties.FACING);
            if(f.getAxis().isHorizontal())return f;
        }
        return Direction.NORTH;
    }
    static int rotation(Direction face) {
        return switch(face){case EAST->1;case SOUTH->2;case WEST->3;default->0;};
    }
    static Direction turn(Direction dir,int n) {
        return switch(n&3){case 1->dir.getClockWise();case 2->dir.getOpposite();case 3->dir.getCounterClockWise();default->dir;};
    }
    static BlockPos turn(int x,int y,int z,int n) {
        return switch(n&3){case 1->new BlockPos(-z,y,x);case 2->new BlockPos(-x,y,-z);case 3->new BlockPos(z,y,-x);default->new BlockPos(x,y,z);};
    }
    public static BlockPos at(String key,BlockPos anchor,Direction face,int x,int y,int z) {
        Cell c=DESIGNS.get(key).core;
        return anchor.offset(turn(x-c.x,y-c.y,z-c.z,rotation(face)));
    }
    public static BlockPos anchor(BlockPos p,BlockState s) {
        if(s.getBlock() instanceof MillShell shell)return p.subtract(shell.cell(s).offsets[rotation(facing(s))]);
        return p;
    }
    public static List<Port> ports(String key,BlockPos anchor,Direction face) {
        var d=DESIGNS.get(key);
        if(d==null)return List.of();
        var result=new ArrayList<Port>(d.ports.length);
        for(Cell c:d.ports)result.add(new Port(d.at(anchor,face,c),turn(c.face,rotation(face)),c.role,c.lane));
        return result;
    }
    public static boolean control(BlockState s) {
        return s.getBlock() instanceof MillShell shell && shell.cell(s)==shell.design.control;
    }
    public static Port port(BlockPos p,BlockState s) {
        if(!formed(s))return null;
        Design d=design(s);
        if(d==null)return null;
        Cell c=s.getBlock() instanceof MillShell shell?shell.cell(s):d.core;
        return c.role==null?null:new Port(p,turn(c.face,rotation(facing(s))),c.role,c.lane);
    }
    public static Map<BlockPos,BlockState> states(String key,BlockPos anchor,Direction face,boolean lit) {
        var d=DESIGNS.get(key);
        if(d==null || !face.getAxis().isHorizontal())return Map.of();
        Map<BlockPos,BlockState> result=new LinkedHashMap<>();
        for(Cell c:d.cells)result.put(d.at(anchor,face,c),d.state(c,face,lit));
        return result;
    }
    public static VoxelShape shape(BlockState state) {
        Design d=design(state);
        if(d==null)return Shapes.block();
        Cell c=state.getBlock() instanceof MillShell shell?shell.cell(state):d.core;
        return c.volumes[rotation(facing(state))];
    }
    public static String portLabel(Port p) {
        return switch(p.role()) {
            case "power"->"电力";
            case "item_in"->"进料 "+(p.lane()+1);
            case "item_out"->p.lane()==0?"出料":"副产物";
            case "fluid_in"->"进液";
            case "fluid_out"->"出液";
            default->"机身";
        };
    }
    public static boolean complete(Level world,BlockPos a,BlockState s) {
        if(!formed(s)||s.getBlock() instanceof MillShell)return false;
        var d=design(s);
        if(d==null)return false;
        Direction front=facing(s);
        for(var c:d.cells){
            var p=d.at(a,front,c);
            if(!world.hasChunkAt(p)||!d.matches(world.getBlockState(p),c,front))return false;
        }
        return true;
    }
    public static net.minecraft.world.phys.AABB bounds(String key,BlockPos pos,Direction face) {
        var d=DESIGNS.get(key);
        return net.minecraft.world.phys.AABB.encapsulatingFullBlocks(at(key,pos,face,0,0,0),at(key,pos,face,d.w-1,d.h-1,d.d-1));
    }
    public static boolean near(Player p, BlockPos pos, BlockState s, double margin) {
        if(p.canInteractWithBlock(pos,margin))return true;
        if(!formed(s))return false;
        var d=design(s);
        if(d!=null)for(Cell c:d.cells)if(p.canInteractWithBlock(d.at(pos,facing(s),c),1.5))return true;
        return false;
    }
    public static boolean permits(Player p,BlockPos pos,BlockState s) {
        if(!ClaimAccess.canEdit(p,pos))return false;
        if(!formed(s))return true;
        Design d=design(s);
        if(d==null)return false;
        BlockPos origin=anchor(pos,s);
        for(Cell c:d.cells) {
            BlockPos at=d.at(origin,facing(s),c);
            if(!ClaimAccess.canEdit(p,at))return false;
        }
        return true;
    }
    private static void guard(BlockEvent.BreakEvent e) {
        if(!(e.getPlayer() instanceof ServerPlayer player) || !formed(e.getState()))return;
        BlockState s=e.getState();
        if(!permits(player,e.getPos(),s)) {
            e.setCanceled(true);
            player.displayClientMessage(Component.literal("§c整机需要全部加载，并有权拆除每一部分。"),true);
            return;
        }
        if(!player.isCreative()&&!player.isShiftKeyDown() &&
                player.level().getBlockEntity(anchor(e.getPos(),s)) instanceof PlantEntity plant && plant.storedLiquid()>0) {
            e.setCanceled(true);
            player.displayClientMessage(Component.literal("§e还有 "+plant.storedLiquid()+" mB 液体。请先回收，或潜行拆除并丢弃余液。"),true);
        }
    }
    private static final ThreadLocal<BlockPos> REMOVING=new ThreadLocal<>();
    public static void disassemble(BlockState old,Level world,BlockPos pos,BlockState next) {
        if(!formed(old)||world.isClientSide||world.restoringBlockSnapshots||old.is(next.getBlock()))return;
        Design d=design(old);
        if(d==null)return;
        BlockPos origin=anchor(pos,old), previous=REMOVING.get();
        if(origin.equals(previous)||!world.hasChunkAt(origin))return;
        Direction face=facing(old);
        if(!pos.equals(origin) && !d.matches(world.getBlockState(origin),d.core,face))return;
        REMOVING.set(origin);
        try {
            for(Cell c:d.cells) {
                BlockPos p=d.at(origin,face,c);
                if(pos.equals(p)||!world.hasChunkAt(p))continue;
                BlockState part=world.getBlockState(p);
                if(d.matches(part,c,face))world.removeBlock(p,false);
            }
        } finally {
            if(previous==null)REMOVING.remove();else REMOVING.set(previous);
        }
    }
}
