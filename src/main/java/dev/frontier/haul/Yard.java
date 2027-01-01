package dev.frontier.haul;

import com.mojang.logging.LogUtils;
import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.haul.engine.Train;
import dev.frontier.industry.Industry;
import dev.frontier.remote.RemoteWorks;
import dev.frontier.sky.ClientChunks;
import java.util.*;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.*;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.*;
import net.minecraft.world.level.*;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.*;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Main-thread inventory, occupancy and construction index. Nothing in this class requests a ticket. */
final class Yard {
    private static final Map<ServerLevel,Yard> WORLDS = new IdentityHashMap<>();
    final ServerLevel level;
    final MinecraftServer server;
    final Evidence proofs;
    final Map<UUID,Beam.Survey> surveys = new HashMap<>();
    final Map<UUID,Panel.Session> panels = new HashMap<>();
    final Map<BlockPos,Beam.Mark> marks = new HashMap<>();
    final Map<BlockPos,Site> sites = new HashMap<>();
    final Map<BlockPos,FreightPort> ports = new HashMap<>();
    final Map<UUID,Road> roads = new LinkedHashMap<>();
    final Map<BlockPos,Road> occupied = new HashMap<>();
    final Map<Long,Set<Road>> byChunk = new HashMap<>();
    final Set<BlockPos> quarantine = new HashSet<>();
    private final Set<UUID> watching = new HashSet<>();
    private final Set<Long> checkChunks = new HashSet<>();
    private final Set<Long> arriving = new HashSet<>();
    private final Set<Long> deferredEnds = new HashSet<>();
    private BlockPos editing;
    boolean resync;
    private int grouped = -1, scanned;

    static final class Failure extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final transient Component text;
        Failure(Component text) { super(text.getString()); this.text = text; }
    }
    static void require(boolean condition, String key, Object... args) {
        if (!condition) throw new Failure(Component.translatable("haul."+key,args));
    }
    static Yard of(ServerLevel level) {
        if (!level.getServer().isSameThread() || level.dimension()!=Level.OVERWORLD)
            throw new IllegalStateException("Invalid freight world");
        return WORLDS.computeIfAbsent(level,Yard::new);
    }
    static boolean protectedAt(ServerLevel level, BlockPos pos) {
        var yard = WORLDS.get(level);
        return yard!=null && yard.locked(pos);
    }
    static void load(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level && level.dimension()==Level.OVERWORLD) of(level);
    }
    static void unload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof ServerLevel level) WORLDS.remove(level);
        else if (event.getLevel() instanceof Level client) HaulView.unload(client);
    }
    static void logout(PlayerEvent.PlayerLoggedOutEvent e) {
        if (!(e.getEntity() instanceof ServerPlayer sp)) return;
        var yard = WORLDS.get(sp.serverLevel().getServer().overworld());
        if (yard!=null) {
            yard.surveys.remove(sp.getUUID());
            yard.panels.remove(sp.getUUID());
            yard.watching.remove(sp.getUUID());
        }
    }
    static void chunk(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel l && l.dimension()==Level.OVERWORLD && l.getServer().isSameThread()
                && event.getChunk() instanceof LevelChunk chunk && chunk.getLevel()==l) {
            var yard = WORLDS.get(l);
            long key = chunk.getPos().toLong();
            if (yard==null) return;
            yard.proofs.discard(key);
            if (yard.proofs.tracked(key) || yard.byChunk.containsKey(key)) {
                yard.checkChunks.add(key);
                yard.arriving.add(key);
            }
            for (var road : yard.byChunk.getOrDefault(key,Set.of())) road.allowed = false;
        }
    }

    static void depart(ChunkEvent.Unload event) {
        if (!(event.getLevel() instanceof ServerLevel l) || !l.getServer().isSameThread()
                || !(event.getChunk() instanceof LevelChunk chunk) || chunk.getLevel()!=l) return;
        var yard = WORLDS.get(l);
        if (yard!=null && l.getServer().isRunning()) {
            long key = chunk.getPos().toLong();
            if (!yard.proofs.tracked(key) && !yard.byChunk.containsKey(key) && !yard.checkChunks.contains(key)
                    && !yard.deferredEnds.contains(key)) return;
            // Never let a late departure remove a replacement's pending inspection or sign its predecessor.
            var current = yard.proofs.resident(key);
            if (current!=null && current!=chunk) return;
            yard.arriving.remove(key);
            yard.deferredEnds.remove(key);
            if (yard.checkChunks.remove(key)) for (Road road : yard.byChunk.getOrDefault(key,Set.of())) {
                try { road.inspect(chunk); }
                catch (Failure failure) { road.freeze(failure.getMessage()); }
            }
            yard.proofs.capture(chunk);
        }
    }
    static void stopping(ServerStoppingEvent event) {
        Yard yard = WORLDS.get(event.getServer().overworld());
        if (yard!=null) yard.proofs.captureLoaded();
    }
    private Yard(ServerLevel level) {
        this.level = level;
        server = level.getServer();
        proofs = new Evidence(this);
        List<UUID> teams = IndustryLedger.global(server,"haul").getAllKeys().stream().sorted().map(UUID::fromString).toList();
        for (UUID team : teams) {
            var paid = section(team,"Beams");
            for (String k : paid.getAllKeys()) {
                var p = BlockPos.of(Long.parseLong(k));
                var n = paid.getCompound(k);
                try {
                    var m = new Beam.Mark(team,Direction.valueOf(n.getString("Facing")),Beam.Shape.valueOf(n.getString("Shape")),
                            n.getInt("Part"),n.getLong("Claim"));
                    if (marks.putIfAbsent(p,m)!=null) quarantine.add(p);
                } catch (RuntimeException ex) { quarantine.add(p); }
            }
            var stops = section(team,"Sites");
            for (String k : stops.getAllKeys()) {
                var p = BlockPos.of(Long.parseLong(k));
                try {
                    if (sites.putIfAbsent(p,Site.load(p,team,stops.getCompound(k)))!=null) quarantine.add(p);
                } catch (RuntimeException ex) {
                    quarantine.add(p);
                    LogUtils.getLogger().error("Quarantined freight station {}",p,ex);
                }
            }
        }
        marks.keySet().forEach(p->proofs.index(p,true));
        sites.keySet().forEach(p->proofs.index(p,true));
        for (UUID team : teams) {
            var saved = section(team,"Roads");
            for (String key : saved.getAllKeys()) {
                var n = saved.getCompound(key);
                try {
                    var road = Road.restore(this,team,UUID.fromString(key),n);
                    require(!roads.containsKey(road.id),"stale");
                    road.bind(false);
                    checkChunks.addAll(road.footprint.keySet());
                } catch (RuntimeException ex) {
                    for (long cell : n.getLongArray("Places")) quarantine.add(BlockPos.of(cell));
                    for (long cell : n.getLongArray("Path")) quarantine.add(BlockPos.of(cell));
                    LogUtils.getLogger().error("Quarantined freight line {}. Original ledger retained.",key,ex);
                }
            }
        }
        for (Site site : sites.values()) if (site.disputed || site.bound && site.road==null) quarantine.add(site.pos);
        for (BlockPos p : quarantine) if (occupied.containsKey(p)) occupied.get(p).freeze("Identity conflict "+p.toShortString());
    }

    CompoundTag section(UUID team, String key) {
        var index = IndustryLedger.global(server,"haul");
        var account = IndustryLedger.pages(server,team,"haul");
        if (!index.contains(team.toString())) {
            index.putBoolean(team.toString(),true);
            IndustryLedger.dirty(server);
        }
        if (!account.contains(key)) {
            account.put(key,new CompoundTag());
            IndustryLedger.dirty(server);
        }
        if (!account.contains(key,Tag.TAG_COMPOUND)) throw new IllegalStateException("Invalid haul section "+key);
        return account.getCompound(key);
    }
    void mark(BlockPos p, Beam.Mark m) {
        var n = new CompoundTag();
        n.putString("Facing",m.facing().name());
        n.putString("Shape",m.shape().name());
        n.putInt("Part",m.part());
        n.putLong("Claim",m.epoch());
        marks.put(p,m);
        proofs.index(p,true);
        section(m.team(),"Beams").put(Long.toString(p.asLong()),n);
        IndustryLedger.dirty(server);
    }
    void store(Site site) {
        site.revision++;
        section(site.team,"Sites").put(Long.toString(site.pos.asLong()),site.save());
        IndustryLedger.dirty(server);
    }
    void sign(ServerPlayer player, Station.Shell shell) {
        var p = shell.getBlockPos();
        var team = IndustryLedger.team(player);
        if (team==null || shell.stamp==null || quarantine.contains(p) || !IndustryLedger.owns(level,p,team)
                || !ClaimAccess.canEdit(player,p) || !IndustryLedger.member(player,team)) return;
        Site old = sites.get(p);
        if (old!=null) {
            if (old.stamp.equals(shell.stamp) || old.holds()) return;
            removed(p);
        }
        var state = shell.getBlockState();
        var epoch = IndustryLedger.claimEpoch(level,p);
        if (epoch<=0 || state.is(Haul.BAY.get()) && state.getValue(Station.PORT)!=Station.Kind.DRY) return;
        Site site = new Site(p,team,shell.stamp,state.is(Haul.HEAD.get()),state.getValue(Station.FACE),
                IndustryLedger.epoch(server,team),epoch);
        sites.put(p,site);
        proofs.index(p,true);
        store(site);
    }
    void removed(BlockPos p) {
        if (locked(p)) {
            Road road = occupied.get(p);
            if (road!=null) road.freeze("Changed "+p.toShortString());
            return;
        }
        var m = marks.remove(p);
        var s = sites.remove(p);
        String k = Long.toString(p.asLong());
        if (m!=null) section(m.team(),"Beams").remove(k);
        if (s!=null) section(s.team,"Sites").remove(k);
        if (m!=null || s!=null) {
            proofs.index(p,false);
            IndustryLedger.dirty(server);
        }
    }

    boolean locked(BlockPos pos) {
        if (pos.equals(editing)) return false;
        Site site = sites.get(pos);
        return occupied.containsKey(pos) || quarantine.contains(pos) || site!=null && site.holds();
    }
    void checkActor(ServerPlayer player, Site site, boolean manage) {
        require(player.serverLevel()==level && player.isAlive() && !player.isSpectator()
                && player.canInteractWithBlock(site.pos,1) && ClientChunks.loaded(level,site.pos)
                && level.shouldTickBlocksAt(site.pos) && ClaimAccess.canEdit(player,site.pos)
                && (manage ? IndustryLedger.manager(player,site.team) : IndustryLedger.member(player,site.team)),"rights");
        require(!IndustryLedger.personal(player,"haul").getBoolean("Review"),"stale");
        require(!quarantine.contains(site.pos) && sites.get(site.pos)==site
                && IndustryLedger.owns(level,site.pos,site.team)
                && level.getBlockEntity(site.pos) instanceof Station.Shell shell && site.stamp.equals(shell.stamp)
                && site.matches(shell.getBlockState()),"stale");
        require(IndustryLedger.unlocked(server,site.team,"M5"),"m5");
    }

    void checkPermit(Site site) {
        require(site.claim>0 && IndustryLedger.owns(level,site.pos,site.team),"area",site.pos.toShortString());
    }

    /** An epoch change requires a manager at the affected line. Never rebind a
     * lost station to a new physical shell. */
    void recertify(ServerPlayer actor, BlockPos origin) {
        var team = IndustryLedger.team(actor);
        require(team!=null && actor.isAlive() && !actor.isSpectator() && IndustryLedger.manager(actor,team)
                && actor.canInteractWithBlock(origin,1)
                && IndustryLedger.unlocked(server,team,"M5") && !quarantine.contains(origin)
                && !IndustryLedger.personal(actor,"haul").getBoolean("Review"),"rights");
        Beam.check(actor,team,origin);
        Road road = occupied.get(origin);
        if (road!=null) {
            require(IndustryLedger.same(road.home.team,team)
                    && quarantine.stream().noneMatch(p->occupied.get(p)==road),"stale");
            road.inspectLoaded();
        }
        var near = new ChunkPos(origin);
        for (int x=near.x-1;x<=near.x+1;x++) for (int z=near.z-1;z<=near.z+1;z++) {
            long key = ChunkPos.asLong(x,z);
            if (road!=null && !road.claims.containsKey(key)) continue;
            var chunk = level.getChunkSource().getChunkNow(x,z);
            if (chunk==null) continue;
            BlockPos p = new ChunkPos(key).getWorldPosition().atY(origin.getY());
            if (!level.shouldTickBlocksAt(p) || !IndustryLedger.owns(level,p,team)
                    || !ClaimAccess.canEdit(actor,p)) continue;
            long epoch = IndustryLedger.claimEpoch(level,p);
            if (epoch<=0) continue;
            for (var at : proofs.local(key)) {
                if (occupied.get(at)!=road || quarantine.contains(at)) continue;
                var m = marks.get(at);
                var site = sites.get(at);
                if (m!=null && IndustryLedger.same(team,m.team()) && m.epoch()!=epoch) {
                    var s = chunk.getBlockState(at);
                    require(ClaimAccess.canEdit(actor,at) && s.is(Haul.BEAM.get()) && s.getValue(Beam.SHAPE)==m.shape()
                            && s.getValue(Beam.PART)==m.part() && (s.getValue(Beam.FACE)==m.facing()
                            || s.getValue(Beam.END) && s.getValue(Beam.FACE).getAxis()==m.facing().getAxis()),"broken",at.toShortString());
                    mark(at,new Beam.Mark(m.team(),m.facing(),m.shape(),m.part(),epoch));
                } else if (site!=null && site.road==road && IndustryLedger.same(team,site.team) && site.claim!=epoch) {
                    require(ClaimAccess.canEdit(actor,at)
                            && site.matches(chunk.getBlockState(at)) && chunk.getBlockEntity(at)
                            instanceof Station.Shell shell && site.stamp.equals(shell.stamp),"stale");
                    site.claim = epoch;
                    store(site);
                }
            }
            if (road!=null) {
                road.claims.put(key,epoch);
                road.damaged.remove(key);
            }
            proofs.resetEnds(chunk);
        }
        if (road!=null) {
            road.saveClaims();
            road.revision++;
            road.save();
            road.credentials();
            road.fault = "";
            road.save();
            resync = true;
        }
    }

    void attach(ServerPlayer player, Site site, ItemStack held) {
        checkActor(player,site,true);
        checkPermit(site);
        require(!site.bound && site.head && !held.isEmpty() && held==player.getMainHandItem()
                && held.getComponentsPatch().isEmpty(),"park");
        String type = Consist.vehicle(held);
        if ("motor".equals(type)) {
            require(site.motor==null,"park");
            site.motor = UUID.randomUUID();
        } else {
            require(type!=null && site.motor!=null,"motor");
            var cars = new ArrayList<>(site.cars);
            cars.add(Consist.fresh(type));
            Consist.check(server,site.team,cars,site.ks);
            site.cars = cars;
        }
        held.shrink(1);
        receipt(player,site,"+"+type);
        store(site);
        player.displayClientMessage(Component.translatable("haul.attached",site.cars.size()),true);
    }

    void detach(ServerPlayer actor, Site home, int index) {
        checkActor(actor,home,true);
        checkPermit(home);
        require(home.head && !home.bound && home.motor!=null && index>=0 && index<=home.cars.size()
                && (index!=0 || home.cars.isEmpty()),"park");
        String type = index==0 ? "motor" : home.cars.get(index-1).kind().name().toLowerCase(Locale.ROOT);
        var stack = new ItemStack(Industry.item("haul_"+type));
        require(actor.getInventory().getFreeSlot()>=0 || actor.getInventory().getSlotWithRemainingSpace(stack)>=0,"full");
        require(actor.getInventory().add(stack),"full");
        if (index==0) {
            home.motor = null;
            home.deadline = 600;
            home.ks = 0;
            home.boost = home.emptyRuns = false;
            for (String key : Set.copyOf(home.presets.getAllKeys())) home.presets.remove(key);
        }
        else home.cars.remove(index-1);
        receipt(actor,home,"-"+type);
        store(home);
    }

    void fit(ServerPlayer actor, Site site, ItemStack held) {
        checkActor(actor,site,true);
        checkPermit(site);
        require(!site.bound && !site.head && held.getComponentsPatch().isEmpty(),"park");
        require(held.isEmpty() ? actor.getMainHandItem().isEmpty() && actor.isShiftKeyDown()
                : held==actor.getMainHandItem() && (held.is(Station.Kind.TANK.insert())
                || held.is(Station.Kind.POWER.insert())),"park");
        Station.Kind before = site.kind;
        Station.Kind next = held.isEmpty()?Station.Kind.DRY:held.is(Station.Kind.TANK.insert())?Station.Kind.TANK:Station.Kind.POWER;
        require((before==Station.Kind.DRY)!=(next==Station.Kind.DRY),"park");
        require(next!=Station.Kind.TANK || IndustryLedger.unlocked(server,site.team,"A2"),"a2");
        require(next!=Station.Kind.POWER || IndustryLedger.unlocked(server,site.team,"C2"),"c2");
        ItemStack returned = before==Station.Kind.DRY?ItemStack.EMPTY:new ItemStack(before.insert());
        if (!returned.isEmpty()) require(actor.getInventory().getFreeSlot()>=0
                || actor.getInventory().getSlotWithRemainingSpace(returned)>=0,"full");
        editing = site.pos;
        try {
            require(level.setBlock(site.pos,level.getBlockState(site.pos).setValue(Station.PORT,next),Block.UPDATE_CLIENTS),"stale");
        } finally { editing = null; }
        if (returned.isEmpty()) held.shrink(1);
        else if (!actor.getInventory().add(returned)) {
            quarantine.add(site.pos);
            throw new Failure(Component.translatable("haul.stale"));
        }
        site.kind = next;
        receipt(actor,site,before+">"+next);
        store(site);
        actor.displayClientMessage(Component.translatable("haul.fitted",Component.translatable("haul.socket."+next.getSerializedName())),true);
    }

    private void receipt(ServerPlayer actor, Site site, String change) {
        var t = IndustryLedger.personal(actor,"haul");
        var ticket = UUID.randomUUID();
        t.putUUID("Ticket",ticket);
        t.putUUID("Station",site.stamp);
        t.putLong("Position",site.pos.asLong());
        t.putString("Change",change);
        var data = actor.getPersistentData();
        if (!data.contains(Player.PERSISTED_NBT_TAG)) data.put(Player.PERSISTED_NBT_TAG,new CompoundTag());
        var copy = data.getCompound(Player.PERSISTED_NBT_TAG);
        copy.putUUID("FrontierHaul",ticket);
        // Keep both sides of the receipt until the next matching login. A
        // single fitting session can involve all the platforms, not just one.
        if (!t.contains("Receipts")) t.put("Receipts",new CompoundTag());
        var changes = t.getCompound("Receipts");
        var record = new CompoundTag();
        record.putUUID("Ticket",ticket);
        record.putLong("Position",site.pos.asLong());
        changes.put(site.stamp.toString(),record);
        if (!copy.contains("FrontierHaulReceipts")) copy.put("FrontierHaulReceipts",new CompoundTag());
        copy.getCompound("FrontierHaulReceipts").put(site.stamp.toString(),record.copy());
        actor.getInventory().setChanged();
        actor.inventoryMenu.broadcastChanges();
        IndustryLedger.dirty(server);
    }

    static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player)) return;
        Yard yard = of(player.serverLevel().getServer().overworld());
        var t = IndustryLedger.personal(player,"haul");
        var copy = player.getPersistentData().getCompound(Player.PERSISTED_NBT_TAG);
        if (!t.hasUUID("Ticket") && !copy.hasUUID("FrontierHaul")) return;
        if (t.hasUUID("Ticket") && copy.hasUUID("FrontierHaul") && t.getUUID("Ticket").equals(copy.getUUID("FrontierHaul"))) {
            if (t.contains("Receipts")) {
                t.remove("Receipts");
                IndustryLedger.dirty(yard.server);
            }
            copy.remove("FrontierHaulReceipts");
            return;
        }
        var ledger = t.getCompound("Receipts");
        var inventory = copy.getCompound("FrontierHaulReceipts");
        var affected = new HashSet<>(ledger.getAllKeys());
        affected.addAll(inventory.getAllKeys());
        for (String stamp : affected) {
            var a = ledger.getCompound(stamp);
            var b = inventory.getCompound(stamp);
            if (a.equals(b)) continue;
            if (a.contains("Position")) yard.dispute(stamp,a.getLong("Position"));
            if (b.contains("Position")) yard.dispute(stamp,b.getLong("Position"));
        }
        if (affected.isEmpty() && t.hasUUID("Station")) yard.dispute(t.getUUID("Station").toString(),t.getLong("Position"));
        t.putBoolean("Review",true);
        IndustryLedger.dirty(yard.server);
        player.sendSystemMessage(Component.translatable("haul.stale"));
    }

    private void dispute(String stamp, long position) {
        var site = sites.get(BlockPos.of(position));
        if (site==null || site.disputed || !site.stamp.toString().equals(stamp)) return;
        site.disputed = true;
        store(site);
        quarantine.add(site.pos);
        if (site.road!=null) site.road.freeze("Inventory receipt mismatch");
    }

    void checkLimits(Road next) {
        int lines = 1, stops = next.track.stations(), cells = next.track.rails().size();
        var chunks = new HashSet<>(next.claims.keySet());
        for (var line : roads.values()) if (IndustryLedger.same(line.home.team,next.home.team)) {
            lines++;
            stops += line.track.stations();
            cells += line.track.rails().size();
            chunks.addAll(line.claims.keySet());
        }
        require(lines<=4 && stops<=8 && cells<=4096 && chunks.size()<=512,"quota");
    }

    boolean servicePipe(BlockPos p, UUID team) {
        var pipe = p.above();
        var tank = pipe.above();
        return ClientChunks.loaded(level,pipe) && level.shouldTickBlocksAt(pipe) && IndustryLedger.owns(level,pipe,team)
                && RemoteWorks.managed(level,pipe) && RemoteWorks.managed(level,tank)
                && level.getBlockState(pipe).is(Industry.LINES.get("pipe").get())
                && level.getBlockState(tank).is(Industry.LINES.get("tank").get());
    }

    boolean inspected(Road road) {
        return road.damaged.isEmpty() && (arriving.isEmpty() || Collections.disjoint(road.footprint.keySet(),arriving));
    }

    /** The land decides who runs a line. A whole line moves at once, inside the one saved ledger. */
    void regroup() {
        int now = server.getTickCount();
        if (grouped==IndustryLedger.changes() && (now%100!=0 || scanned==now)) return;
        grouped = IndustryLedger.changes();
        scanned = now;
        for (Road road : roads.values()) {
            UUID land = holder(road.home.pos,road.home.team);
            if (land==null || !road.claims.keySet().stream()
                    .allMatch(k->IndustryLedger.owns(level,new ChunkPos(k).getWorldPosition(),land))) continue;
            // Preflight every persisted row before moving the first one. A disputed station or an
            // existing destination row must not split a train between ledgers or overwrite its cargo.
            if (!canTransfer(road,land) || !transfer(road.home.team,land,"Roads",road.id.toString())) continue;
            for (Site site : road.stations.values()) hand(site,land);
            for (BlockPos p : road.rails.keySet()) if (marks.containsKey(p)) hand(p,land);
        }
        for (Site site : sites.values()) if (site.road==null && !site.bound && !quarantine.contains(site.pos)) {
            UUID land = holder(site.pos,site.team);
            if (land!=null) hand(site,land);
        }
        for (BlockPos p : List.copyOf(marks.keySet())) if (!occupied.containsKey(p) && !quarantine.contains(p)) {
            UUID land = holder(p,marks.get(p).team());
            if (land!=null) hand(p,land);
        }
    }
    /** The present holder of this ground, or null if nothing needs to move. */
    private UUID holder(BlockPos p, UUID filed) {
        UUID land = IndustryLedger.claim(level,p);
        return land==null || IndustryLedger.UNKNOWN_CLAIM.equals(land) || land.equals(filed) ? null : land;
    }
    private boolean canTransfer(Road road, UUID land) {
        if (!canTransfer(road.home.team,land,"Roads",road.id.toString())) return false;
        for (var cells : road.footprint.values()) for (var p : cells)
            if (quarantine.contains(p) || occupied.get(p) != road) return false;
        for (var site : road.stations.values()) {
            if (site.disputed || sites.get(site.pos) != site || site.road != road
                    || !canTransfer(site.team,land,"Sites",Long.toString(site.pos.asLong()))) return false;
        }
        for (var p : road.rails.keySet()) {
            var m = marks.get(p);
            if (m == null || !canTransfer(m.team(),land,"Beams",Long.toString(p.asLong()))) return false;
        }
        return true;
    }
    // These are physical page keys. Two aliases of the same live team can have distinct saved rows.
    private boolean canTransfer(UUID from, UUID to, String page, String key) {
        return section(from,page).contains(key,Tag.TAG_COMPOUND)
                && (from.equals(to) || !section(to,page).contains(key));
    }
    private boolean transfer(UUID from, UUID to, String page, String key) {
        if (!canTransfer(from,to,page,key)) return false;
        if (from.equals(to)) return true;
        var old = section(from,page);
        section(to,page).put(key,old.getCompound(key));
        old.remove(key);
        IndustryLedger.dirty(server);
        return true;
    }
    private void hand(Site site, UUID land) {
        if (!site.disputed && transfer(site.team,land,"Sites",Long.toString(site.pos.asLong()))) site.team = land;
    }
    private void hand(BlockPos p, UUID land) {
        var m = marks.get(p);
        if (transfer(m.team(),land,"Beams",Long.toString(p.asLong())))
            marks.put(p,new Beam.Mark(land,m.facing(),m.shape(),m.part(),m.epoch()));
    }

    static void prepare(ServerTickEvent.Pre e) {
        var yard = WORLDS.get(e.getServer().overworld());
        if (yard==null) return;
        yard.regroup();
        yard.inspectChunks();
        int lines=0, stops=0, cells=0;
        Set<Long> all = new HashSet<>();
        for (var road : yard.roads.values()) {
            boolean was = road.allowed;
            road.allowed = false;
            try {
                var team = road.home.team;
                if (!road.fault.isEmpty() || !IndustryLedger.online(yard.server,team)
                        || road.train.paused() && road.overhead==null
                        || !yard.inspected(road)
                        || !RemoteWorks.active(yard.server,team)) continue;
                road.credentials();
                if (lines>=32 || stops+road.track.stations()>64 || cells+road.rails.size()>32768) continue;
                if (all.size()+road.claims.size()>4096 && all.size()+road.claims.keySet().stream()
                        .filter(k->!all.contains(k)).count()>4096) continue;
                all.addAll(road.claims.keySet());
                lines++;
                stops += road.track.stations();
                cells += road.rails.size();
                road.lastAdmission = yard.server.getTickCount();
                road.clock++;
                road.allowed = true;
            } catch (Failure failure) { road.freeze(failure.getMessage()); }
            finally { if (was!=road.allowed) yard.resync = true; }
        }
    }

    private void inspectChunks() {
        // A previously demoted holder can become writable without another
        // ChunkEvent.Load. The cosmetic bumper update must not request FULL.
        if (!deferredEnds.isEmpty() && server.getTickCount()%20==0) {
            for (long key : List.copyOf(deferredEnds)) {
                var chunk = proofs.resident(key);
                if (chunk==null || proofs.writable(chunk)) {
                    deferredEnds.remove(key);
                    if (chunk!=null) checkChunks.add(key);
                }
            }
        }
        for (long key : List.copyOf(checkChunks)) {
            checkChunks.remove(key);
            var chunk = proofs.resident(key);
            if (chunk==null) {
                if (arriving.contains(key)) checkChunks.add(key);
                continue;
            }
            arriving.remove(key);
            boolean writable = proofs.writable(chunk);
            if (writable) proofs.resetEnds(chunk);
            else deferredEnds.add(key);
            for (Road road : byChunk.getOrDefault(key,Set.of())) {
                try {
                    road.inspect(chunk);
                    if (writable) refreshStops(road,chunk);
                }
                catch (Failure failure) { road.freeze(failure.getMessage()); }
            }
        }
    }
    void refreshStops(Road road, LevelChunk loaded) {
        for (var rail : List.of(road.track.layout().getFirst(),road.track.layout().getLast())) {
            BlockPos pos = Beam.block(rail.pos());
            if (loaded!=null && !loaded.getPos().equals(new ChunkPos(pos))) continue;
            long key = ChunkPos.asLong(pos);
            var chunk = loaded!=null ? loaded : proofs.resident(key);
            if (chunk==null) continue;
            if (!proofs.writable(chunk)) { deferredEnds.add(key); continue; }
            var state = chunk.getBlockState(pos);
            if (!state.is(Haul.BEAM.get())) continue;
            var next = road.home.bound ? Beam.state(rail) : state.setValue(Beam.END,false)
                    .setValue(Beam.FACE,marks.get(pos).facing());
            if (state==next) continue;
            editing = pos;
            try { level.setBlock(pos,next,Block.UPDATE_CLIENTS); }
            finally { editing = null; }
        }
    }

    static void run(ServerTickEvent.Post e) {
        var yard = WORLDS.get(e.getServer().overworld());
        if (yard==null) return;
        for (var road : yard.roads.values()) if (road.allowed) {
            try {
                if (!IndustryLedger.online(yard.server,road.home.team) || !RemoteWorks.active(yard.server,road.home.team)) {
                    road.allowed = false;
                    yard.resync = true;
                    continue;
                }
                road.credentials();
                road.advance();
            } catch (Failure f) { road.freeze(f.getMessage()); }
            catch (RuntimeException ex) {
                road.freeze("Train state error");
                LogUtils.getLogger().error("Freight line {} stopped",road.id,ex);
            }
        }
    }

    static void report(ServerTickEvent.Post e) {
        var yard = WORLDS.get(e.getServer().overworld());
        if (yard==null) return;
        if (e.getServer().getTickCount()%5==0 || yard.resync) {
            yard.resync = false;
            yard.send();
            Panel.refresh(yard);
        }
    }
    private void send() {
        if (roads.isEmpty() && watching.isEmpty()) return;
        var frames = new HashMap<ServerPlayer,List<HaulView.Body>>();
        var cache = new HashMap<ChunkPos,List<ServerPlayer>>();
        for (var road : roads.values()) for (var body : road.picture()) {
            var chunk = new ChunkPos(BlockPos.containing(body.x(),body.y(),body.z()));
            for (var viewer : cache.computeIfAbsent(chunk,key->level.getChunkSource().chunkMap.getPlayers(key,false))) {
                var frame = frames.computeIfAbsent(viewer,k->new ArrayList<>());
                if (frame.size()<128) frame.add(body);
            }
        }
        for (var viewer : level.players()) {
            var frame = frames.get(viewer);
            if (frame!=null) {
                watching.add(viewer.getUUID());
                HaulView.send(viewer,frame);
            } else if (watching.remove(viewer.getUUID())) HaulView.send(viewer,List.of());
        }
    }

    static void protect(BlockEvent.BreakEvent event) {
        if (event.getLevel() instanceof ServerLevel l && protectedAt(l,event.getPos())) {
            event.setCanceled(true);
            event.getPlayer().displayClientMessage(Component.translatable("haul.occupied",event.getPos().toShortString()),true);
        }
    }
    static void explosion(ExplosionEvent.Detonate e) {
        if (e.getLevel() instanceof ServerLevel l) e.getAffectedBlocks().removeIf(p->protectedAt(l,p));
    }
    static void place(BlockEvent.EntityPlaceEvent e) {
        if (e.getLevel() instanceof ServerLevel l && protectedAt(l,e.getPos())) e.setCanceled(true);
    }
    static void piston(PistonEvent.Pre e) {
        if (!(e.getLevel() instanceof ServerLevel l) || l.dimension()!=Level.OVERWORLD) return;
        var yard = WORLDS.get(l);
        if (yard==null || yard.roads.isEmpty()) return;
        var resolver = e.getStructureHelper();
        if (resolver!=null && resolver.resolve()) {
            for (var p : resolver.getToPush())
                if (yard.locked(p) || yard.locked(p.relative(resolver.getPushDirection()))) { e.setCanceled(true); return; }
            if (resolver.getToDestroy().stream().anyMatch(yard::locked)) e.setCanceled(true);
        }
    }
}
