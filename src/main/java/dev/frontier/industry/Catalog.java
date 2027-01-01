package dev.frontier.industry;

import com.google.gson.Gson;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluid;
import net.neoforged.neoforge.fluids.FluidStack;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** One immutable-at-runtime catalogue shared by production, machine panels and JEI. */
public final class Catalog {
    public static final Catalog DATA = read();
    public List<String> parts, transport, liquids;
    public Map<String,Integer> machines;
    public List<Process> recipes;
    private final transient Map<String,List<Process>> byMachine = new HashMap<>();

    public static final class Amount {
        public String key;
        public int count;
        private transient Item cachedItem;
        private transient Fluid cachedFluid;

        public Item item() {
            if (cachedItem == null) cachedItem = BuiltInRegistries.ITEM.getOptional(ResourceLocation.parse(key))
                .orElseThrow(()->new IllegalArgumentException("Unknown Frontier ingredient: " + key));
            return cachedItem;
        }
        public Fluid fluid() {
            if (cachedFluid == null) cachedFluid = BuiltInRegistries.FLUID.getOptional(ResourceLocation.parse(key))
                .orElseThrow(()->new IllegalArgumentException("Unknown Frontier liquid: " + key));
            return cachedFluid;
        }
        public ItemStack stack() {return new ItemStack(item(),count);}
        public FluidStack volume() {return new FluidStack(fluid(),count);}
    }

    public static final class Process {
        public String id; // Named process ID for explicitly pinned industrial recipes.
        public String machine;
        public int ticks;
        public Amount[] inputs, outputs, consume, produce;
        private transient String preset;
        /** Content ID rather than a list index. Reordering a recipe file cannot select another job. */
        public String presetKey(){
            if(preset!=null)return preset;
            var text=new StringBuilder(machine);
            for(var group:new Amount[][]{inputs,consume,outputs,produce}){
                text.append('/');
                for(var a:group)text.append(a.key).append('*').append(a.count).append(',');
            }
            try{
                var digest=java.security.MessageDigest.getInstance("SHA-256");
                return preset=java.util.HexFormat.of().formatHex(digest.digest(text.toString().getBytes(StandardCharsets.UTF_8)));
            }catch(java.security.NoSuchAlgorithmException ex){throw new IllegalStateException(ex);}
        }
        public int basePower(){return DATA.machines.get(machine);}
        /** Greenhouses check the planting stock for each start, but never consume it. */
        public boolean retains(Amount part){
            return "greenhouse".equals(machine) && inputs.length>0 && part==inputs[0];
        }
        public boolean accepts(ItemStack item) {
            for(Amount req : inputs) if(item.is(req.item())) return true;
            return false;
        }
        public net.minecraft.network.chat.Component name(){
            return produce.length>0?produce[0].volume().getHoverName():outputs[0].stack().getHoverName();
        }
        public String title(){return name().getString();}
        public void validate(){
            for(Amount q:inputs) q.item();
            for(Amount q:outputs) q.item();
            for(Amount q:consume) q.fluid();
            for(Amount q:produce) q.fluid();
        }
    }

    private static Catalog read() {
        try(var in = new InputStreamReader(Objects.requireNonNull(Catalog.class.getResourceAsStream("/frontier/catalog.json")),StandardCharsets.UTF_8)) {
            Catalog obj = new Gson().fromJson(in,Catalog.class);
            obj.recipes.forEach(recipe->obj.byMachine.computeIfAbsent(recipe.machine, k->new ArrayList<>()).add(recipe));
            return obj;
        } catch (IOException ex) {throw new UncheckedIOException(ex);}
    }
    public static List<Process> list(String key) {return DATA.byMachine.getOrDefault(key,List.of());}
}
