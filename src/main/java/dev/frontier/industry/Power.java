package dev.frontier.industry;

import net.neoforged.neoforge.energy.EnergyStorage;
import net.minecraft.util.Mth;

/** Receive-only energy buffer. Production is charged server side, never by an external caller. */
final class Power extends EnergyStorage {
    private final Runnable dirty;
    Power(int capacity, int limit, Runnable dirty){super(capacity,limit,0); this.dirty=dirty;}
    @Override public int receiveEnergy(int requested,boolean simulate) {
        if(requested<=0)return 0;
        int n=super.receiveEnergy(requested,simulate);
        if(n>0&&!simulate)dirty.run();
        return n;
    }
    boolean spend(int cost){
        if(energy<cost||cost<0)return false;
        energy-=cost;dirty.run();return true;
    }
    void load(int n){energy=Mth.clamp(n,0,capacity);}
}
