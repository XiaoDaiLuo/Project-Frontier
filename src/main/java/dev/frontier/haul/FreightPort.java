package dev.frontier.haul;

import dev.frontier.core.IndustryLedger;
import dev.frontier.haul.engine.Train;
import dev.frontier.remote.RemoteWorks;
import java.util.*;
import net.minecraft.core.*;
import net.neoforged.neoforge.energy.IEnergyStorage;

/** Addressed socket inside M4 only. There is deliberately no block capability. */
final class FreightPort implements IEnergyStorage {
    final Road road;
    final BlockPos pos;
    final int station, car;
    final Direction side;
    private final Train.Port flow;
    private final List<String> keys;
    private final boolean electric;

    FreightPort(Road road, BlockPos pos, int station, int car, Direction side) {
        this.road = road;
        this.pos = pos;
        this.station = station;
        this.car = car;
        this.side = side;
        flow = road.train.port(station,car);
        electric = car==0 || road.train.cars().get(car-1).kind()==Train.Kind.POWER;
        keys = car==0 ? List.of(Train.FE) : road.train.cars().get(car-1).groups().stream()
                .map(Train.Group::key).distinct().toList();
    }
    boolean energy() { return electric; }
    private boolean service() { return road.overhead!=null && road.overhead.equals(pos); }
    boolean valid(UUID team, Direction face) {
        Yard yard = road.yard;
        if (!yard.server.isSameThread() || !road.allowed || road.lastAdmission!=yard.server.getTickCount()
                || !road.home.team.equals(team) || !road.fault.isEmpty() || flow==Train.Port.CLOSED
                || yard.ports.get(pos)!=this || !yard.inspected(road) || !RemoteWorks.active(yard.server,team)) return false;
        if (road.overhead!=null) {
            if (!service() || face!=Direction.UP || !yard.servicePipe(pos,team)
                    || !RemoteWorks.active(yard.level,team,pos.above())
                    || !RemoteWorks.active(yard.level,team,pos.above(2))) return false;
        } else if (side!=face || road.train.paused()) return false;
        return road.home.generation==IndustryLedger.epoch(yard.server,team)
                && road.claimValid(pos) && road.claimValid(pos.relative(face));
    }
    private boolean input() { return flow==Train.Port.INPUT && !road.drain && !service(); }
    int move(String key, int n, boolean input, boolean simulate) {
        if (n<=0 || !keys.contains(key) || input!=input() || !valid(road.home.team,service()?Direction.UP:side)) return 0;
        if (!simulate) {
            // A transfer can follow a revocation later in the same server tick.
            if (!IndustryLedger.online(road.yard.server,road.home.team)) return 0;
            try { road.credentials(); }
            catch (Yard.Failure invalid) { road.freeze(invalid.getMessage()); return 0; }
        }
        Train t = road.train;
        int result;
        if (road.drain || service()) result = car==0 ? t.drainHome(road.clock,n,simulate)
                : t.drainBuffer(road.clock,station,car,key,n,simulate);
        else if (input) result = t.input(road.clock,station,car,key,n,simulate);
        else result = t.output(road.clock,station,car,key,n,simulate);
        if (result>0 && !simulate) road.save();
        return result;
    }
    List<String> offers() {
        if (input()) return List.of();
        return keys.stream().filter(k->move(k,Integer.MAX_VALUE,false,true)>0).toList();
    }
    @Override public boolean canReceive() { return electric && input() && valid(road.home.team,side); }
    @Override public boolean canExtract() { return electric && !input() && valid(road.home.team,side); }
    @Override public int receiveEnergy(int max, boolean sim) { return canReceive()?move(Train.FE,max,true,sim):0; }
    @Override public int extractEnergy(int max, boolean sim) { return canExtract()?move(Train.FE,max,false,sim):0; }
    @Override public int getEnergyStored() {
        if (!electric || !valid(road.home.team,side)) return 0;
        return road.train.buffer(station,car,0) + (road.drain && car==0 ? road.train.traction() : 0);
    }
    @Override public int getMaxEnergyStored() {
        return !electric || !valid(road.home.team,side) ? 0 : car==0 ? Train.TRACTION_FE*(road.drain?2:1) : Train.CELL_FE;
    }
}
