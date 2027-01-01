package dev.frontier.sky;

import com.google.gson.Gson;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.material.Fluid;

/** The actual quotas, HUD and offline load plan use the same object, including mB and FE. */
public final class SkyOrders {
    private SkyOrders(){}
    public static final int ROUNDS=24, WINDOW=600, OUTPUT=8192;
    public static final List<String> PHASE=List.of("修建基座","建八座塔","合拢轨道","合拢冠冕","联合试运行","永久供电");
    public static final List<String> GIFTS=List.of("sky_spire","sky_orbit","sky_crown","sky_medal");
    private record Sector(String seal,String name,String direction,int x,int z,List<Order> orders) {}
    public static final class Order {
        private String title,liquid;
        private String[] items;
        private int[] counts;
        public String title(){return title;}
        public String key(int slot){return slot<3?items[slot]:slot==3?liquid:"FE";}
        public int need(int slot){return counts[slot];}
        public Item item(int slot){return lookup(items[slot]);}
        public Fluid fluid(){return BuiltInRegistries.FLUID.getOptional(ResourceLocation.parse(liquid)).orElseThrow();}
        public void add(Map<String,Long> target,int times){
            for(int k=0;k<4;k++)target.merge(key(k),(long)counts[k]*times,Long::sum);
        }
    }
    private static final List<Sector> PORTS=read();
    private static List<Sector> read(){
        try(var in=new InputStreamReader(Objects.requireNonNull(SkyOrders.class.getResourceAsStream("/frontier/sky.json")),StandardCharsets.UTF_8)){
            List<Sector> list=List.of(new Gson().fromJson(in,Sector[].class));
            if(list.size()!=8||list.stream().map(Sector::seal).distinct().count()!=8)throw new IllegalStateException("Expected 8 unique charters");
            for(var p:list){
                if(p.orders.size()!=4)throw new IllegalStateException(p.name);
                for(var o:p.orders)if(o.items.length!=3||o.counts.length!=5||Arrays.stream(o.counts).anyMatch(n->n<1))
                    throw new IllegalStateException(o.title);
            }
            return list;
        }catch(java.io.IOException e){throw new IllegalStateException("Sky orders",e);}
    }
    public static BlockPos anchor(int sector){var p=PORTS.get(sector);return new BlockPos(p.x,0,p.z);}
    public static Order order(int sector,int tier){return PORTS.get(sector).orders.get(tier-1);}
    public static String name(int sector){return PORTS.get(sector).name;}
    public static String direction(int sector){return PORTS.get(sector).direction;}
    public static String sealKey(int sector){return "frontier:seal_"+PORTS.get(sector).seal;}
    public static Item seal(int sector){return lookup(sealKey(sector));}
    public static Item lookup(String id){return BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(id)).orElseThrow();}
}
