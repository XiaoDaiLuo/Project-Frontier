package dev.frontier.haul;

import dev.frontier.core.IndustryLedger;
import dev.frontier.field.Seam;
import dev.frontier.haul.engine.Train;
import dev.frontier.haul.engine.Train.*;
import dev.frontier.industry.Catalog;
import dev.frontier.industry.Industry;
import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.*;

import static dev.frontier.haul.Yard.require;

/** Manifests contain exact registry names only. No stack or inventory is serialized in a draft. */
final class Consist {
    static final List<String> FLUIDS = List.of("minecraft:water","frontier:petroleum","frontier:distillate","frontier:brine");
    static final List<String> VEHICLES = List.of("motor","dry","tank","power");
    private static final Set<String> PRODUCTS = new HashSet<>();
    private Consist() {}

    static String vehicle(ItemStack stack) {
        for (String type : VEHICLES) if (stack.is(Industry.item("haul_"+type))) return type;
        return null;
    }
    static void check(MinecraftServer server, UUID team, List<Car> cars, int ks) {
        require(IndustryLedger.unlocked(server,team,"M5"),"m5");
        require(cars.size()<=6 && (cars.size()<=4 || IndustryLedger.unlocked(server,team,"P3")),"p3");
        for (Car car : cars) {
            require(car.kind()!=Kind.TANK || IndustryLedger.unlocked(server,team,"A2"),"a2");
            require(car.kind()!=Kind.POWER || IndustryLedger.unlocked(server,team,"C2"),"c2");
        }
        require(ks>=0 && ks<=3 && (ks==0 || IndustryLedger.unlocked(server,team,"KS"+ks)),"ks");
    }

    static int stackLimit(String key) {
        if (PRODUCTS.isEmpty()) {
            PRODUCTS.addAll(List.of("minecraft:coal","minecraft:charcoal","minecraft:cobblestone"));
            for (Seam seam : Seam.values()) PRODUCTS.add(seam.itemId);
            for (Catalog.Process p : Catalog.DATA.recipes) {
                for (Catalog.Amount amount : p.inputs) PRODUCTS.add(amount.key);
                for (Catalog.Amount amount : p.outputs) PRODUCTS.add(amount.key);
            }
            PRODUCTS.removeAll(List.of("frontier:ark","frontier:fluid_canister","frontier:accumulator",
                    "frontier:matrix_bank","frontier:tank","frontier:dispatch_chip","frontier:process_card"));
        }
        require(PRODUCTS.contains(key),"goods");
        var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse(key));
        require(item!=Items.AIR && item.getDefaultMaxStackSize()>1,"goods");
        return Math.min(64,item.getDefaultMaxStackSize());
    }
    static int capacity(Kind kind, Group g) {
        return switch (kind) {
            case DRY -> g.stackLimit()*g.slots();
            case TANK -> 32000;
            case POWER -> 2048000;
        };
    }
    static Car fresh(String kind) {
        Kind type = Kind.valueOf(kind.toUpperCase(Locale.ROOT));
        Group group = switch (type) {
            case DRY -> new Group("minecraft:cobblestone",0,1,16,0,12,64);
            case TANK -> new Group(FLUIDS.getFirst(),0,1,32000,0,1,1);
            case POWER -> new Group(Train.FE,0,1,2048000,0,1,1);
        };
        return new Car(UUID.randomUUID(),type,List.of(group));
    }
    static Group route(Kind type, String key, int from, int to, int target, int reserve, int slots) {
        int limit = switch (type) {
            case DRY -> stackLimit(key);
            case TANK -> { require(FLUIDS.contains(key),"goods"); yield 1; }
            case POWER -> { require(Train.FE.equals(key),"goods"); yield 1; }
        };
        require(from>=0 && to>=0 && from<6 && to<6 && from!=to && slots>=1 && slots<=12
                && (type==Kind.DRY || slots==1) && reserve>=0 && target>0,"route");
        Group group = new Group(key,from,to,target,reserve,slots,limit);
        require((long)target+reserve<=capacity(type,group),"route");
        return group;
    }

    static ListTag save(List<Car> cars) {
        var result = new ListTag();
        for (Car car : cars) {
            var n = new CompoundTag();
            n.putUUID("Id",car.id());
            n.putString("Kind",car.kind().name());
            var list = new ListTag();
            for (Group g : car.groups()) {
                var t = new CompoundTag();
                t.putString("Key",g.key());
                t.putInt("From",g.from());
                t.putInt("To",g.to());
                t.putInt("Target",g.target());
                t.putInt("Reserve",g.reserve());
                t.putInt("Slots",g.slots());
                list.add(t);
            }
            n.put("Groups",list);
            result.add(n);
        }
        return result;
    }
    static List<Car> load(ListTag list) {
        List<Car> cars = new ArrayList<>();
        Set<UUID> ids = new HashSet<>();
        require(list.size()<=6,"stale");
        for (int i=0; i<list.size(); i++) {
            var n = list.getCompound(i);
            var id = n.getUUID("Id");
            require(ids.add(id),"stale");
            Kind type = Kind.valueOf(n.getString("Kind"));
            var lanes = n.getList("Groups",Tag.TAG_COMPOUND);
            var groups = new ArrayList<Group>();
            for (int j=0; j<lanes.size(); j++) {
                var l = lanes.getCompound(j);
                groups.add(route(type,l.getString("Key"),l.getInt("From"),l.getInt("To"),
                        l.getInt("Target"),l.getInt("Reserve"),l.getInt("Slots")));
            }
            cars.add(new Car(id,type,List.copyOf(groups)));
        }
        return List.copyOf(cars);
    }
    static int physical(int visit, int stations) { return Math.min(visit,2*stations-2-visit); }
    static boolean empty(Train train) {
        return train.station()==0 && train.readyToRetire();
    }
}
