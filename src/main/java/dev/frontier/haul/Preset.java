package dev.frontier.haul;

import dev.frontier.haul.engine.Track;
import dev.frontier.haul.engine.Train;
import java.util.*;
import net.minecraft.nbt.*;

import static dev.frontier.haul.Yard.require;

/** A short-lived review owned by one station session. No station or train is
 * bound until a separate registration. Only the manifest can be copied. */
record Preset(int slot, boolean write, long revision, CompoundTag previous, CompoundTag candidate, CompoundTag page) {
    static Train train(Track path, Site home, Site manifest) {
        require(home.head && manifest.head && !home.bound && !manifest.bound && !home.disputed && !manifest.disputed
                && home.road==null && home.motor!=null && home.motor.equals(manifest.motor)
                && home.team.equals(manifest.team) && home.stamp.equals(manifest.stamp) && home.pos.equals(manifest.pos)
                && home.generation==manifest.generation && home.claim==manifest.claim && home.face==manifest.face
                && home.cars.size()==manifest.cars.size(),"stale");
        for (int i=0;i<home.cars.size();i++) {
            var actual = home.cars.get(i);
            var saved = manifest.cars.get(i);
            require(actual.id().equals(saved.id()) && actual.kind()==saved.kind(),"stale");
        }
        var result = new Train(path,List.copyOf(manifest.cars));
        result.configure(manifest.deadline,manifest.ks,manifest.boost,manifest.emptyRuns);
        return result;
    }

    static void checkPort(Train train, int stop, int car, Site bay) {
        if (train.port(stop,car)==Train.Port.CLOSED) return;
        var needed = train.cars().get(car-1).kind();
        require(!bay.head && bay.kind.name().equals(needed.name()),"insert",bay.pos.toShortString(),car,
                net.minecraft.network.chat.Component.translatable("haul.socket."+needed.name().toLowerCase(Locale.ROOT)));
    }

    private static CompoundTag proof(Road plan) {
        var tag = new CompoundTag();
        plan.stations.forEach((p,s)->tag.putUUID(Long.toString(p.asLong()),s.stamp));
        plan.claims.forEach((p,g)->tag.putLong("c"+p,g));
        tag.putLongArray("Rails",plan.track.rails().stream().mapToLong(p->Beam.block(p).asLong()).toArray());
        return tag;
    }

    /** Only ports used by the proposed train participate. Through bays can
     * change inserts without invalidating a plan that never touches them. */
    private static CompoundTag ports(Road plan) {
        var tag = new CompoundTag();
        for (var g : plan.gates) {
            Train.Port port = plan.train.port(g.station,g.car);
            if (g.car==0 || port==Train.Port.CLOSED) continue;
            tag.putString(Long.toString(g.pos.asLong()),plan.stations.get(g.pos).kind.name()+"/"+port.name());
        }
        return tag;
    }

    private static void verify(Road plan, CompoundTag record) {
        require(record.getCompound("Proof").equals(proof(plan)),"stale");
        // Legacy records still undergo the live insert checks in Road.plan.
        if (record.contains("Ports")) require(record.getCompound("Ports").equals(ports(plan)),"stale");
    }

    private static ListTag stops(Road plan) {
        var tags = new ListTag();
        for (var s : plan.stations.values()) if (s.head)
            tags.add(StringTag.valueOf(s.name.isBlank() ? s.pos.toShortString() : s.name));
        return tags;
    }

    static Preset stage(Yard yard, Site home, int slot, boolean write, String name) {
        var previous = home.presets.getCompound("Plan"+slot).copy();
        require(write || !previous.isEmpty(),"no_plan");
        Site manifest = write ? home : Site.load(home.pos,home.team,previous);
        Road plan = Road.plan(yard,home,manifest);
        var next = previous;
        if (write) {
            next = home.save();
            next.remove("Presets");
            next.putString("Name",name.strip());
            next.put("Proof",proof(plan));
            next.put("Ports",ports(plan));
            next.put("Stops",stops(plan));
        } else verify(plan,previous);
        var page = new CompoundTag();
        page.putUUID("Ticket",UUID.randomUUID());
        page.putBoolean("Write",write);
        page.putInt("Slot",slot);
        page.put("Stops",stops(plan));
        page.putInt("Length",plan.track.length());
        page.putInt("Cost",plan.train.roundTripCost());
        page.putString("Name",next.getString("Name"));
        page.putUUID("Motor",manifest.motor);
        page.put("Cars",Consist.save(manifest.cars));
        page.putInt("Deadline",manifest.deadline);
        page.putInt("KS",manifest.ks);
        page.putBoolean("Boost",manifest.boost);
        page.putBoolean("Empty",manifest.emptyRuns);
        if (write && !previous.isEmpty()) {
            page.putString("Replace",previous.getString("Name"));
            page.putInt("OldCount",previous.getList("Cars",Tag.TAG_COMPOUND).size());
            page.putInt("OldDeadline",previous.getInt("Deadline"));
        }
        return new Preset(slot,write,home.revision,previous,next,page);
    }

    void authorize(Site home, int target, boolean saving, String token) {
        require(target==slot && saving==write && home.revision==revision && !home.bound && home.road==null
                && page.getUUID("Ticket").toString().equals(token)
                && previous.equals(home.presets.getCompound("Plan"+slot)),"stale");
    }

    void commit(Yard yard, Site home, int target, boolean saving, String token) {
        authorize(home,target,saving,token);
        var saved = Site.load(home.pos,home.team,candidate);
        var plan = Road.plan(yard,home,saved);
        verify(plan,candidate);
        require(stops(plan).equals(page.get("Stops")),"stale");
        if (write) home.presets.put("Plan"+slot,candidate);
        else copyManifest(home,saved);
    }

    static void copyManifest(Site home, Site saved) {
        home.cars = new ArrayList<>(saved.cars);
        home.deadline = saved.deadline;
        home.ks = saved.ks;
        home.boost = saved.boost;
        home.emptyRuns = saved.emptyRuns;
    }
}
