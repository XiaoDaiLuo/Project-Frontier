package dev.frontier.remote;

import com.mojang.logging.LogUtils;
import dev.frontier.core.IndustryLedger;
import dev.frontier.research.Research;
import dev.frontier.vault.Vault;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import static dev.frontier.remote.Unit.check;

/** Address and scheduling indexes are scoped to exactly one overworld instance. */
final class Book {
    final ServerLevel world;
    final MinecraftServer server;
    final UUID worldId;
    final Map<BlockPos,Unit> index = new HashMap<>();
    final Map<UUID,Factory> teams = new LinkedHashMap<>();
    final Control control = new Control(this);
    final EndpointTickets tickets;
    final Fences fences;
    BlockPos exchanging;
    private final CompoundTag owners;
    private final Map<UUID,ServerPlayer> representatives = new HashMap<>();
    private int tick = -1, grouped = -1;
    private boolean open;
    private long order;

    Book(ServerLevel level) {
        world = level;
        server = level.getServer();
        tickets = new EndpointTickets(this);
        worldId = IndustryLedger.world(server);
        owners = IndustryLedger.global(server,"remote");
        for (var key : owners.getAllKeys()) {
            UUID id = UUID.fromString(key);
            Factory factory = factory(id);
            for (String root : factory.pages.getAllKeys()) {
                var page = factory.pages.getCompound(root);
                try {
                    Unit u = new Unit(id,page);
                    check(root.equals(Long.toString(u.pos.asLong())) && worldId.equals(page.getUUID("World")),"设备记录和当前世界对不上");
                    register(factory,u);
                    u.verify();
                    if (u.migrate()) IndustryLedger.dirty(server);
                } catch (RuntimeException error) {
                    // Never delete a malformed or obsolete page. Preserve every
                    // original cell for manual audit and prohibit further writes.
                    page.putString("Fault","数据或工艺版本不对");
                    factory.damaged = true;
                    for (String cell : page.getCompound("Cells").getAllKeys())
                        factory.blocked.add(BlockPos.of(Long.parseLong(cell)));
                    factory.blocked.add(BlockPos.of(Long.parseLong(root)));
                    IndustryLedger.dirty(server);
                    LogUtils.getLogger().error("Cannot open delegated machine {}",root,error);
                }
            }
        }
        fences = new Fences(this);
        for (Factory factory : teams.values()) {
            fences.sealed.addAll(factory.blocked);
            for (Unit u : factory.units.values()) {
                if (!fences.confirms(u) || u.cells.keySet().stream().anyMatch(fences.sealed::contains))
                    freeze(u,"找不到有效的交接记录");
                else if (u.external() && !u.page.contains("External") && !u.page.contains("Fault"))
                    freeze(u,Site.NEEDS_BINDING);
            }
            if (!factory.damaged) factory.rebuild();
        }
    }

    final class Factory {
        final UUID team;
        final CompoundTag data, pages;
        final Map<BlockPos,Unit> units = new LinkedHashMap<>();
        final Set<BlockPos> blocked = new HashSet<>();
        final Map<Long,java.lang.ref.WeakReference<LevelChunk>> seen = new HashMap<>();
        Flow flow;
        boolean damaged, admitted;
        int machines, links, chunks;
        int committed = -1;
        long last, inventoryBytes;
        String status = "停机", mergePause;
        Factory(UUID id) {
            team = id;
            data = IndustryLedger.pages(server,id,"remote");
            if (!data.contains("Units")) data.put("Units",new CompoundTag());
            pages = data.getCompound("Units");
            check(data.get("Units") == pages,"托管记录损坏");
        }
        void rebuild() {
            links = (int)units.values().stream().filter(Unit::transport).count();
            machines = units.size() - links;
            chunks = (int)units.values().stream().flatMap(u -> u.claims.keySet().stream()).distinct().count();
            inventoryBytes = units.values().stream().mapToLong(Unit::inventoryBytes).sum();
            // An invalid historical line must still be recoverable on site.
            // Keep the balances and allow giving back individual machines.
            try {
                flow = new Flow(world,units.values());
                mergePause = null;
            } catch (IllegalArgumentException e) {
                flow = null;
                mergePause = e.getMessage();
            }
            seen.clear();
        }
        private static long quota(Collection<Unit> all) {
            int lines = (int)all.stream().filter(Unit::transport).count();
            check(lines <= 1024 && all.size()-lines <= 128,"托管名额不够：每队最多 128 台设备、1024 格传送带和管道");
            check(all.stream().flatMap(u -> u.claims.keySet().stream()).distinct().count() <= 512,"托管设备占用超过 512 个区块");
            long needed = all.stream().mapToLong(Unit::inventoryBytes).sum();
            check(needed <= 4L<<20,"本队托管的库存数据超过 4 MiB，请减少箱子数量");
            return needed;
        }
        void validate(Collection<Unit> adding) {
            check(!damaged,"本队有一条登记记录需要先核对");
            List<Unit> all = new ArrayList<>(units.values());
            all.addAll(adding);
            long others = 0;
            for (var f : teams.values()) if (f != this) {
                if (IndustryLedger.same(f.team,team)) all.addAll(f.units.values());
                else others += f.inventoryBytes;
            }
            long needed = quota(all);
            check(needed + others <= 32L<<20,"全服托管的库存数据超过 32 MiB，暂时不能新增");
            new Flow(world,all);
        }

        void inspect() {
            var claims = new HashMap<Long,Long>();
            var checkCells = new HashMap<Long,LevelChunk>();
            for (Unit u : units.values()) {
                u.ready = false;
                String fault = u.page.getString("Fault");
                // Earlier versions locked a machine as soon as its owner formed a party.
                if ((fault.startsWith("领地改变") || fault.equals("队伍信息已变化")) && u.claims.keySet().stream()
                        .allMatch(k -> IndustryLedger.owns(world,new ChunkPos(k).getWorldPosition(),team))) {
                    u.page.remove("Fault");
                    IndustryLedger.dirty(server);
                }
                if (u.page.contains("Fault")) continue;
                for (var entry : u.claims.entrySet()) {
                    long chunk = entry.getKey();
                    long epoch = claims.computeIfAbsent(chunk,k -> {
                        BlockPos at = new ChunkPos(k).getWorldPosition();
                        LevelChunk actual = Site.loaded(world,at);
                        var old = seen.get(k);
                        if (actual == null) seen.remove(k);
                        else if (old == null || old.get() != actual) {
                            seen.put(k,new java.lang.ref.WeakReference<>(actual));
                            checkCells.put(k,actual);
                        }
                        return IndustryLedger.owns(world,at,team) ? IndustryLedger.claimEpoch(world,at) : 0L;
                    });
                    if (epoch <= 0) { freeze(u,"领地改变了，请原队到现场重新检查"); break; }
                }
                if (u.page.contains("Fault")) continue;
                if (!checkCells.isEmpty()) for (var cell : u.cells.entrySet()) {
                    var chunk = checkCells.get(ChunkPos.asLong(cell.getKey()));
                    if (chunk == null) continue;
                    if (!Site.signature(chunk.getBlockState(cell.getKey())).equals(cell.getValue())) {
                        freeze(u,"现场的机器或结构被改动过"); break;
                    }
                    if (cell.getKey().equals(u.pos)) {
                        BlockEntity be = chunk.getBlockEntity(u.pos);
                        if (!Site.matches(Book.this,u,be)) {
                            freeze(u,"现场机身和登记的不一致"); break;
                        }
                    }
                }
                u.ready = !u.page.contains("Fault") && !u.page.getBoolean("Paused");
            }
        }

        void direct(Unit src, boolean charge) {
            int n = src.sockets.size();
            int start = n == 0 ? 0 : Math.floorMod(data.getLong("Clock")+src.pos.hashCode(),n);
            for (int k = 0; k < n && src.work.extract(Integer.MAX_VALUE,true) > 0; k++) {
                var port = src.sockets.get((start+k)%n);
                var at = port.pos().relative(port.face());
                var dst = index.get(at);
                if (dst == null || dst == src || !dst.ready || !team.equals(dst.team)) continue;
                var side = port.face().getOpposite();
                if (charge != dst.work.storage()) continue;
                if (dst.external()) {
                    var socket = RemoteWorks.power(world,team,at,side);
                    if (socket != null && socket.canReceive()) {
                        int offer = src.work.extract(Integer.MAX_VALUE,true);
                        int got = socket.receiveEnergy(offer,false);
                        if (got > 0) src.work.extract(got,false);
                    }
                } else if (dst.matches(at,side,"power")) src.work.transfer(dst.work);
            }
        }

        void prepare() {
            inspect();
            admitted = true;
            status = "托管中";
            last = ++order;
            if (units.isEmpty()) return;
            // All native callbacks see one shared input/output budget. Generation
            // is once, before M2 sampling. Deferred cabinet top-up happens last.
            for (Unit u : units.values()) if (u.ready) {
                u.work.begin();
                if (u.kind == Unit.Kind.SOURCE) u.run(server);
            }
            for (Unit u : units.values()) if (u.ready && u.kind == Unit.Kind.SOURCE) direct(u,false);
            for (Unit u : units.values()) if (u.ready && u.kind == Unit.Kind.STORE) direct(u,false);
        }

        void commit() {
            if (!units.isEmpty()) {
                inspect();
                for (Unit u : units.values()) if (u.ready && u.kind == Unit.Kind.SOURCE) direct(u,true);
                for (Unit u : units.values()) if (u.ready) {
                    if (u.kind == Unit.Kind.MILL || u.kind == Unit.Kind.DRILL || u.kind == Unit.Kind.PUMP) u.run(server);
                    if (u.kind == Unit.Kind.UPLOAD) Vault.remoteTick(world,team,u.pos);
                }
                flow.advance();
            }
            data.putLong("Clock",Math.incrementExact(data.getLong("Clock")));
            IndustryLedger.dirty(server);
            committed = tick;
        }

        void fail(RuntimeException ex) {
            admitted = false;
            status = "结算出错，已停止交接";
            for (Unit u : units.values()) freeze(u,status);
            damaged = true;
            LogUtils.getLogger().error("Delegated line stopped for {}",team,ex);
        }
    }

    Factory factory(UUID team) {
        var f = teams.get(team);
        if (f != null && f.data == IndustryLedger.pages(server,team,"remote")) return f;
        // Never write into a reference the ledger no longer saves.
        if (f != null && (!f.pages.isEmpty() || !f.units.isEmpty())) {
            f.damaged = true;
            f.admitted = false;
            return f;
        }
        f = new Factory(team);
        teams.put(team,f);
        return f;
    }

    /** Every register that belongs to this team now, including those begun before a party formed. */
    List<Factory> registers(UUID team) {
        var found = new ArrayList<Factory>();
        for (var f : teams.values()) if (!f.pages.isEmpty() && IndustryLedger.same(f.team,team)) found.add(f);
        if (found.isEmpty()) found.add(factory(team));
        return found;
    }

    /** New machines join the largest existing register, so old and new lines still connect. */
    Factory home(UUID team) {
        return Collections.max(registers(team),Comparator.comparingInt(f -> f.pages.size()));
    }

    /** Allow a team merge or the return of the original FTB claim after a
     * member leaves. A new claimant does not inherit off-site inventories. */
    private void regroup() {
        if (grouped == IndustryLedger.changes() && tick % 100 != 0) return;
        grouped = IndustryLedger.changes();
        var incoming = new LinkedHashMap<Factory,List<Unit>>();
        for (var f : teams.values()) if (f.flow != null) f.mergePause = null;
        for (Factory f : List.copyOf(teams.values())) if (!f.damaged) for (Unit u : List.copyOf(f.units.values())) {
            UUID land = IndustryLedger.claim(world,u.pos);
            boolean authorized = IndustryLedger.same(land,f.team)
                    || (u.page.hasUUID("Custodian") && IndustryLedger.same(land,u.page.getUUID("Custodian")));
            if (!authorized || !u.claims.keySet().stream()
                    .allMatch(k -> IndustryLedger.owns(world,new ChunkPos(k).getWorldPosition(),land))) {
                if (!u.page.contains("Fault")) freeze(u,"领地改变了，请原队到现场重新检查");
                continue;
            }
            if (land.equals(f.team)) continue;
            Factory next = factory(land);
            String key = Long.toString(u.pos.asLong());
            if (next.damaged || f.pages.get(key) != u.page || next.pages.contains(key)) continue;
            incoming.computeIfAbsent(next,ignored -> new ArrayList<>()).add(u);
        }
        var touched = new LinkedHashSet<Factory>();
        for (var entry : incoming.entrySet()) {
            Factory next = entry.getKey();
            var all = new ArrayList<>(next.units.values());
            all.addAll(entry.getValue());
            try {
                // The two sides of a loop can each have been valid separately.
                // Test the entire prospective register before moving any page.
                Factory.quota(all);
                new Flow(world,all);
            } catch (IllegalArgumentException e) {
                for (var u : entry.getValue()) teams.get(u.team).mergePause = e.getMessage();
                continue;
            }
            for (var u : entry.getValue()) {
                Factory f = teams.get(u.team);
                move(f,next,u);
                touched.add(f);
                touched.add(next);
            }
        }
        for (Factory f : touched) f.rebuild();
        if (!touched.isEmpty()) IndustryLedger.dirty(server);
    }

    private void move(Factory f, Factory next, Unit u) {
        UUID land = next.team;
        String key = Long.toString(u.pos.asLong());
        next.pages.put(key,u.page);
        f.pages.remove(key);
        f.units.remove(u.pos);
        next.units.put(u.pos,u);
        u.ready = false;
        // Legacy pages have no custody field. Preserve their original register
        // once, before changing the current team for the first time.
        if (!u.page.hasUUID("Custodian")) u.page.putUUID("Custodian",f.team);
        u.follow(land);
        owners.putBoolean(land.toString(),true);
        if (u.page.hasUUID("External")) {
            if (u.kind == Unit.Kind.BENCH) Research.follow(world,u.pos,land,u.page.getUUID("External"));
            if (u.kind == Unit.Kind.UPLOAD) Vault.follow(server,u.pos,land,u.page.getUUID("External"));
        }
    }

    void begin() {
        if (tick == server.getTickCount()) return;
        tick = server.getTickCount();
        regroup();
        // ServerTickEvent.Pre precedes TickRateManager.tick(). runsNormally()
        // here is last tick's value, including on the first /tick freeze or step.
        var rate = world.tickRateManager();
        open = !rate.isFrozen() || rate.frozenTicksToRun() > 0;
        representatives.clear();
        for (var f : teams.values()) { f.admitted = false; f.status = "暂停：全队离线或缺少许可"; }
        if (!open) { tickets.update(Set.of(),tick); return; }
        Set<UUID> online = new LinkedHashSet<>();
        for (var p : server.getPlayerList().getPlayers()) {
            UUID team = IndustryLedger.team(p);
            if (team != null && online.add(team)) representatives.put(team,p);
        }
        tickets.update(online,tick);
        var queue = new ArrayList<Factory>();
        for (UUID team : online) if (IndustryLedger.unlocked(server,team,"M4")) queue.addAll(registers(team));
        queue.sort(Comparator.comparingLong(f -> f.last));
        int machines = 0, lines = 0, chunks = 0;
        for (Factory f : queue) {
            if (f.damaged) { f.status = "记录异常，已锁定"; continue; }
            if (f.mergePause != null || f.flow == null && !f.units.isEmpty()) {
                f.status = "暂停托管 · " + Objects.requireNonNullElse(f.mergePause,"请检查相连设备");
                continue;
            }
            if (machines + f.machines > 1024 || lines + f.links > 8192 || chunks + f.chunks > 4096) {
                f.status = "服务器繁忙，稍后处理"; continue;
            }
            chunks += f.chunks;
            machines += f.machines;
            lines += f.links;
            try { f.prepare(); } catch (RuntimeException e) { f.fail(e); }
        }
    }

    void end() {
        if (open) {
            for (Factory f : teams.values()) if (f.admitted && active(f.team)) {
                try { f.commit(); } catch (RuntimeException ex) { f.fail(ex); }
            }
        }
        open = false;
        control.finish();
    }

    private boolean entitled(UUID team) {
        if (!open || tick != server.getTickCount() || !IndustryLedger.unlocked(server,team,"M4")) return false;
        // Revalidate one actual member per port call. Do not cache a boolean
        // that survives a logout or a team change within the tick.
        UUID owner = IndustryLedger.holder(team);
        var known = representatives.get(owner);
        if (known != null && IndustryLedger.member(known,team)) return true;
        for (var p : server.getPlayerList().getPlayers()) if (IndustryLedger.member(p,team)) {
            representatives.put(owner,p);
            return true;
        }
        return false;
    }

    boolean active(UUID team) {
        if (!entitled(team)) return false;
        var exact = teams.get(team);
        if (exact != null && exact.admitted) return true;
        for (var f : teams.values()) if (f.admitted && IndustryLedger.same(f.team,team)) return true;
        return false;
    }

    // During a tick only the previous completed step is observable. Between
    // ticks the sample must be from this exact tick. Never use a persisted rate
    // to claim a machine ran after throttling, a restart, or a missed commit.
    boolean fresh(Unit u) {
        var f = teams.get(u.team);
        return tick == server.getTickCount() && !world.tickRateManager().isFrozen()
                && f != null && f.admitted && !f.damaged && u.ready && f.committed == u.sampleTick
                && (f.committed == tick || open && tick - f.committed == 1)
                && f.units.get(u.pos) == u && f.data.get("Units") == f.pages
                && f.pages.get(Long.toString(u.pos.asLong())) == u.page
                && !u.page.contains("Fault") && !u.page.getBoolean("Paused")
                && !u.work.data.getBoolean("paused") && fences.confirms(u);
    }

    boolean live(Unit u) {
        var register = teams.get(u.team);
        if (!u.ready || index.get(u.pos) != u || register == null || !register.admitted || !entitled(u.team)) return false;
        for (var c : u.claims.entrySet()) {
            var p = new ChunkPos(c.getKey()).getWorldPosition();
            if (!IndustryLedger.owns(world,p,u.team)) {
                freeze(u,"领地改变了，请原队到现场重新检查"); return false;
            }
        }
        return true;
    }
    boolean locked(BlockPos pos) { return index.containsKey(pos) || fences.sealed.contains(pos); }

    void freeze(Unit u, String reason) {
        u.ready = false;
        u.page.putString("Fault",reason);
        IndustryLedger.dirty(server);
    }

    private void register(Factory f, Unit u) {
        for (var cell : u.cells.keySet()) check(!index.containsKey(cell),"这个位置已经登记过了");
        f.units.put(u.pos,u);
        for (var cell : u.cells.keySet()) index.put(cell,u);
    }

    void take(Factory f, Unit u) {
        // Only a confirmed, all-cells-claimed handoff changes personal operation
        // into team custody. Previewing an ordinary machine does not modify it.
        u.follow(f.team);
        owners.putBoolean(f.team.toString(),true);
        u.page.putLong("Start",f.data.getLong("Clock"));
        if (!u.external()) fences.write(u,false);
        f.pages.put(Long.toString(u.pos.asLong()),u.page);
        register(f,u);
        IndustryLedger.dirty(server);
        if (!u.external()) {
            try {
                var state = Site.local(world,u.pos).getBlockState(u.pos);
                Site.install(this,u,new Shell(u.pos,state,worldId,u.id));
            } catch (RuntimeException ex) {
                freeze(u,"接手托管时出错，过程没做完"); throw ex;
            }
        }
    }

    private void unindex(Factory f, Unit u) {
        u.ready = false;
        f.units.remove(u.pos);
        for (BlockPos p : u.cells.keySet()) index.remove(p,u);
    }

    /** Keep every shell closed until the joint ledger has durably surrendered
     * the entire batch. The chunk stamp and inventory then save in one image.
     * A failed or interrupted handoff must never mint a replacement from evidence. */
    void giveBack(Factory f, List<Unit> units, List<BlockEntity> replacements) {
        check(!f.damaged && units.size() == replacements.size(),"停止托管的准备没做完");
        for (Unit u : units) {
            check(!u.external() && !u.page.contains("Fault") && fences.confirms(u)
                    && f.pages.get(Long.toString(u.pos.asLong())) == u.page,"交接记录已失效");
        }
        boolean committed = false;
        try {
            for (Unit u : units) {
                u.ready = false;
                fences.write(u,true);
            }
            for (Unit u : units) f.pages.remove(Long.toString(u.pos.asLong()));
            IndustryLedger.dirty(server);
            if (IndustryLedger.checkpoint(server) == 0) throw new IllegalStateException("存档还没保存好，暂时不能停止托管");
            committed = true;
            for (int i=0; i<units.size(); i++) {
                var u = units.get(i);
                var chunk = Site.local(world,u.pos);
                Site.install(this,u,replacements.get(i));
                fences.mark(chunk,u);
                unindex(f,u);
            }
        } catch (RuntimeException ex) {
            for (Unit u : units) if (index.get(u.pos) == u) {
                if (!committed) {
                    f.pages.put(Long.toString(u.pos.asLong()),u.page);
                    if (!fences.confirms(u)) freeze(u,"停止托管的记录还没保存好");
                } else {
                    fences.sealed.addAll(u.cells.keySet());
                    unindex(f,u);
                }
            }
            IndustryLedger.dirty(server);
            throw ex;
        }
    }

    void toggle(ServerPlayer player, BlockPos pos, boolean enabled) {
        UUID team = IndustryLedger.team(player);
        Site.authority(player,team,pos);
        var u = index.get(pos);
        Factory f = u == null ? home(team) : factory(u.team);
        if (u == null) {
            check(enabled,"还没登记托管");
            u = Site.inspect(this,player,f.team,pos,true);
            f.validate(List.of(u));
            take(f,u);
        } else {
            check(u.external() && IndustryLedger.same(team,u.team) && u.pos.equals(pos),"不是本队设备");
            // A bench or upload port renews through its own on-site panel.
            // Its owner is still responsible for renewing the domain binding.
            check(!f.damaged && !fences.sealed.contains(pos),"已锁定");
            Site.verify(this,player,u,true);
            check(!u.page.contains("Fault") || u.page.getString("Fault").startsWith("领地改变")
                    || Site.NEEDS_BINDING.equals(u.page.getString("Fault")),"已锁定");
            long epoch = Site.editable(player,team,pos);
            if (u.page.contains("Fault") || u.claims.get(ChunkPos.asLong(pos)) != epoch) {
                u.ready = false;
                u.claims.put(ChunkPos.asLong(pos),epoch);
                u.page.getCompound("Claims").putLong(Long.toString(ChunkPos.asLong(pos)),epoch);
                u.page.remove("Fault");
            }
            if (enabled) {
                u.page.remove("Paused");
                IndustryLedger.dirty(server);
                return;
            }
            // These devices have no native balance to release. Their owner
            // changes the domain flag on the same thread and same ledger.
            f.pages.remove(Long.toString(pos.asLong()));
            unindex(f,u);
            IndustryLedger.dirty(server);
        }
        f.rebuild();
    }
}
