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
        new Charter("steel","铸桥","建议用 3 台电热窑炼铁、1 台炼钢，2 台辊压整形机分别压铁板和钢板。先备好第一轮的货再签合同。",6,"frontier:iron_plate",24,"frontier:steel_plate",6,"",0,0),
        new Charter("motor","机芯","电机零件分线送进机电装配台，导线单独接一路到验收台。记得给验收台留 96 FE/t 的电。",6,"frontier:motor",2,"frontier:wire",24,"",0,57600),
        new Charter("water","清泉","制盐用水和交货用水分开接两路。取水泵正下方要有静止水源，陶瓷绝缘片用电热窑烧。",8,"frontier:salt",4,"frontier:ceramic",4,"minecraft:water",12000,72000),
        new Charter("fuel","长明","每轮做 3 桶重质原油：交 1 桶，另外 2 桶精炼出沥青和轻质馏分。燃料棒先留着自用。",8,"frontier:fuel_cell",2,"frontier:bitumen",2,"frontier:petroleum",1000,144000),
        new Charter("rail","通途","每轮做 4 个快拆联轴器：2 个用来装配铁轨，另外 2 个交货。可以在卸车端放个箱子暂存。",10,"minecraft:rail",48,"frontier:coupler",2,"",0,240000),
        new Charter("optic","星镜","做运算晶片也要用光纤束，安排生产时要和交货量一起算。浓缩盐水单独接一路水来生产。",10,"frontier:optics",8,"frontier:chip",2,"frontier:brine",2000,480000),
        new Charter("fusion","曜心","单独用升压端子给验收台供 8,000 FE/t。先留够发电舱用的聚变芯，多出来的再交货。",12,"frontier:superconductor",2,"frontier:fusion_cell",1,"minecraft:water",4000,4800000),
        new Charter("orbit","远航","备两台远航总装台，或提前备货。验收台另需 10,240 FE/t，可用高架塔加两只升压端子并联。",8,"frontier:habitat",1,"frontier:avionics",1,"frontier:distillate",12000,6144000)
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
