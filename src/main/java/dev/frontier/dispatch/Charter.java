package dev.frontier.dispatch;

import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.Fluids;

/** The amounts below describe one dispatch. All timings use active game ticks. */
public record Charter(String id,String title,String note,int rounds,String a,int quantityA,String b,int quantityB,String fluid,int mb,int energy) {
    public static final int PERIOD=600;
    public static final List<Charter> ALL=List.of(
        new Charter("steel","铸桥","三台电热窑炼铁，一台炼钢。两台整形机分压铁板和钢板，备好首轮再接单。",6,"frontier:iron_plate",24,"frontier:steel_plate",6,"",0,0),
        new Charter("motor","机芯","电机零件分线送入机电装配台，导线单独接出。给验收台留 96 FE/t。",6,"frontier:motor",2,"frontier:wire",24,"",0,57600),
        new Charter("water","清泉","制盐和交货分水路。取水泵下方留静止水源，用电热窑烧陶瓷绝缘片。",8,"frontier:salt",4,"frontier:ceramic",4,"minecraft:water",12000,72000),
        new Charter("fuel","长明","每轮制三桶重质原油，交一桶，另两桶精炼出沥青和轻质馏分。燃料棒先留自用。",8,"frontier:fuel_cell",2,"frontier:bitumen",2,"frontier:petroleum",1000,144000),
        new Charter("rail","通途","每轮做四个快拆联轴器，两个用于装配铁轨，其余交货。可在卸车端设周转仓。",10,"minecraft:rail",48,"frontier:coupler",2,"",0,240000),
        new Charter("optic","星镜","运算晶片也消耗光纤束。把晶片原料和交货量一起排产，用独立水路生产浓缩盐水。",10,"frontier:optics",8,"frontier:chip",2,"frontier:brine",2000,480000),
        new Charter("fusion","曜心","用升压端子专供 8,000 FE/t。先备好发电舱的聚变芯，余量再交货。",12,"frontier:superconductor",2,"frontier:fusion_cell",1,"minecraft:water",4000,4800000),
        new Charter("orbit","远航","准备两台总装台或提前备货。验收台另需 10,240 FE/t，可用高架塔和两只升压端子并联。",8,"frontier:habitat",1,"frontier:avionics",1,"frontier:distillate",12000,6144000)
    );
    private static Item item(String name){
        return BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(name)).orElseThrow(()->new IllegalStateException(name));
    }
    public Item itemA(){return item(a);}
    public Item itemB(){return item(b);}
    public Item award(){return item("frontier:seal_"+id);}
    public Fluid medium(){
        return mb==0?Fluids.EMPTY:BuiltInRegistries.FLUID.getOptional(ResourceLocation.parse(fluid)).orElseThrow(()->new IllegalStateException(fluid));
    }
}
