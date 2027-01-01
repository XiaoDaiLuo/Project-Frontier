package dev.frontier.haul;

import dev.frontier.core.IndustryLedger;
import dev.frontier.haul.engine.Train;
import dev.frontier.industry.Industry;
import java.util.*;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.*;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import static dev.frontier.haul.Yard.require;

/** Short-lived, proximity-bound server sessions. The request has no world coordinates or item stacks. */
final class Panel {
    private Panel() {}
    record Request(UUID session, int seq, long version, String action, int car, int group, String input)
            implements CustomPacketPayload {
        static final Type<Request> TYPE = new Type<>(Industry.id("haul_control"));
        static final StreamCodec<RegistryFriendlyByteBuf,Request> CODEC = StreamCodec.ofMember(Request::encode,Request::decode);
        public Type<Request> type() { return TYPE; }
        void encode(RegistryFriendlyByteBuf out) {
            out.writeUUID(session);
            out.writeVarInt(seq);
            out.writeLong(version);
            out.writeUtf(action,20);
            out.writeByte(car);
            out.writeByte(group);
            out.writeUtf(input,140);
        }
        static Request decode(RegistryFriendlyByteBuf in) {
            return new Request(in.readUUID(),in.readVarInt(),in.readLong(),in.readUtf(20),
                    in.readUnsignedByte(),in.readUnsignedByte(),in.readUtf(140));
        }
    }
    record Page(UUID session, boolean open, CompoundTag state, Component hint) implements CustomPacketPayload {
        static final Type<Page> TYPE = new Type<>(Industry.id("haul_station"));
        static final StreamCodec<RegistryFriendlyByteBuf,Page> CODEC = StreamCodec.ofMember(Page::encode,Page::decode);
        public Type<Page> type() { return TYPE; }
        void encode(RegistryFriendlyByteBuf out) {
            out.writeUUID(session);
            out.writeBoolean(open);
            out.writeNbt(state);
            ComponentSerialization.STREAM_CODEC.encode(out,hint);
        }
        static Page decode(RegistryFriendlyByteBuf in) {
            return new Page(in.readUUID(),in.readBoolean(),Objects.requireNonNull(in.readNbt()),ComponentSerialization.STREAM_CODEC.decode(in));
        }
    }
    static final class Session {
        final Site site;
        final UUID id = UUID.randomUUID();
        final long auth;
        int seq, expires, last = Integer.MIN_VALUE;
        Component hint = Component.empty();
        Preset review;
        Session(Site site, Yard yard) {
            this.site = site;
            auth = IndustryLedger.revision(yard.server,site.team);
            expires = yard.server.getTickCount()+2400;
        }
        long version() {
            return site.revision+(site.road==null?0:site.road.revision+site.road.id.getLeastSignificantBits());
        }
    }
    static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1")
                .playToClient(Page.TYPE,Page.CODEC,(p,ctx)->StationScreen.receive(p))
                .playToServer(Request.TYPE,Request.CODEC,(r,ctx)->{
                    if (ctx.player() instanceof ServerPlayer player) request(player,r);
                });
    }
    static void open(ServerPlayer actor, Site site) {
        var yard = Yard.of(actor.serverLevel());
        yard.checkActor(actor,site,false);
        var session = new Session(site,yard);
        yard.panels.put(actor.getUUID(),session);
        send(actor,session,true);
    }

    static void refresh(Yard yard) {
        var it = yard.panels.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            Session s = e.getValue();
            var actor = yard.server.getPlayerList().getPlayer(e.getKey());
            if (actor==null) { it.remove(); continue; }
            try {
                yard.checkActor(actor,s.site,false);
                require(yard.server.getTickCount()<s.expires && s.auth==IndustryLedger.revision(yard.server,s.site.team),"stale");
                send(actor,s,false);
            } catch (Yard.Failure f) {
                it.remove();
                PacketDistributor.sendToPlayer(actor,new Page(s.id,false,new CompoundTag(),f.text));
            }
        }
    }
    private static void request(ServerPlayer actor, Request request) {
        if (actor.serverLevel().dimension()!=net.minecraft.world.level.Level.OVERWORLD) return;
        Yard yard = Yard.of(actor.serverLevel());
        var session = yard.panels.get(actor.getUUID());
        if (session==null || !session.id.equals(request.session)) return;
        if ("close".equals(request.action)) { yard.panels.remove(actor.getUUID()); return; }
        int now = yard.server.getTickCount();
        if (request.seq!=session.seq || now==session.last || now>=session.expires) return;
        session.last = now;
        session.seq++;
        session.expires = now+2400;
        var pending = session.review;
        session.review = null;
        try {
            yard.checkActor(actor,session.site,true);
            require(session.auth==IndustryLedger.revision(yard.server,session.site.team)
                    && request.version==session.version(),"stale");
            session.hint = act(yard,actor,session,request,pending);
        } catch (Yard.Failure f) { session.hint = f.text; }
        catch (IllegalArgumentException | IllegalStateException bad) {
            session.hint = Component.translatable("haul.invalid",Objects.toString(bad.getMessage(),""));
        }
        try {
            yard.checkActor(actor,session.site,false);
            send(actor,session,false);
        } catch (Yard.Failure denied) {
            yard.panels.remove(actor.getUUID());
            PacketDistributor.sendToPlayer(actor,new Page(session.id,false,new CompoundTag(),denied.text));
        }
    }

    private static Component act(Yard yard, ServerPlayer actor, Session session, Request r, Preset pending) {
        Site site = session.site;
        if ("dismiss".equals(r.action)) return Component.empty();
        if (!"resign".equals(r.action) && !"pause".equals(r.action)) yard.checkPermit(site);
        if ("rename".equals(r.action)) {
            require(site.head && r.input.length()<=18 && safe(r.input),"name");
            site.name = r.input.strip();
            yard.store(site);
            return Component.translatable("haul.ok");
        }
        if ("resign".equals(r.action)) {
            yard.recertify(actor,site.pos);
            return Component.translatable("haul.ok");
        }
        if (site.road==null) {
            require(!site.bound && site.head && site.motor!=null,"motor");
            if ("preview".equals(r.action) || "register".equals(r.action)) {
                Road road = Road.plan(yard,site);
                if ("register".equals(r.action)) {
                    road.bind(true);
                    yard.refreshStops(road,null);
                    yard.resync = true;
                }
                return Component.translatable("haul.plan",road.track.stations(),road.track.length(),road.rails.size(),
                        road.claims.size(),road.train.roundTripCost());
            }
            if (Set.of("reviewSave","reviewApply","save","apply").contains(r.action)) {
                int slot = r.group+1;
                require(slot<=3 && IndustryLedger.unlocked(yard.server,site.team,"KS"+slot),"ks");
                if ("reviewSave".equals(r.action) || "reviewApply".equals(r.action)) {
                    boolean write = "reviewSave".equals(r.action);
                    if (write) require(safe(r.input) && r.input.length()<=18,"name");
                    session.review = Preset.stage(yard,site,slot,write,r.input);
                    return Component.empty();
                }
                require(pending!=null,"stale");
                pending.commit(yard,site,slot,"save".equals(r.action),r.input);
                yard.store(site);
                return Component.translatable(pending.write()?"haul.saved":"haul.applied",slot);
            }
            if ("detach".equals(r.action)) yard.detach(actor,site,r.car);
            else {
                draft(yard,actor,site,r);
                yard.store(site);
            }
        } else {
            var road = site.road;
            Train t = road.train;
            boolean local = site==road.home;
            require(local || Set.of("pause","repair","resume").contains(r.action),"home");
            require("pause".equals(r.action) || road.fault.isEmpty(),"stale");
            if (!"pause".equals(r.action)) road.credentials();
            switch (r.action) {
                case "single","start" -> {
                    require(road.allowed && !road.drain && road.overhead==null,"inactive");
                    road.inspectLoaded();
                    t.start("single".equals(r.action));
                }
                case "end" -> t.stopAfterLoop();
                case "next" -> t.stopAtNext();
                case "pause" -> t.pause();
                case "resume" -> {
                    require(road.overhead==null && (local || road.gates.stream()
                            .anyMatch(g->g.pos.equals(site.pos) && g.station==t.station())),"home");
                    t.resume();
                }
                case "seal" -> t.seal();
                case "drain" -> { require(t.parked(),"park"); road.drain = !road.drain; }
                case "release" -> {
                    road.release();
                    return Component.translatable("haul.ok");
                }
                case "repair" -> {
                    var g = yard.ports.get(site.pos);
                    require(g!=null && !site.head && site.kind==Station.Kind.TANK && g.station==t.station()
                            && t.phase()==Train.Phase.SERVICE && t.port(g.station,g.car)==Train.Port.OUTPUT,"repair_need");
                    if (road.overhead==null) {
                        require(yard.servicePipe(site.pos,site.team),"repair_need");
                        if (!t.paused()) t.pause();
                        road.overhead = site.pos;
                    } else {
                        require(road.overhead.equals(site.pos),"repair_need");
                        road.overhead = null;
                    }
                }
                default -> throw new Yard.Failure(Component.translatable("haul.park"));
            }
            road.revision++;
            road.save();
            yard.resync = true;
        }
        return Component.translatable("haul.ok");
    }
    private static boolean safe(String s) {
        return s.codePoints().noneMatch(c->Character.isISOControl(c) || c==167 || Character.getType(c)==Character.FORMAT);
    }

    private static void draft(Yard yard, ServerPlayer actor, Site home, Request r) {
        int i = r.car-1;
        var cars = new ArrayList<>(home.cars);
        switch (r.action) {
            case "left","right" -> {
                int target = i+("left".equals(r.action)?-1:1);
                require(i>=0 && i<cars.size() && target>=0 && target<cars.size(),"route");
                Collections.swap(cars,i,target);
            }
            case "group","remove" -> {
                require(i>=0 && i<cars.size(),"route");
                var car = cars.get(i);
                var groups = new ArrayList<>(car.groups());
                require(r.group<=groups.size() && r.group<4,"route");
                if ("remove".equals(r.action)) {
                    require(groups.size()>1 && r.group<groups.size(),"route");
                    groups.remove(r.group);
                } else {
                    String[] values = r.input.split(",",-1);
                    require(values.length==6,"route");
                    String key = values[0];
                    if (key.startsWith("#")) {
                        int hotbar = Integer.parseInt(key.substring(1))-1;
                        require(hotbar>=0 && hotbar<9 && car.kind()==Train.Kind.DRY,"goods");
                        var sample = actor.getInventory().getItem(hotbar);
                        require(!sample.isEmpty() && sample.getComponentsPatch().isEmpty(),"goods");
                        key = BuiltInRegistries.ITEM.getKey(sample.getItem()).toString();
                    }
                    var g = Consist.route(car.kind(),key,Integer.parseInt(values[1]),Integer.parseInt(values[2]),
                            Integer.parseInt(values[3]),Integer.parseInt(values[4]),Integer.parseInt(values[5]));
                    if (r.group==groups.size()) groups.add(g); else groups.set(r.group,g);
                }
                cars.set(i,new Train.Car(car.id(),car.kind(),groups));
            }
            case "deadline" -> home.deadline = switch (home.deadline) {
                case 100 -> 200; case 200 -> 600; case 600 -> 1200; default -> 100;
            };
            case "ks" -> {
                int next = (home.ks+1)%4;
                if (next>0 && !IndustryLedger.unlocked(yard.server,home.team,"KS"+next)) {
                    require(home.ks!=0,"ks");
                    next = 0;
                }
                home.ks = next;
                if (next==0) home.boost = false;
            }
            case "boost" -> { require(home.ks>0,"ks"); home.boost = !home.boost; }
            case "empty" -> home.emptyRuns = !home.emptyRuns;
            default -> throw new Yard.Failure(Component.translatable("haul.park"));
        }
        home.cars = cars;
    }
    private static void send(ServerPlayer actor, Session session, boolean open) {
        var site = session.site;
        var road = site.road;
        var home = road==null ? site : road.home;
        var n = new CompoundTag();
        n.putInt("Seq",session.seq);
        n.putLong("Version",session.version());
        n.putString("Name",site.name.isBlank()?site.pos.toShortString():site.name);
        n.putBoolean("Manager",IndustryLedger.manager(actor,site.team));
        n.putBoolean("Home",site==home && site.head);
        n.putBoolean("Head",site.head);
        n.putString("Face",site.face.getName());
        n.putString("Port",site.kind.getSerializedName());
        n.putInt("Deadline",home.deadline);
        n.putInt("KS",home.ks);
        if(road==null&&site.head&&home.motor!=null){
            int unlocked=0;
            for(int i=1;i<=3&&IndustryLedger.unlocked(actor.serverLevel().getServer(),home.team,"KS"+i);i++)unlocked=i;
            n.putInt("Presets",unlocked);
        }
        n.putBoolean("Boost",home.boost);
        n.putBoolean("Empty",home.emptyRuns);
        if (home.motor!=null) n.putUUID("Motor",home.motor);
        for (int i=1;i<=3;i++) if (home.presets.contains("Plan"+i,Tag.TAG_COMPOUND))
            n.putString("Plan"+i,home.presets.getCompound("Plan"+i).getString("Name"));
        if (session.review!=null) {
            if (site==home && site.revision==session.review.revision() && road==null && n.getBoolean("Manager"))
                n.put("Review",session.review.page());
            else session.review = null;
        }
        var cars = Consist.save(home.cars);
        n.put("Cars",cars);
        if (road!=null) {
            var train = road.train;
            n.putUUID("Line",road.id);
            n.putString("Phase",train.phase().name());
            n.putInt("Station",train.station());
            n.putInt("Next",train.nextStation());
            n.putInt("Visit",train.visit());
            n.putInt("Time",train.serviceTicks());
            n.putInt("Deadline",train.deadline());
            n.putInt("Blocked",train.blockedCar());
            n.putInt("Wait",train.blockedTicks());
            n.putBoolean("Paused",train.paused());
            n.putBoolean("Running",train.running());
            n.putBoolean("Drain",road.drain);
            n.putBoolean("Active",road.allowed);
            n.putBoolean("Repair",road.overhead!=null);
            n.putBoolean("Sealed",train.sealed());
            n.putBoolean("CanRelease",Consist.empty(train)&&road.overhead==null);
            n.putBoolean("CanResume",road.overhead==null&&(site==home||road.gates.stream()
                    .anyMatch(g->g.pos.equals(site.pos)&&g.station==train.station())));
            var gate=road.yard.ports.get(site.pos);
            n.putBoolean("CanRepair",gate!=null&&!site.head&&site.kind==Station.Kind.TANK
                    &&gate.station==train.station()&&train.phase()==Train.Phase.SERVICE
                    &&train.port(gate.station,gate.car)==Train.Port.OUTPUT
                    &&(road.overhead==null||site.pos.equals(road.overhead)));
            n.putInt("Length",road.track.length());
            n.putInt("Rails",road.rails.size());
            n.putInt("Chunks",road.claims.size());
            n.putInt("Cost",train.roundTripCost());
            n.putInt("FE",train.homeFE());
            n.putInt("Reserve",train.traction());
            n.putLong("Loops",train.loops());
            n.putLong("Used",train.spentFE());
            n.putInt("Mile",(int)Math.round(train.mile()));
            n.putString("Fault",road.fault);
            ListTag stops = new ListTag();
            for (Site stop : road.stations.values()) if (stop.head)
                stops.add(StringTag.valueOf(stop.name.isBlank()?stop.pos.toShortString():stop.name));
            n.put("Stops",stops);
            for (int c=1;c<=cars.size();c++) {
                var groups = cars.getCompound(c-1).getList("Groups",Tag.TAG_COMPOUND);
                for (int g=0;g<groups.size();g++) {
                    var p = groups.getCompound(g);
                    p.putInt("Aboard",train.cargo(c,g));
                    p.putLong("Delivered",train.delivered(c,g));
                    int[] slots = new int[stops.size()];
                    for (int s=0;s<slots.length;s++) slots[s] = train.buffer(s,c,g);
                    p.putIntArray("Buffer",slots);
                }
            }
        }
        PacketDistributor.sendToPlayer(actor,new Page(session.id,open,n,session.hint));
    }
}
