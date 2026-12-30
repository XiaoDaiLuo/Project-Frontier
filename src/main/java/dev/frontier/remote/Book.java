package dev.frontier.remote;

import com.mojang.logging.LogUtils;
import dev.frontier.core.IndustryLedger;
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
    final Fences fences;
    BlockPos exchanging;
    private final CompoundTag owners;
    private int tick = -1;
    private boolean open;
    private long order;

    Book(ServerLevel level) {
        world = level;
        server = level.getServer();
        worldId = IndustryLedger.world(server);
        owners = IndustryLedger.global(server,"remote");
        for (var key : owners.getAllKeys()) {
            UUID id = UUID.fromString(key);
            Factory factory = factory(id);
            for (String root : factory.pages.getAllKeys()) {
                var page = factory.pages.getCompound(root);
                try {
                    Unit u = new Unit(id,page);
                    check(root.equals(Long.toString(u.pos.asLong())) && worldId.equals(page.getUUID("World")),"地址错代");
                    register(factory,u);
                    u.verify();
                } catch (RuntimeException error) {
                    // Never delete a malformed or obsolete page. Preserve every
                    // original cell for manual audit and prohibit further writes.
                    page.putString("Fault","数据或工艺版本异常");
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
                    freeze(u,"缺少有效交接凭据");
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
        String status = "停机";
        Factory(UUID id) {
            team = id;
            data = IndustryLedger.account(server,id,"remote");
            if (!data.contains("Units")) data.put("Units",new CompoundTag());
            pages = data.getCompound("Units");
            check(data.get("Units") == pages,"分厂账页损坏");
        }
        void rebuild() {
            links = (int)units.values().stream().filter(Unit::transport).count();
            machines = units.size() - links;
            chunks = (int)units.values().stream().flatMap(u -> u.claims.keySet().stream()).distinct().count();
            inventoryBytes = units.values().stream().mapToLong(Unit::inventoryBytes).sum();
            flow = new Flow(world,units.values());
            seen.clear();
        }
        void validate(Collection<Unit> adding) {
            check(!damaged,"本队有待核对的登记记录");
            List<Unit> all = new ArrayList<>(units.values());
            all.addAll(adding);
            int lines = (int)all.stream().filter(Unit::transport).count();
            check(lines <= 1024 && all.size()-lines <= 128,"托管名额不足，每队 128 台与 1024 格管带");
            check(all.stream().flatMap(u -> u.claims.keySet().stream()).distinct().count() <= 512,"占地区块超过 512");
            long needed = all.stream().mapToLong(Unit::inventoryBytes).sum();
            check(needed <= 4L<<20,"队内库存预留超过 4 MiB，请减少箱体数量");
            long others = teams.values().stream().filter(f -> f != this).mapToLong(f -> f.inventoryBytes).sum();
            check(needed + others <= 32L<<20,"全服库存预留超过 32 MiB，暂缓新增");
            new Flow(world,all);
        }

        void inspect() {
            var claims = new HashMap<Long,Long>();
            var checkCells = new HashMap<Long,LevelChunk>();
            for (Unit u : units.values()) {
                u.ready = false;
                if (u.page.contains("Fault")) continue;
                if (u.page.getLong("Epoch") != IndustryLedger.epoch(server,team)) {
                    freeze(u,"团队代次已变"); continue;
                }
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
                        return team.equals(IndustryLedger.claim(world,at)) ? IndustryLedger.claimEpoch(world,at) : 0L;
                    });
                    if (epoch <= 0 || epoch != entry.getValue()) { freeze(u,"领地改变，请原队现场复验"); break; }
                }
                if (u.page.contains("Fault")) continue;
                if (!checkCells.isEmpty()) for (var cell : u.cells.entrySet()) {
                    var chunk = checkCells.get(ChunkPos.asLong(cell.getKey()));
                    if (chunk == null) continue;
                    if (!Site.signature(chunk.getBlockState(cell.getKey())).equals(cell.getValue())) {
                        freeze(u,"现场结构变动"); break;
                    }
                    if (cell.getKey().equals(u.pos)) {
                        BlockEntity be = chunk.getBlockEntity(u.pos);
                        if (!Site.matches(Book.this,u,be)) {
                            freeze(u,"现场外壳或登记号不符"); break;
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
            status = "值守";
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
            status = "结算异常，停止交接";
            for (Unit u : units.values()) freeze(u,status);
            damaged = true;
            LogUtils.getLogger().error("Delegated line stopped for {}",team,ex);
        }
    }

    Factory factory(UUID team) {
        var f = teams.get(team);
        if (f != null && f.data == IndustryLedger.account(server,team,"remote")) return f;
        // TransferRules allows a detached clock to change accounts. Never write
        // into the old reference, even for the first tick after a team transfer.
        if (f != null && (!f.pages.isEmpty() || !f.units.isEmpty())) {
            f.damaged = true;
            f.admitted = false;
            return f;
        }
        f = new Factory(team);
        teams.put(team,f);
        return f;
    }

    void begin() {
        if (tick == server.getTickCount()) return;
        tick = server.getTickCount();
        // ServerTickEvent.Pre precedes TickRateManager.tick(). runsNormally()
        // here is last tick's value, including on the first /tick freeze or step.
        var rate = world.tickRateManager();
        open = !rate.isFrozen() || rate.frozenTicksToRun() > 0;
        for (var f : teams.values()) { f.admitted = false; f.status = "离线或许可暂停"; }
        if (!open) return;
        Set<UUID> online = new LinkedHashSet<>();
        for (var p : server.getPlayerList().getPlayers()) {
            UUID team = IndustryLedger.team(p);
            if (team != null) online.add(team);
        }
        var queue = new ArrayList<Factory>();
        for (UUID team : online) if (IndustryLedger.unlocked(server,team,"M4")) queue.add(factory(team));
        queue.sort(Comparator.comparingLong(f -> f.last));
        int machines = 0, lines = 0, chunks = 0;
        for (Factory f : queue) {
            if (f.damaged) { f.status = "账目封存"; continue; }
            if (machines + f.machines > 1024 || lines + f.links > 8192 || chunks + f.chunks > 4096) {
                f.status = "服务器限流"; continue;
            }
            chunks += f.chunks;
            machines += f.machines;
            lines += f.links;
            try { f.prepare(); } catch (RuntimeException e) { f.fail(e); }
        }
    }

    void end() {
        if (open) {
            for (Factory f : teams.values()) if (active(f.team)) {
                try { f.commit(); } catch (RuntimeException ex) { f.fail(ex); }
            }
        }
        open = false;
        control.finish();
    }

    boolean active(UUID team) {
        var f = teams.get(team);
        return open && f != null && f.admitted && tick == server.getTickCount()
                && f.data == IndustryLedger.account(server,team,"remote") && IndustryLedger.online(server,team)
                && IndustryLedger.unlocked(server,team,"M4");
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
        if (!u.ready || index.get(u.pos) != u || !active(u.team) ||
                u.page.getLong("Epoch") != IndustryLedger.epoch(server,u.team)) return false;
        for (var c : u.claims.entrySet()) {
            var p = new ChunkPos(c.getKey()).getWorldPosition();
            if (!u.team.equals(IndustryLedger.claim(world,p)) || c.getValue() != IndustryLedger.claimEpoch(world,p)) {
                freeze(u,"领地改变，请原队现场复验"); return false;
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
        for (var cell : u.cells.keySet()) check(!index.containsKey(cell),"登记冲突");
        f.units.put(u.pos,u);
        for (var cell : u.cells.keySet()) index.put(cell,u);
    }

    void take(Factory f, Unit u) {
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
                freeze(u,"接管未闭合"); throw ex;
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
        check(!f.damaged && units.size() == replacements.size(),"交还准备不完整");
        for (Unit u : units) {
            check(!u.external() && !u.page.contains("Fault") && fences.confirms(u)
                    && f.pages.get(Long.toString(u.pos.asLong())) == u.page,"交接凭据已失效");
        }
        boolean committed = false;
        try {
            for (Unit u : units) {
                u.ready = false;
                fences.write(u,true);
            }
            for (Unit u : units) f.pages.remove(Long.toString(u.pos.asLong()));
            IndustryLedger.dirty(server);
            if (IndustryLedger.checkpoint(server) == 0) throw new IllegalStateException("主账未写稳，禁止交还");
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
                    if (!fences.confirms(u)) freeze(u,"交还未写稳");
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
        Factory f = factory(team);
        var u = index.get(pos);
        if (u == null) {
            check(enabled,"未登记");
            u = Site.inspect(this,player,team,pos,true);
            f.validate(List.of(u));
            take(f,u);
        } else {
            check(u.external() && team.equals(u.team) && u.pos.equals(pos),"非本队设备");
            // A bench or upload port renews through its own on-site panel.
            // Its owner is still responsible for renewing the domain binding.
            check(!f.damaged && !fences.sealed.contains(pos),"已封存");
            Site.verify(this,player,u,true);
            check(!u.page.contains("Fault") || u.page.getString("Fault").startsWith("领地改变")
                    || Site.NEEDS_BINDING.equals(u.page.getString("Fault")),"已封存");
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
