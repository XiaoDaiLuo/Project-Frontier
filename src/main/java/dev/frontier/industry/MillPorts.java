package dev.frontier.industry;

import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.Wiring;
import java.util.ArrayList;
import net.minecraft.core.*;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.neoforge.capabilities.*;
import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.FluidStack;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;

/**
 * A capability cache on a belt is bound to the hatch chunk, not necessarily
 * the controller chunk. Resolve the controller lazily and reject stale or
 * inaccessible endpoints on every transfer, including simulations.
 */
final class MillPorts {
    private MillPorts(){}
    static void register(RegisterCapabilitiesEvent event) {
        var group=new ArrayList<Block>();
        for(var d:Mill.DESIGNS.values()) {group.add(d.block());group.add(d.shell.get());}
        Block[] blocks=group.toArray(Block[]::new);
        event.registerBlock(Capabilities.ItemHandler.BLOCK,(w,p,s,be,side)->{
            var port=select(p,s,side);
            if(port==null || !port.role().startsWith("item_"))return null;
            var link=new Link(w,p,s,side);
            boolean plant=switch(link.design.key){case "drill","turbo_drill","fuel_turbine","fusion_core"->false;default->true;};
            boolean input=port.role().equals("item_in");
            return new Hatch(link,input,input&&plant?6:1,!input&&plant?6+port.lane():0);
        },blocks);
        event.registerBlock(Capabilities.FluidHandler.BLOCK,(w,p,s,be,side)->{
            var port=select(p,s,side);
            if(port==null || !port.role().startsWith("fluid_"))return null;
            return new Valve(new Link(w,p,s,side),port.role().equals("fluid_in"));
        },blocks);
        event.registerBlock(Capabilities.EnergyStorage.BLOCK,(w,p,s,be,side)->{
            var port=select(p,s,side);
            return port!=null&&port.role().equals("power")?new Socket(new Link(w,p,s,side)):null;
        },blocks);
    }
    private static Mill.Port select(BlockPos p,BlockState s,Direction side) {
        var port=Mill.port(p,s);
        return port!=null && (side==null||side==port.face())?port:null;
    }
    private static final class Link {
        final Level level;
        final BlockPos station,point,neighbor;
        final Mill.Design design;
        final Mill.Cell cell;
        final Direction face;
        final boolean mirror;
        // A cache may first be queried while the controller chunk is sleeping.
        // Bind once on the server thread. A known stale link never follows a replacement.
        private Object epoch;
        Link(Level level,BlockPos here,BlockState s,Direction side) {
            this.level=level;
            point=here.immutable();
            station=Mill.anchor(point,s);
            neighbor=side==null?point:point.relative(side);
            design=Mill.design(s);
            face=Mill.facing(s);
            mirror=Mill.mirrored(s);
            cell=s.getBlock() instanceof MillShell part?part.cell(s):design.core;
            epoch=level instanceof ServerLevel w && w.getServer().isSameThread() && w.hasChunkAt(station)
                && w.getBlockEntity(station) instanceof MillUnit unit?unit.integrity().epoch:null;
        }
        MillUnit host(boolean power) {
            if(!(level instanceof ServerLevel world) || !world.getServer().isSameThread())return null;
            if(!world.shouldTickBlocksAt(station)||!world.hasChunkAt(station)||!world.hasChunkAt(point))return null;
            if(!(power && Wiring.liveTap(world,point,neighbor)) && (!world.shouldTickBlocksAt(neighbor)
                    || !world.hasChunkAt(neighbor)||!ClaimAccess.sameClaim(world,station,neighbor)))return null;
            if(!(world.getBlockEntity(station) instanceof MillUnit unit)
                    || (epoch!=null && epoch!=unit.integrity().epoch) || !design.matches(world.getBlockState(station),design.core,face,mirror)
                    || !unit.integrity().ready(world))return null;
            if(!point.equals(station)&&!design.matches(world.getBlockState(point),cell,face,mirror))return null;
            if(epoch==null)epoch=unit.integrity().epoch;
            return unit;
        }
        IItemHandler items(){var host=host(false);return host==null?null:host.internalItems();}
        IFluidHandler fluid(){var host=host(false);return host==null?null:host.internalFluid();}
        IEnergyStorage power(){var host=host(true);return host==null?null:host.internalPower();}
    }
    private record Hatch(Link link,boolean input,int count,int base) implements IItemHandler {
        private IItemHandler view(int slot){return slot<0||slot>=count?null:link.items();}
        public int getSlots(){return count;}
        public int getSlotLimit(int i){var h=view(i);return h==null?0:h.getSlotLimit(base+i);}
        public ItemStack getStackInSlot(int i){
            var h=view(i);return h==null?ItemStack.EMPTY:h.getStackInSlot(base+i);
        }
        public boolean isItemValid(int i,ItemStack item){
            var h=input?view(i):null;return h!=null&&h.isItemValid(base+i,item);
        }
        public ItemStack insertItem(int i,ItemStack item,boolean sim) {
            var h=input?view(i):null;return h==null?item:h.insertItem(base+i,item,sim);
        }
        public ItemStack extractItem(int i,int amount,boolean sim) {
            var h=input||amount<=0?null:view(i);return h==null?ItemStack.EMPTY:h.extractItem(base+i,amount,sim);
        }
    }
    private record Valve(Link link,boolean input) implements IFluidHandler {
        public int getTanks(){return 1;}
        public FluidStack getFluidInTank(int tank){
            var f=tank==0?link.fluid():null;
            return f==null?FluidStack.EMPTY:f.getFluidInTank(input?0:1);
        }
        public int getTankCapacity(int tank){
            var f=tank==0?link.fluid():null;return f==null?0:f.getTankCapacity(input?0:1);
        }
        public boolean isFluidValid(int tank,FluidStack stack){
            var f=tank==0&&input?link.fluid():null;return f!=null&&f.isFluidValid(0,stack);
        }
        public int fill(FluidStack stack,FluidAction action){
            var f=input?link.fluid():null;return f==null?0:f.fill(stack,action);
        }
        public FluidStack drain(FluidStack stack,FluidAction action) {
            var f=input?null:link.fluid();return f==null?FluidStack.EMPTY:f.drain(stack,action);
        }
        public FluidStack drain(int amount,FluidAction action) {
            var f=input||amount<=0?null:link.fluid();return f==null?FluidStack.EMPTY:f.drain(amount,action);
        }
    }
    private record Socket(Link link) implements IEnergyStorage {
        public int receiveEnergy(int amount,boolean sim){var p=amount>0?link.power():null;return p==null?0:p.receiveEnergy(amount,sim);}
        public int extractEnergy(int amount,boolean sim){var p=amount>0?link.power():null;return p==null?0:p.extractEnergy(amount,sim);}
        public int getEnergyStored(){var p=link.power();return p==null?0:p.getEnergyStored();}
        public int getMaxEnergyStored(){var p=link.power();return p==null?0:p.getMaxEnergyStored();}
        public boolean canExtract(){var p=link.power();return p!=null&&p.canExtract();}
        public boolean canReceive(){var p=link.power();return p!=null&&p.canReceive();}
    }
}

