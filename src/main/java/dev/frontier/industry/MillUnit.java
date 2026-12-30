package dev.frontier.industry;

import net.neoforged.neoforge.energy.IEnergyStorage;
import net.neoforged.neoforge.fluids.capability.IFluidHandler;
import net.neoforged.neoforge.items.IItemHandler;

/** Internal storage. External automation must pass through the matching hatch. */
public interface MillUnit {
    MillGuard integrity();
    IEnergyStorage internalPower();
    IItemHandler internalItems();
    default IFluidHandler internalFluid(){return null;}
}

