package dev.frontier.industry;

import java.util.Map;
import java.util.StringJoiner;
import dev.frontier.tech.BatchReading;
import dev.frontier.tech.Technology;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluids;
import net.neoforged.neoforge.fluids.FluidStack;
import static dev.frontier.industry.BatchStock.*;

/** A client-only snapshot of fields the ordinary machine menu already synchronizes.
 * Match exactly the six item inputs, two fixed output positions and two tank IDs
 * used by PlantEntity. Do not consult the player's inventory or neighboring blocks. */
final class StockReadout {
    record Part(String name,ItemStack icon,boolean fluid) {
        static Part of(Catalog.Amount part,boolean liquid){
            if(liquid)return new Part(part.volume().getHoverName().getString(),ItemStack.EMPTY,true);
            var stack=part.stack();
            return new Part(stack.getHoverName().getString(),stack,false);
        }
        String unit(){return fluid?" mB":" 件";}
    }

    final Catalog.Process job;
    final Part[] parts,products;
    final Need[] needs;
    final Outlet[] outlets;
    final String[] occupiedBy;
    final ItemStack[] slots=new ItemStack[SLOTS];
    final boolean[] unrelated=new boolean[SLOTS];
    final int occupied,extra;
    final int[] perLot;
    final int lots,next,batches;
    final int watts,stored,module,progress,tank,percent,seconds;
    final long cost,remaining;
    final String liquid;
    final boolean wrongLiquid,blocked;
    final Layout layout;
    final int state;
    final boolean fixed,started,queued;

    private static String tankName(ContainerData d,int id,int amount){
        if(amount==0)return "空";
        var f=BuiltInRegistries.FLUID.byId(d.get(id));
        return f==null||f==Fluids.EMPTY?"未知液体":new FluidStack(f,amount).getHoverName().getString();
    }
    StockReadout(PanelMenu menu,Catalog.Process selected){
        job=selected;
        var d=menu.data;
        fixed=d.get(0)>=0;
        state=Math.clamp(d.get(2),0,PlantEntity.STATES.length-1);
        started=d.get(24)>0;
        queued=started&&fixed&&d.get(0)!=d.get(1);
        var batch=queued&&job!=null
                ?new BatchReading(Technology.rates(job,d.get(14),d.get(16)>0,d.get(17)),0)
                :BatchReading.read(job,d);
        progress=batch.progress();
        percent=batch.percent();
        seconds=Math.ceilDiv(Math.max(0,batch.rate().ticks()-progress),batch.rate().step()*20);
        stored=(d.get(4)&65535)|((d.get(5)&65535)<<16);
        watts=batch.rate().watts();module=d.get(progress>0?BatchReading.MODULE:14);tank=d.get(7);
        liquid=tankName(d,9,tank);
        cost=batch.cost();
        remaining=batch.remaining();

        Object[] items=new Object[SLOTS];
        int[] counts=new int[SLOTS];
        int used=0,alien=0;
        for(int i=0;i<SLOTS;i++){
            var stack=menu.getSlot(i).getItem();
            slots[i]=stack.copy();
            if(stack.isEmpty())continue;
            items[i]=stack.getItem();counts[i]=stack.getCount();used++;
            if(job!=null&&!job.accepts(stack)){unrelated[i]=true;alien++;}
        }
        occupied=used;extra=alien;

        boolean ark=job!=null&&job.outputs.length==1&&ProductionPlan.ARK.equals(job.outputs[0].key);
        Map<String,Long> stage=ark?ProductionPlan.arkParts(1):Map.of();
        perLot=new int[stage.size()];
        int n=job==null?0:job.inputs.length+job.consume.length;
        parts=new Part[n];needs=new Need[n];
        int j=0;
        if(ark){
            for(var entry:stage.entrySet()){
                for(var part:job.inputs)if(entry.getKey().equals(part.key)){
                    perLot[j]=Math.toIntExact(entry.getValue());
                    readSupply(j++,part,items,counts);
                    break;
                }
            }
        }else if(job!=null){
            for(var a:job.inputs)readSupply(j++,a,items,counts);
        }
        wrongLiquid=job!=null&&job.consume.length!=0&&tank>0&&
            d.get(9)!=BuiltInRegistries.FLUID.getId(job.consume[0].fluid());
        if(job!=null)for(var a:job.consume){
            parts[j]=Part.of(a,true);
            needs[j++]=new Need(wrongLiquid?0:tank,a.count);
        }
        lots=BatchStock.lots(needs,perLot,ProductionPlan.ARK_LOTS);
        next=Math.min(lots+1,ProductionPlan.ARK_LOTS);
        // Keep the real starter count visible, but a present starter can serve every batch.
        boolean planted=job!=null&&job.inputs.length>0&&job.retains(job.inputs[0])&&needs[0].missing()==0;
        batches=BatchStock.batches(planted?java.util.Arrays.copyOfRange(needs,1,needs.length):needs);

        int m=job==null?0:job.outputs.length+job.produce.length;
        products=new Part[m];outlets=new Outlet[m];occupiedBy=new String[m];
        int k=0;
        if(job!=null)for(var a:job.outputs){
            var slot=menu.getSlot(6+k).getItem();
            products[k]=Part.of(a,false);
            occupiedBy[k]=slot.isEmpty()?"空":slot.getHoverName().getString();
            outlets[k]=new Outlet(slot.getCount(),slot.isEmpty()?products[k].icon().getMaxStackSize():slot.getMaxStackSize(),
                    a.count,!slot.isEmpty()&&(!slot.is(a.item())||!slot.getComponentsPatch().isEmpty()));
            k++;
        }
        if(job!=null)for(var a:job.produce){
            products[k]=Part.of(a,true);
            occupiedBy[k]=tankName(d,10,d.get(8));
            outlets[k++]=new Outlet(d.get(8),PlantEntity.VOLUME,a.count,
                    d.get(8)>0&&d.get(10)!=BuiltInRegistries.FLUID.getId(a.fluid()));
        }
        boolean obstructed=false;
        for(Outlet o:outlets)obstructed|=o.blocked();
        blocked=obstructed;
        layout=Layout.of(n,m);
    }

    private void readSupply(int i,Catalog.Amount a,Object[] items,int[] counts){
        parts[i]=Part.of(a,false);
        // Machine consumption matches the base item even for a renamed input.
        needs[i]=new Need(BatchStock.count(a.item(),items,counts),a.count);
    }
    boolean ark(){return perLot.length!=0;}
    String positions(int row){
        var part=parts[row];
        var names=new StringJoiner("  ");
        for(int i=0;i<SLOTS;i++)if(slots[i].is(part.icon.getItem()))names.add((i+1)+"号×"+slots[i].getCount());
        return names.length()==0?"还没放进来":names.toString();
    }
}
