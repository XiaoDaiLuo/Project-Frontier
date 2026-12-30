package dev.frontier.vault;

import java.util.*;
import java.util.function.Predicate;

/** Fixed material IDs and stage values. No dynamic tags or data-pack initiated permissions. */
final class VaultRules {
    static final int BUILD=0, RAW=1, PART=2, BURST=192;
    static final String[] GROUPS={"施工","原料","零件"};
    static final int VIEW=1, STORE=2, TAKE=4, CONSTRUCT=8, STUDY=16, QUEST=32, AUTO=64, ALL=127;
    static final String[] RIGHTS={"查看","存入","取包","施工","交科研","查旧单","自动化"};
    // A purpose-limited grant must not disclose the rest of the public shelf.
    static final Set<String> OLD_ITEMS=Set.of("frontier:foundation","frontier:girder","frontier:safety_rail",
        "frontier:express_belt","frontier:sorter","frontier:merger");
    static final Set<String> DELIVERY_ITEMS=Set.of("frontier:alu_sheet","frontier:bauxite","frontier:bitumen",
        "frontier:chip","frontier:coolant","frontier:copper_coil","frontier:crude_oil","frontier:fiber",
        "frontier:graphite","frontier:iron_plate","frontier:load_frame","frontier:piston_ring","frontier:power_bay",
        "frontier:steel_plate","frontier:sulfur","frontier:superconductor","frontier:wire","frontier:wound_bus",
        "minecraft:coal","minecraft:quartz","minecraft:raw_copper","minecraft:raw_gold","minecraft:raw_iron","minecraft:redstone");
    static boolean applicable(int mask,String id){
        if(!IDS.containsKey(id))return false;
        return (mask&(VIEW|TAKE))!=0
            ||(mask&CONSTRUCT)!=0&&(IDS.get(id)==BUILD||id.equals("frontier:wire"))
            ||(mask&STUDY)!=0&&DELIVERY_ITEMS.contains(id)
            ||(mask&QUEST)!=0&&OLD_ITEMS.contains(id);
    }
    record Size(int types,int total,int each) {
        int space(int used,int kinds,int count,int group,int groupLimit,int cap){
            if(used<0||kinds<0||count<0||group<0||kinds>types||count==0&&kinds>=types)return 0;
            return Math.max(0,Math.min(Math.min(total-used,Math.min(cap,each)-count),Math.min(total,groupLimit)-group));
        }
    }
    record Stage(String name,Size mine,Size team,int ports,int batch,int pay) {
        Size size(int source){return source==1?mine:team;}
    }
    private static final Size NONE=new Size(0,0,0);
    static final Stage[] TIERS={
        new Stage("V0",NONE,NONE,0,0,0),
        new Stage("V1",new Size(8,512,256),NONE,0,0,0),
        new Stage("V2",new Size(8,512,256),new Size(12,1024,256),0,0,0),
        new Stage("V3",new Size(12,1024,512),new Size(16,2048,512),2,1,0),
        new Stage("V3A",new Size(12,1024,512),new Size(16,2048,512),2,1,4),
        new Stage("V4",new Size(12,1024,512),new Size(24,4096,1024),4,2,8),
        new Stage("V5",new Size(16,2048,1024),new Size(32,8192,2048),4,4,16)
    };
    static Stage stage(Predicate<String> has){
        if(!has.test("D01"))return TIERS[0];
        if(!has.test("M1"))return TIERS[1];
        if(!has.test("D03"))return TIERS[2];
        if(!has.test("A1"))return TIERS[3];
        if(!has.test("D07"))return TIERS[4];
        return TIERS[has.test("D09")?6:5];
    }
    static int right(String use){
        if(use==null)return 0;
        return switch(use){case "research"->STUDY;case "build"->CONSTRUCT;case "quest"->QUEST;default->0;};
    }
    static int intake(int offer,int space,int batch,int energy,int target,int amount,int remaining){
        return Math.max(0,Math.min(Math.min(offer,space),Math.min(Math.min(batch,energy/20),Math.min(target-amount,remaining))));
    }
    static final Map<String,Integer> IDS;
    static {
        Map<String,Integer> m=new LinkedHashMap<>();
        group(m,BUILD,"frontier","foundation steel_deck girder safety_rail ramp gantry grating panel panel_window factory_lamp stripe_tile lift_pad service_gate guarded_ramp brace "+
            "belt fast_belt express_belt pipe splitter merger sorter meter manifold drill turbo_drill roller kiln loom retort refinery weaver collider uplink quench fuel_turbine fusion_core pump tank depot "+
            "line_tap utility_pole pylon haul_beam");
        group(m,BUILD,"minecraft","cobblestone stone smooth_stone stone_bricks glass andesite polished_andesite bricks deepslate_bricks polished_deepslate iron_block copper_block "+
            "white_concrete gray_concrete light_gray_concrete black_concrete orange_concrete red_concrete yellow_concrete cyan_concrete blue_concrete green_concrete "+
            "oak_planks spruce_planks birch_planks jungle_planks acacia_planks dark_oak_planks cherry_planks mangrove_planks bamboo_planks crimson_planks warped_planks "+
            "rail powered_rail hopper terracotta");
        group(m,RAW,"minecraft","raw_iron raw_copper coal redstone raw_gold lapis_lazuli quartz diamond charcoal iron_ingot copper_ingot gold_ingot brick sand gravel slime_ball glowstone_dust");
        group(m,RAW,"frontier","sulfur bauxite crude_oil prism_shard");
        group(m,PART,"frontier","slag rivet copper_coil iron_plate wire frame graphite steel_ingot steel_plate rotor ceramic silicon servo control_board logistics_core valve polymer coolant alumina "+
            "aluminum_ingot alu_sheet bitumen fuel_cell salt fiber laminate composite piston_ring turbine sensor optics chip superconductor heat_shield prism_matrix quantum_bus field_lens fusion_cell "+
            "life_support avionics habitat drive observatory stator coupler motor scrap fertilizer drive_module efficiency_module load_frame wound_bus power_bay");
        IDS=Collections.unmodifiableMap(m);
    }
    private static void group(Map<String,Integer> map,int category,String namespace,String names){
        for(String name:names.split(" "))if(map.put(namespace+":"+name,category)!=null)throw new IllegalArgumentException(name);
    }
    private VaultRules(){}
}
