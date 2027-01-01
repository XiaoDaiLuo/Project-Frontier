package dev.frontier.industry;

import java.util.*;
import net.minecraft.core.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.*;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.*;
import net.minecraft.world.phys.AABB;

/** The book and the on-site overlay use the same single-placement units. */
final class Lesson {
    record Part(int x,int y,int z,String key,BlockState state,int step,BlockPos anchor,
                Map<BlockPos,BlockState> body,List<Mill.Port> ports,AABB hull,String stock) {
        boolean large(){return !ports.isEmpty();}
        int rise(){return BeltSlope.rise(state);}
        boolean horizontal(){
            return key.startsWith("rail_dock")||key.startsWith("haul_")||key.equals("trial_bench");
        }
        String material(){
            // Water, lava, deposits and tower segments are never generated block items.
            if(key.equals("water")||key.equals("lava")||key.endsWith("_deposit")||key.equals("pylon_column"))return "";
            var item=state.getBlock().asItem();
            return item==net.minecraft.world.item.Items.AIR?"":BuiltInRegistries.ITEM.getKey(item).toString();
        }
        String label(){
            return switch(key){
                case "iron_deposit"->"普通矿点（如铜）";
                case "water"->"静止水源";case "lava"->"熔岩源";
                case "rail_dock"->"装车台";case "rail_dock_out"->"卸车台";
                default->state.getBlock().getName().getString();
            };
        }
        String cargo(){
            if(stock.isEmpty())return "";
            var id=stock.indexOf(':')<0?Industry.id(stock):ResourceLocation.parse(stock);
            return BuiltInRegistries.ITEM.get(id).getDescription().getString();
        }
        String dimensions(){
            return (int)hull.getXsize()+"×"+(int)hull.getZsize()+"×"+(int)hull.getYsize();
        }
        AABB at(BlockPos origin, Rotation rotation){
            var lo=new BlockPos((int)hull.minX,(int)hull.minY,(int)hull.minZ);
            var hi=new BlockPos((int)hull.maxX-1,(int)hull.maxY-1,(int)hull.maxZ-1);
            return AABB.encapsulatingFullBlocks(origin.offset(lo.rotate(rotation)),origin.offset(hi.rotate(rotation)));
        }
    }
    final String name,icon;
    final List<Part> blocks;
    final List<GuideLayout.Step> steps;
    final List<GuideLayout.Cable> cables;
    final List<Map<BlockPos,BlockState>> routes;
    final boolean mirrored,hasMills;
    private final GuideLayout original;
    private Lesson other;

    static List<Lesson> catalog(){
        return GuideLayout.catalog().stream().map(layout->new Lesson(layout,false)).toList();
    }
    private Lesson(GuideLayout original,boolean mirrored){
        this.original=original;
        this.mirrored=mirrored;
        var design=mirrored?original.reflected():original;
        name=design.name;
        icon=design.icon;
        steps=List.copyOf(design.steps);
        cables=List.copyOf(design.cables);
        blocks=design.parts.stream().map(n->bake(n,design,mirrored)).toList();
        hasMills=blocks.stream().anyMatch(Part::large);
        routes=steps.getFirst().cue()==GuideLayout.Cue.LOW
            ?List.of(route(design,0),route(design,1),route(design,2)):List.of();
    }
    private static Map<BlockPos,BlockState> route(GuideLayout design,int frame){
        var cells=new LinkedHashMap<BlockPos,BlockState>();
        for(var n:design.hillRoute(frame)){
            var state=Industry.LINES.get(n.key()).get().defaultBlockState().setValue(LineBlock.FACE,n.side());
            cells.put(n.pos(),BeltSlope.withRise(state,n.rise()));
        }
        cells.replaceAll((pos,state)->BeltBlock.joints(state,d->cells.getOrDefault(pos.relative(d),Blocks.AIR.defaultBlockState())));
        return cells;
    }
    Lesson version(boolean reflect){
        if(!hasMills||reflect==mirrored)return this;
        if(other==null){
            other=new Lesson(original,reflect);
            other.other=this;
        }
        return other;
    }
    String instructions(int step){
        var body=steps.get(step).body();
        if(!body.contains("{"))return body;
        return body.replace("{rotate}",MillPreview.keyName()).replace("{mirror}",MillPreview.mirrorKeyName())
            .replace("{sneak}",net.minecraft.client.Minecraft.getInstance().options.keyShift.getTranslatedKeyMessage().getString());
    }

    private static Part bake(GuideLayout.Node node,GuideLayout scene,boolean mirrored){
        String key=node.key();
        BlockPos p=node.pos();
        boolean large=Mill.supports(key);
        Map<BlockPos,BlockState> body;
        if(large)body=Mill.states(key,p,node.side(),true,mirrored);
        else {
            var state=single(node,scene);
            // The hidden upper cell occupies space, but still belongs to one belt item.
            body=node.rise()==0?Map.of(p,state):Map.of(p,state,p.above(),BeltSlope.cap(state));
        }
        var ports=large?Mill.ports(key,p,node.side(),mirrored):List.<Mill.Port>of();
        AABB hull=new AABB(p);
        for(BlockPos cell:body.keySet())hull=hull.minmax(new AABB(cell));
        return new Part(p.getX(),p.getY(),p.getZ(),key,body.get(p),node.step(),p,body,ports,hull,node.stock());
    }

    private static BlockState single(GuideLayout.Node node,GuideLayout scene){
        var key=node.key();
        Direction side=node.side();
        String id=switch(key){
            case "water"->"minecraft:light_blue_stained_glass";case "lava"->"minecraft:magma_block";
            case "barrel","rail","powered_rail","redstone_block","crafting_table"->"minecraft:"+key;
            case "rail_dock_out"->"frontier:rail_dock";default->"frontier:"+key;
        };
        Block block=BuiltInRegistries.BLOCK.get(ResourceLocation.parse(id));
        if(block==Blocks.AIR)throw new IllegalArgumentException("Missing example block "+key);
        BlockState state=block.defaultBlockState();
        if(state.hasProperty(BlockStateProperties.FACING))state=state.setValue(BlockStateProperties.FACING,side);
        else if(state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)&&side.getAxis().isHorizontal())
            state=state.setValue(BlockStateProperties.HORIZONTAL_FACING,side);
        if(state.hasProperty(BlockStateProperties.LIT)&&!key.equals("trial_bench"))state=state.setValue(BlockStateProperties.LIT,true);
        if(key.equals("girder"))state=state.setValue(BlockStateProperties.AXIS,Direction.Axis.Y);
        if(key.equals("rail"))state=state.setValue(RailBlock.SHAPE,RailShape.EAST_WEST);
        if(key.equals("powered_rail"))state=state.setValue(PoweredRailBlock.SHAPE,RailShape.EAST_WEST)
            .setValue(PoweredRailBlock.POWERED,true);
        if(key.equals("rail_dock_out")&&block.getStateDefinition().getProperty("unloading") instanceof BooleanProperty mode)
            state=state.setValue(mode,true);
        if(key.equals("pylon_column"))state=state.setValue((IntegerProperty)block.getStateDefinition().getProperty("section"),node.pos().getY());
        if(block instanceof BeltBlock) {
            state=BeltBlock.joints(BeltSlope.withRise(state,node.rise()), dir -> {
                var n=scene.cells.get(node.pos().relative(dir));
                if(n==null||!Industry.LINES.containsKey(n.key()))return Blocks.AIR.defaultBlockState();
                return Industry.LINES.get(n.key()).get().defaultBlockState().setValue(LineBlock.FACE,n.side());
            });
        }
        if(key.equals("pipe")){
            Direction entry=side.getOpposite();
            for(Direction d:Direction.values()){
                var prev=scene.cells.get(node.pos().relative(d));
                if(d!=side&&prev!=null&&prev.side()==d.getOpposite()
                    &&(prev.key().equals("pipe")||prev.key().equals("pump"))){entry=d;break;}
            }
            var prop=block.getStateDefinition().getProperty(entry.getSerializedName());
            if(prop instanceof BooleanProperty flag)state=state.setValue(flag,true);
        }
        return state;
    }

    static String compass(Direction d){
        return switch(d){case NORTH->"北";case SOUTH->"南";case WEST->"西";case EAST->"东";case UP->"上";case DOWN->"下";};
    }
    static String portName(Mill.Port port){
        return switch(port.role()){
            case "item_in"->"进料 "+(port.lane()+1);
            case "item_out"->port.lane()==0?"主产物":"副产物";
            case "fluid_in"->"进液";case "fluid_out"->"出液";case "power"->"电力";
            default->port.role();
        };
    }
    /** The transport arrow at an inlet points into the machine, opposite the face normal. */
    static String connection(Mill.Port port){
        Direction out=port.face();
        String type=switch(port.role()){
            case "power"->"端子";
            case "fluid_in","fluid_out"->"管";
            default->"带";
        };
        return portName(port)+" · "+type+"朝"+compass(port.role().endsWith("_in")?out.getOpposite():out);
    }
    static int portColor(Mill.Port port){
        return switch(port.role()){
            case "item_in"->0x49dfab;case "item_out"->0xff9c41;
            case "fluid_in"->0x62c7ff;case "fluid_out"->0xd995ff;case "power"->0xffdc44;
            default->0xe5f7ff;
        };
    }
}
