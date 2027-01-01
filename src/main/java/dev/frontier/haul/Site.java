package dev.frontier.haul;

import dev.frontier.haul.engine.Train;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.world.level.block.state.BlockState;

import static dev.frontier.haul.Yard.require;

final class Site {
    final BlockPos pos;
    final UUID stamp;
    UUID team;
    final boolean head;
    final Direction face;
    final long generation;
    long claim, revision;
    String name = "";
    Station.Kind kind;
    UUID motor;
    List<Train.Car> cars = new ArrayList<>();
    int deadline = 600, ks;
    boolean boost, emptyRuns;
    final CompoundTag presets = new CompoundTag();
    Road road;
    boolean bound, disputed;

    Site(BlockPos pos, UUID team, UUID stamp, boolean head, Direction face, long generation, long claim) {
        this.pos = pos;
        this.team = team;
        this.stamp = stamp;
        this.head = head;
        this.face = face;
        this.generation = generation;
        this.claim = claim;
        kind = Station.Kind.DRY;
    }

    boolean holds() { return motor!=null || kind!=Station.Kind.DRY || bound || disputed; }
    boolean matches(BlockState state) {
        return state.is(head ? Haul.HEAD.get() : Haul.BAY.get()) && state.getValue(Station.FACE)==face
                && (head || state.getValue(Station.PORT)==kind);
    }

    CompoundTag save() {
        CompoundTag n = new CompoundTag();
        n.putUUID("Stamp",stamp);
        n.putBoolean("Head",head);
        n.putString("Facing",face.name());
        n.putString("Kind",kind.name());
        n.putLong("Generation",generation);
        n.putLong("Claim",claim);
        n.putLong("Revision",revision);
        n.putString("Name",name);
        n.putBoolean("Bound",bound);
        if (disputed) n.putBoolean("Disputed",true);
        if (motor!=null) {
            n.putUUID("Motor",motor);
            n.put("Cars",Consist.save(cars));
            n.putInt("Deadline",deadline);
            n.putInt("KS",ks);
            n.putBoolean("Boost",boost);
            n.putBoolean("Empty",emptyRuns);
            n.put("Presets",presets);
        }
        return n;
    }

    static Site load(BlockPos p, UUID team, CompoundTag n) {
        var site = new Site(p,team,n.getUUID("Stamp"),n.getBoolean("Head"),Direction.valueOf(n.getString("Facing")),
                n.getLong("Generation"),n.getLong("Claim"));
        site.revision = n.getLong("Revision");
        site.name = n.getString("Name");
        site.kind = Station.Kind.valueOf(n.getString("Kind"));
        site.bound = n.getBoolean("Bound");
        site.disputed = n.getBoolean("Disputed");
        require(site.face.getAxis().isHorizontal() && site.claim>0 && site.generation>0
                && (!site.head || site.kind==Station.Kind.DRY) && site.revision>=0,"stale");
        if (n.contains("Motor")) {
            require(site.head && n.contains("Cars",Tag.TAG_LIST),"stale");
            site.motor = n.getUUID("Motor");
            site.cars.addAll(Consist.load(n.getList("Cars",Tag.TAG_COMPOUND)));
            site.deadline = n.getInt("Deadline");
            site.ks = n.getInt("KS");
            site.boost = n.getBoolean("Boost");
            site.emptyRuns = n.getBoolean("Empty");
            require(Set.of(100,200,600,1200).contains(site.deadline) && site.ks>=0 && site.ks<=3
                    && (site.ks!=0 || !site.boost),"stale");
            site.presets.merge(n.getCompound("Presets"));
        }
        return site;
    }
}
