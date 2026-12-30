package dev.frontier.industry;

import dev.frontier.field.Seam;
import dev.frontier.dispatch.Charter;
import java.util.*;
import dev.frontier.industry.Catalog.Amount;
import dev.frontier.industry.Catalog.Process;

/**
 * Plan in whole batches. Accumulate demand before rounding a shared ingredient.
 * Available intermediates and byproducts are credited once. This is an estimate of
 * ideal workload, not an execution scheduler or a claim on the player's inventory.
 */
public final class ProductionPlan {
    public static final String WATER="minecraft:water", ARK="frontier:ark";
    public static final int ARK_LOTS=4;
    public static final Map<String,Seam> ORES=new LinkedHashMap<>();
    public static final Map<String,List<Process>> OPTIONS=new LinkedHashMap<>();
    public static final Set<String> FLUIDS=new HashSet<>();
    private static final Map<String,Process> CANONICAL=new HashMap<>();
    private final Map<String,Process> route=new HashMap<>(CANONICAL);
    public final Map<String,Long> raw=new LinkedHashMap<>(),spare=new LinkedHashMap<>(),used=new LinkedHashMap<>(),demand=new LinkedHashMap<>();
    public final Map<Process,Long> jobs=new LinkedHashMap<>();
    public record Station(String machine,String source,int watts){}
    public final Map<Station,Long> loads=new LinkedHashMap<>();
    public long energy, machineEnergy, machineTicks, sourceTicks;
    public final String goal;
    public final long amount;
    /** Exactly the end products to remove from the ledger. A medal already in a
     * backpack never pays for a new contract. */
    public final Map<String,Long> targets;
    public final long deliveryEnergy;
    static{
        for(var seam:Seam.values())ORES.put(seam.itemId,seam);
        FLUIDS.add(WATER);
        for(var fluid:Catalog.DATA.liquids)FLUIDS.add("frontier:"+fluid);
        for(var job:Catalog.DATA.recipes){
            for(var a:products(job))OPTIONS.computeIfAbsent(a.key,q->new ArrayList<>()).add(job);
            String primary=primary(job);
            if(ORES.containsKey(primary)||primary.equals(WATER)||primary.equals("minecraft:cobblestone"))continue;
            boolean avoid=switch(primary){
                case "frontier:fiber"->contains(job,"minecraft:string");
                case "minecraft:comparator"->contains(job,"minecraft:stick");
                case "minecraft:clay_ball"->contains(job,"minecraft:clay");
                case "frontier:distillate"->!contains(job,"frontier:petroleum");
                default->false;
            };
            if(!avoid)CANONICAL.putIfAbsent(primary,job);
        }
    }
    public static List<Amount> products(Process r){
        var list=new ArrayList<>(List.of(r.outputs));list.addAll(List.of(r.produce));return list;
    }
    public static List<Amount> inputs(Process r){
        var list=new ArrayList<>(List.of(r.inputs));list.addAll(List.of(r.consume));return list;
    }
    public static String primary(Process job){return (job.produce.length>0?job.produce:job.outputs)[0].key;}
    static boolean contains(Process r,String key){return inputs(r).stream().anyMatch(q->q.key.equals(key));}
    public static Process preferred(String id,boolean leach){
        var options=OPTIONS.get(id);
        if(options==null||options.isEmpty())return null;
        if(leach&&Set.of("minecraft:iron_ingot","minecraft:copper_ingot","minecraft:gold_ingot").contains(id)){
            for(var job:options)if(contains(job,"frontier:brine"))return job;
        }
        return CANONICAL.getOrDefault(id,options.getFirst());
    }
    private static long take(Map<String,Long> stock,String id,long amount){
        long n=Math.min(amount,stock.getOrDefault(id,0L));
        if(n>0)stock.put(id,stock.get(id)-n);
        return n;
    }
    private static void add(Map<String,Long> m,String id,long n){if(n>0)m.merge(id,n,Long::sum);}
    private void visit(String key,Set<String> seen,List<String> order){
        if(!seen.add(key))return;
        var job=route.get(key);
        if(job!=null){
            for(var a:inputs(job))visit(a.key,seen,order);
            // Complete oil extraction before ordering sand, for example.
            for(var a:products(job))if(!a.key.equals(key))visit(a.key,seen,order);
        }
        order.add(key);
    }
    public ProductionPlan(String target,long count,Process selected,boolean leach,Map<String,Long> available){
        if(!OPTIONS.containsKey(target)||count<1||count>8_000_000_000L)throw new IllegalArgumentException("Unknown target or quantity");
        if(leach)for(String k:List.of("iron_ingot","gold_ingot","copper_ingot"))route.put("minecraft:"+k,preferred("minecraft:"+k,true));
        if(selected==null)selected=preferred(target,leach);
        if(!OPTIONS.get(target).contains(selected))throw new IllegalArgumentException("Wrong recipe for "+target);
        goal=target;amount=count;targets=Map.of(target,count);deliveryEnergy=0;
        route.put(target,selected);
        // A recovery run takes waste from outside. Never plan the manufacture
        // of new rails from the very iron that we are trying to recycle.
        if(contains(selected,"frontier:scrap"))route.remove("frontier:scrap");
        if(contains(selected,"minecraft:rail"))route.remove("minecraft:rail");
        settle(available);
    }
    /**
     * Four equal sets of solid parts fit the assembly jig. Keep one shared
     * ledger for the lot so a stocked part, or a distillation coproduct,
     * cannot be credited independently down several component trees.
     *
     * The complete ship retains its normal recipe, including final water and
     * assembly power. A parts order never disassembles a finished ship.
     */
    public static ProductionPlan ark(int lots,long copies,boolean leach,Map<String,Long> available){
        if(lots==ARK_LOTS)return new ProductionPlan(ARK,copies,null,leach,available);
        return new ProductionPlan(lots,copies,leach,available);
    }
    private ProductionPlan(int lots,long copies,boolean leach,Map<String,Long> available){
        if(lots<1||lots>=ARK_LOTS||copies<1||copies>4096)
            throw new IllegalArgumentException("Invalid assembly lot or quantity");
        goal=ARK;amount=copies;deliveryEnergy=0;
        targets=arkParts(lots*copies);
        if(leach)for(String k:List.of("iron_ingot","gold_ingot","copper_ingot"))route.put("minecraft:"+k,preferred("minecraft:"+k,true));
        settle(available);
    }
    /** Quantities come from the installed recipe. The list order matches
     * the six north-to-south inlet barrels in the H assembly lesson. */
    public static Map<String,Long> arkParts(long lots){
        if(lots<0||lots>32_000_000_000L)throw new IllegalArgumentException("Invalid assembly lot count");
        var recipe=preferred(ARK,false);
        var needs=new LinkedHashMap<String,Long>();
        for(var a:recipe.inputs){
            if(a.count%ARK_LOTS!=0)throw new IllegalStateException("Fractional assembly part "+a.key);
            add(needs,a.key,lots*(a.count/ARK_LOTS));
        }
        if(lots>0){
            // The first two recipe entries are numbered from the main inlet,
            // which is one block south of the second inlet.
            Long drive=needs.remove("frontier:drive");
            if(drive!=null)needs.putFirst("frontier:drive",drive);
        }
        return Collections.unmodifiableMap(needs);
    }
    /** A contract requests the finished consumables together. Oil may yield
     * both a required product and feed for a different branch of the plan. */
    public ProductionPlan(Charter c,long rounds,boolean leach,Map<String,Long> available){
        if(!Charter.ALL.contains(c)||rounds<1||rounds>c.rounds())throw new IllegalArgumentException("Unknown contract or dispatch count");
        goal="frontier:seal_"+c.id();amount=rounds;
        deliveryEnergy=rounds*c.energy();
        var needs=new LinkedHashMap<String,Long>();
        add(needs,c.a(),rounds*c.quantityA());
        add(needs,c.b(),rounds*c.quantityB());
        if(c.mb()>0)add(needs,c.fluid(),rounds*c.mb());
        targets=Collections.unmodifiableMap(needs);
        if(leach)for(String k:List.of("iron_ingot","gold_ingot","copper_ingot"))route.put("minecraft:"+k,preferred("minecraft:"+k,true));
        distillation();
        settle(available);
    }

    /** A simultaneous production order, with energy delivered directly to the destination. */
    public ProductionPlan(Map<String,Long> requested,long fee,boolean leach,Map<String,Long> available){
        if(fee<0||requested.values().stream().anyMatch(n->n<=0||n>8_000_000_000L))throw new IllegalArgumentException("Invalid supply list");
        goal="frontier:sky_console";amount=1;deliveryEnergy=fee;
        targets=Collections.unmodifiableMap(new LinkedHashMap<>(requested));
        if(leach)for(String k:List.of("iron_ingot","gold_ingot","copper_ingot"))route.put("minecraft:"+k,preferred("minecraft:"+k,true));
        distillation();
        settle(available);
    }
    private void distillation(){
        // A shared run of the primary distillation recipe covers both outputs.
        // The coal alternative consumes distillate, which would re-open a
        // settled input when the player already has some fuel in inventory.
        for(var job:OPTIONS.get("frontier:bitumen"))
            if(primary(job).equals("frontier:distillate")&&contains(job,"frontier:petroleum")){
                route.put("frontier:bitumen",job);
                break;
            }
    }
    private void settle(Map<String,Long> available){
        var stock=new HashMap<>(available);
        var order=new ArrayList<String>();
        var seen=new HashSet<String>();
        for(var target:targets.keySet())visit(target,seen,order);
        Collections.reverse(order);
        demand.putAll(targets);
        var settled=new HashSet<String>();
        for(var key:order){
            long request=demand.getOrDefault(key,0L);
            request-=take(spare,key,request);
            long credit=take(stock,key,request);
            add(used,key,credit);
            long need=request-credit;
            settled.add(key);
            if(need==0)continue;
            var job=route.get(key);
            if(job==null){
                add(raw,key,need);
                var mineral=ORES.get(key);
                if(mineral!=null){
                    boolean turbo=mineral.required==Seam.Tool.TURBO;
                    long time=Math.ceilDiv(need,mineral.count)*mineral.ticks(turbo,1);
                    use(new Station(turbo?"turbo_drill":"drill",key,turbo?160:24),time,true);
                }else if(key.equals(WATER))use(new Station("pump",key,12),20*Math.ceilDiv(need,1000),true);
                continue;
            }
            var out=products(job);
            var matching=out.stream().filter(a->a.key.equals(key)).findFirst().orElseThrow();
            long n=Math.ceilDiv(need,matching.count);
            for(var a:inputs(job)){
                if(settled.contains(a.key))throw new IllegalStateException("Cyclic recipe "+key+" -> "+a.key);
                add(demand,a.key,n*a.count);
            }
            for(var a:out)add(spare,a.key,a.count*n-(a.key.equals(key)?need:0));
            jobs.merge(job,n,Long::sum);
            use(new Station(job.machine,"",job.basePower()),job.ticks*n,false);
        }
        spare.values().removeIf(n->n==0);
    }
    private void use(Station station,long ticks,boolean source){
        loads.merge(station,ticks,Long::sum);
        energy+=ticks*station.watts;
        if(source)sourceTicks+=ticks;
        else{machineTicks+=ticks;machineEnergy+=ticks*station.watts;}
    }
    /** Independent double-entry check used by tests across all output choices. */
    public boolean balanced(){
        Map<String,Long> book=new HashMap<>(raw);
        used.forEach((s,n)->add(book,s,n));
        jobs.forEach((r,n)->{
            for(var a:inputs(r))book.merge(a.key,-n*a.count,Long::sum);
            for(var a:products(r))book.merge(a.key,n*a.count,Long::sum);
        });
        targets.forEach((key,count)->book.merge(key,-count,Long::sum));
        book.values().removeIf(n->n==0);
        return spare.equals(book);
    }
}
