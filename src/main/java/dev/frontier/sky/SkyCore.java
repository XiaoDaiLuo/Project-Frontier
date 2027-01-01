package dev.frontier.sky;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import static dev.frontier.sky.SkySite.*;
import static dev.frontier.sky.SkyOrders.*;

/**
 * The only ticker in a Zenith. Every order is an irreversible delivery, so
 * stopping and starting a line never copies items back into an inventory.
 */
public final class SkyCore extends BlockEntity {
    private static final Set<SkyCore> LIVE = Collections.newSetFromMap(new WeakHashMap<>());
    private final SkyAssembly assembly;
    private final BlockPos[] ports = new BlockPos[8];
    private final SkyDock[] docks = new SkyDock[8];
    private final CompoundTag[] rescues = new CompoundTag[8];
    private final Map<UUID,Integer> souvenirs = new HashMap<>();
    private final long[] days = new long[4];
    private UUID team, project, flight, founder;
    // Short-lived, server-only intent. Reopening a world or changing teams cancels it.
    private UUID proposedTeam;
    private long proposalEnds;
    private int phase, rounds, ticksLeft, onTime;
    private boolean paused, commissioned, delayed, rescan = true, operational;
    private long lastCheck = Long.MIN_VALUE;
    private Problem fault = GOOD;
    // The remote renderer receives only visual state, never owners or inventories.
    private boolean visible;
    private int lastVisual = -1, lastShape = -1;
    private long launchTick = -1;
    long lastLaunch() { return launchTick; }
    private int lightMask = -1;
    private long retry;

    public SkyCore(BlockPos pos, BlockState state) {
        super(Sky.CORE.get(),pos,state);
        assembly = new SkyAssembly(pos);
        for (int i = 0; i < ports.length; i++) ports[i] = pos.offset(SkyOrders.anchor(i));
    }
    @Override public void onLoad() {
        super.onLoad();
        if (level instanceof ServerLevel) LIVE.add(this);
        rescan = true;
        operational = false;
    }
    @Override public void setRemoved() {
        if (level instanceof ServerLevel) LIVE.remove(this);
        operational = false;
        super.setRemoved();
    }
    @Override public void onChunkUnloaded() {
        if (level instanceof ServerLevel) LIVE.remove(this);
        operational = false;
        super.onChunkUnloaded();
    }
    @Override public boolean onlyOpCanSetNbt() { return true; }

    /** Trigger a fresh check on removal, even by another mod, before any more transfers. */
    static void removed(ServerLevel w, BlockPos p) {
        if (w.restoringBlockSnapshots) return;
        for (SkyCore c : LIVE) {
            if (c.level != w || c.isRemoved() || c.assembly.removing || !c.assembly.present()) continue;
            var at = c.worldPosition;
            if (Math.abs(p.getX()-at.getX()) > RADIUS || Math.abs(p.getZ()-at.getZ()) > RADIUS ||
                p.getY()<at.getY() || p.getY()>=at.getY()+HEIGHT) continue;
            for (int i = 0; i < 8; i++) if (c.ports[i].equals(p) && c.docks[i] != null &&
                    Objects.equals(c.project,c.docks[i].projectId())) {
                c.rescues[i] = c.docks[i].saveWithoutMetadata(w.registryAccess());
                c.dirty();
            }
            c.operational = false;
            c.rescan = true;
            c.lightMask = -1;
            c.retry = 0;
        }
    }

    @Nullable public static SkyCore live(ServerLevel w,BlockPos p,UUID id) {
        if (id == null || p == null || !w.hasChunkAt(p)) return null;
        return w.getBlockEntity(p) instanceof SkyCore c && !c.isRemoved() && id.equals(c.project) ? c : null;
    }
    boolean access(int sector) {
        if (sector < 0 || sector >= 8 || team == null || phase == 0 || !operational || paused ||
            assembly.repair || assembly.removing || isRemoved() || !(level instanceof ServerLevel w)) return false;
        if (lastCheck + 1 < w.getGameTime() || !w.shouldTickBlocksAt(worldPosition) || !owns(w,worldPosition,team)) return false;
        var d = docks[sector];
        return d != null && !d.isRemoved() && d.tier() == phase && project.equals(d.projectId());
    }
    boolean locked() { return assembly.present(); }
    SkyAssembly blueprint() { return assembly; }
    boolean allowed(ServerPlayer p) {
        return !isRemoved() && p.serverLevel() == level && ClaimAccess.canEdit(p,worldPosition)
            && (team == null || IndustryLedger.same(team,SkySite.team(p)));
    }
    int tier() { return phase; }
    int rounds() { return rounds; }
    int onTime() { return onTime; }
    boolean lit() { return visible; }
    UUID projectId() { return project; }
    UUID gridTeam() { return team; }
    private void dirty() {
        if (level instanceof ServerLevel w) w.blockEntityChanged(worldPosition);
    }
    private void sync(ServerLevel w) {
        visible = operational && !paused && !assembly.removing && !assembly.repair;
        int next = phase | (rounds << 4) | (visible ? 1 << 10 : 0) | (commissioned ? 1 << 11 : 0);
        // A pinned chart needs the completed stages and the one in motion.
        // Do not stream the construction cursor or player/stock data every tick.
        int shape = assembly.mask() | ((assembly.active()+1)<<25);
        if (next == lastVisual && shape == lastShape) return;
        lastVisual = next;
        lastShape = shape;
        w.sendBlockUpdated(worldPosition,getBlockState(),getBlockState(),Block.UPDATE_CLIENTS);
    }
    private void stop(Problem problem) {
        fault = problem;
        operational = false;
        if (level instanceof ServerLevel w) {
            if (problem.code()==ENTITY || problem.code()==NO_CREW || problem.code()==OCCUPIED ||
                    problem.code()==DENIED || problem.code()==NO_RIGHTS || problem.code()==BROKEN) retry = w.getGameTime() + 10;
            sync(w);
        }
    }
    private void say(ServerPlayer p,String line) { p.displayClientMessage(Component.literal(line),false); }
    private void teamMessage(ServerLevel w,String line) {
        for (var p : w.getServer().getPlayerList().getPlayers()) if (IndustryLedger.same(team,SkySite.team(p))) say(p,line);
    }
    private void sound(ServerLevel w,BlockPos pos,float pitch) {
        w.playSound(null,pos,SoundEvents.AMETHYST_BLOCK_CHIME,SoundSource.BLOCKS,1.0f,pitch);
    }
    void chime(int i) {
        if (level instanceof ServerLevel w && i >= 0 && i < 8) sound(w,ports[i],1.2f+i*.07f);
    }
    void open(ServerPlayer actor,int sector) {
        if (!near(actor,sector)) return;
        actor.openMenu(new SimpleMenuProvider((id,inv,p) -> new SkyMenu(id,inv,this,sector),
            Component.literal("天穹枢纽")),b -> { b.writeBlockPos(worldPosition); b.writeByte(sector); });
    }
    boolean near(ServerPlayer actor,int sector) {
        if (sector < -1 || sector > 7 || !allowed(actor) || actor.serverLevel().getBlockEntity(worldPosition)!=this) return false;
        var pos = sector == -1 ? worldPosition : ports[sector];
        return pos.closerToCenterThan(actor.position(),8) && ClaimAccess.canEdit(actor,pos)
            && (sector == -1 || actor.serverLevel().getBlockEntity(pos) instanceof SkyDock d && project != null && project.equals(d.projectId()));
    }
    boolean start(ServerPlayer p) {
        if (!allowed(p)) {
            if (project != null && p.getUUID().equals(founder)) offerHandover(p);
            else say(p,"§e这座中控台已登记在其他团队名下。");
            return false;
        }
        if (project != null) {
            say(p,"§b枢纽已登记。空手右击中控台继续。");
            return false;
        }
        var credential = p.getMainHandItem();
        var data = credential.get(DataComponents.CUSTOM_DATA);
        if (!credential.is(SkyOrders.lookup("frontier:flight_record")) || data == null || !data.copyTag().hasUUID("FrontierFlight")) {
            say(p,"§e需要方舟发射后得到的飞行记录。");
            return false;
        }
        var w = p.serverLevel();
        var id = SkySite.team(p);
        if (id == null) { say(p,"§e团队尚未就绪，请稍后重试。"); return false; }
        var report = SkySite.survey(w,worldPosition,p,false);
        if (!report.good()) {
            say(p,report.text());
            stop(report);
            return false;
        }
        team = id;
        founder = p.getUUID();
        project = UUID.randomUUID();
        flight = data.copyTag().getUUID("FrontierFlight");
        fault = GOOD;
        retry = 0;
        dirty();
        sound(w,worldPosition,1.35f);
        say(p,"§b飞行记录已登记，物品不收走。空手打开中控台确认开工，之后请站到建筑范围外。");
        return true;
    }
    private boolean transferable(ServerPlayer p,UUID destination) {
        return project!=null && destination!=null && !IndustryLedger.same(destination,team)
            && p.getUUID().equals(founder) && (founder.equals(team) || SkySite.dissolved(team))
            && !isRemoved() && level==p.serverLevel()
            && ClaimAccess.canEdit(p,worldPosition) && p.canInteractWithBlock(worldPosition,1.0)
            && p.serverLevel().getBlockEntity(worldPosition)==this;
    }
    void explainOwner(ServerPlayer p) {
        if (transferable(p,SkySite.team(p))) {
            say(p,"§e这个工程属于个人队或已解散的队伍。拿原来的飞行记录右击中控台，可申请移交给当前队伍。");
        } else say(p,"§e你不在这个工程的队伍里。原队伍还在时，离队的人不能把工程带走。");
    }
    private void offerHandover(ServerPlayer p) {
        UUID next=SkySite.team(p);
        proposedTeam=null;
        if (!transferable(p,next)) { explainOwner(p); return; }
        var credential=p.getMainHandItem();
        var data=credential.get(DataComponents.CUSTOM_DATA);
        if (!credential.is(SkyOrders.lookup("frontier:flight_record")) || data==null ||
                !data.copyTag().hasUUID("FrontierFlight") || !flight.equals(data.copyTag().getUUID("FrontierFlight"))) {
            say(p,"§e请使用最初登记的那一份飞行记录。");
            return;
        }
        var problem=limits(p.serverLevel(),worldPosition,assembly.sections,next,p);
        if (!problem.good()) { say(p,problem.text()); return; }
        proposedTeam=next;
        proposalEnds=p.serverLevel().getGameTime()+600;
        say(p,"§6即将把工程和全部受电器移交给当前队伍。移交后你离队就不能再用。");
        if (assembly.removing) say(p,"§c此工程已经开始拆除。移交后只会继续拆除，无法撤销。");
        say(p,"§e要确认，请在 30 秒内主手拿天穹勘察图，潜行右击同一座中控台；不想移交就等时间过去。");
    }
    void confirmHandover(ServerPlayer p) {
        if (proposedTeam==null || !p.getUUID().equals(founder) || !p.isShiftKeyDown()
                || !p.getMainHandItem().is(Sky.CHART.get())) return;
        UUID next=proposedTeam;
        proposedTeam=null;
        var w=p.serverLevel();
        if (w.getGameTime()>proposalEnds || !next.equals(SkySite.team(p)) || !transferable(p,next)) {
            say(p,"§e移交请求已过期，请重新核对队伍和原飞行记录。"); return;
        }
        var problem=limits(w,worldPosition,assembly.sections,next,p);
        if (!problem.good()) { say(p,problem.text()); return; }
        if (!ReceiverLedger.get(w).handover(project,team,next)) {
            say(p,"§e有受电器正在变动，这次没有移交。"); return;
        }
        team=next;
        retry=0;
        operational=false;
        rescan=true;
        if (phase==5 && !assembly.removing) SkyChronicle.get(w).finish(team,project,flight,worldPosition,onTime,days[3]);
        dirty();
        sync(w);
        sound(w,worldPosition,1.55f);
        teamMessage(w,"§b天穹枢纽已移交 · "+worldPosition.toShortString()+"。施工、物资和受电器编号均已保留。");
    }
    boolean begin() {
        if (project == null || assembly.present() || phase != 0 || !(level instanceof ServerLevel w)) return false;
        ServerPlayer p = crew(w);
        if (p == null) { stop(issue(NO_CREW,worldPosition)); return false; }
        var problem = SkySite.survey(w,worldPosition,p,false);
        if (!problem.good()) { stop(problem); say(p,problem.text()); return false; }
        assembly.start(0);
        rescan = true;
        retry = 0;
        paused = false;
        fault = GOOD;
        dirty();
        return true;
    }
    @Nullable private ServerPlayer crew(ServerLevel w) {
        for (var actor : w.players()) if (actor.isAlive() && !actor.isSpectator()
            && worldPosition.closerToCenterThan(actor.position(),112) && allowed(actor)) return actor;
        return null;
    }
    private boolean refresh(ServerLevel w) {
        var problem = limits(w,worldPosition,assembly.sections,team,null);
        if (!problem.good()) { stop(problem); return false; }
        lastCheck = w.getGameTime();
        return true;
    }
    private boolean integrity(ServerLevel w,boolean full) {
        var issue = assembly.inspect(w,full || rescan);
        if (!issue.good()) {
            rescan = true;
            stop(issue);
            return false;
        }
        rescan = false;
        return true;
    }

    /** All eight anchors must be local, live and at the same revision before settling. */
    private boolean connect(ServerLevel w,int target) {
        for (int i = 0; i < 8; i++) {
            BlockPos at = ports[i];
            if (!w.hasChunkAt(at) || !(w.getBlockEntity(at) instanceof SkyDock d) || d.isRemoved()) {
                stop(issue(MISSING_DOCK,at)); return false;
            }
            if (d.projectId() == null && rescues[i] != null) {
                d.loadCustomOnly(rescues[i].copy(),w.registryAccess());
                d.setChanged();
            }
            if (d.projectId() == null && phase == 0) d.bind(worldPosition,project,i);
            if (!project.equals(d.projectId()) || !worldPosition.equals(d.center()) || d.sector()!=i || d.tier()>target) {
                stop(issue(MISSING_DOCK,at)); return false;
            }
            docks[i]=d;
            rescues[i]=null;
        }
        if (target != phase && !integrity(w,true)) return false;
        for (var d : docks) {
            if (d.tier() < target) d.program(target);
            if (target == 4) d.remaining(ROUNDS - rounds - (ticksLeft > 0 ? 1 : 0));
        }
        if (target != phase) {
            phase=target;
            lightMask=-1;
            dirty();
            if (phase > 1) {
                days[phase-2]=Math.max(1,w.getDayTime()/24000L+1);
                sound(w,worldPosition,phase==5 ? 1.88f : 1.24f);
                if (phase == 5) {
                    SkyChronicle.get(w).finish(team,project,flight,worldPosition,onTime,days[3]);
                    teamMessage(w,"§6天穹枢纽并网！24 片集光帆在轨，准点 "+onTime+" 轮。到中控台领取勋章和受电器。");
                } else {
                    teamMessage(w,"§b"+PHASE.get(phase-1)+"完工，下一阶段「"+PHASE.get(phase)+"」已开放。回执可到中控台领取。");
                }
            } else teamMessage(w,"§b八座操作港建好了。先交联运纪念章，再接物品、液体和电力。");
        }
        return true;
    }
    private int readyMask() {
        int mask=0;
        for (int i=0;i<8;i++) if (docks[i]!=null && docks[i].ready()) mask|=1 << i;
        return mask;
    }
    private void lamps(ServerLevel w) {
        int next=phase==5 ? 255 : readyMask();
        if (lightMask == next) return;
        for (int i=0;i<8;i++) {
            if (lightMask>=0 && ((lightMask ^ next) & (1<<i))==0) continue;
            BlockPos at = ports[i].offset(0,3,-1);
            var s = w.getBlockState(at);
            boolean lit = (next & (1<<i)) != 0;
            if (s.is(Sky.block("sky_light")) && s.getValue(SkyPart.Light.LIT) != lit)
                w.setBlock(at,s.setValue(SkyPart.Light.LIT,lit),Block.UPDATE_CLIENTS);
        }
        lightMask=next;
    }
    void pause(boolean pause) {
        if (project==null || assembly.removing || paused==pause || !(level instanceof ServerLevel w)) return;
        paused=pause;
        operational=false;
        dirty();
        retry=0;
        rescan=true;
        if (!paused && !assembly.repair && phase>0 && refresh(w) && integrity(w,true) && connect(w,phase)) {
            operational=true;
            fault=GOOD;
        }
        sync(w);
    }
    boolean commission() {
        if (phase!=4 || commissioned || !access(0) || !(level instanceof ServerLevel w)) return false;
        if (!refresh(w) || !integrity(w,true) || !connect(w,4)) return false;
        if (readyMask()!=255) { fault=issue(DELIVERY,ports[Integer.numberOfTrailingZeros((~readyMask())&255)]); return false; }
        commissioned=true;
        delayed=false;
        fault=GOOD;
        dirty();
        sync(w);
        teamMessage(w,"§b联合试运行开始：每 30 秒发射一次。缺料会停下来等你补，已上天的集光帆不会丢。");
        return true;
    }
    private void trial(ServerLevel w) {
        if (!commissioned || phase!=4) return;
        if (ticksLeft==0) {
            int needed=(~readyMask())&255;
            if (needed!=0) {
                if (!delayed) { delayed=true; dirty(); }
                fault=issue(DELIVERY,ports[Integer.numberOfTrailingZeros(needed)]);
                return;
            }
            if (!integrity(w,true)) return;
            // No callbacks between this all-port check and the eighth debit.
            for (SkyDock d:docks) d.spend();
            ticksLeft=WINDOW;
            dirty();
        }
        if (ticksLeft==1 && !integrity(w,true)) return;
        --ticksLeft;
        if (ticksLeft==0) {
            if (!delayed) ++onTime;
            delayed=false;
            ++rounds;
            launchTick = w.getGameTime();
            sound(w,worldPosition,.72f+rounds*.04f);
            if (rounds==ROUNDS) connect(w,5);
            else if ((rounds&7)==0) teamMessage(w,"§b第 "+(rounds/8)+" 组集光帆上天 · "+rounds+" / 24");
        }
        dirty();
    }
    private void reset() {
        project=team=founder=flight=null;
        proposedTeam=null;
        Arrays.fill(docks,null);
        Arrays.fill(rescues,null);
        Arrays.fill(days,0L);
        souvenirs.clear();
        phase=rounds=ticksLeft=onTime=0;
        launchTick=-1;
        paused=commissioned=operational=delayed=false;
        lightMask=-1;
        retry=0;
        fault=GOOD;
        dirty();
    }
    private void work(ServerLevel w) {
        var actor=crew(w);
        if (actor==null) { stop(issue(NO_CREW,worldPosition)); return; }
        Problem prob;
        if (assembly.removing) {
            prob=assembly.remove(w,actor);
            dirty();
            if (!prob.good()) { stop(prob); return; }
            if (!assembly.present()) {
                if (phase==5) {
                    ReceiverLedger.get(w).retire(project,founder,flight);
                    teamMessage(w,"§b受电器会保留。原登记人主手拿勘察图、副手拿原飞行记录，潜行右击空气可找回已拆工程的受电器。");
                }
                reset();
                say(actor,"§b工程已拆完。用镐可收回中控台。");
            }
            return;
        }
        if (assembly.repair) {
            prob=assembly.restore(w,actor);
            dirty();
            if (!prob.good()) { stop(prob); return; }
            if (!assembly.repair) { rescan=true; lightMask=-1; }
            return;
        }
        int previous=assembly.active();
        prob=assembly.build(w,actor);
        if (!prob.good()) { stop(prob); return; }
        dirty();
        if (assembly.active()<0 && previous>=0) {
            int required=assembly.requiredTier();
            if (!integrity(w,true) || !connect(w,required)) return;
            operational=true;
            if (previous>0) chime((previous-1)&7);
        }
    }
    public void tick(ServerLevel w) {
        if (project==null || !assembly.present() || paused || retry>w.getGameTime()) return;
        if (!refresh(w)) return;
        fault=GOOD;
        if (assembly.removing || assembly.repair) {
            operational=false;
            work(w);
            sync(w);
            return;
        }
        if (!integrity(w,false)) return;
        if (assembly.built(0)) {
            int target = rounds==ROUNDS ? 5 : assembly.requiredTier();
            if (!connect(w,target)) return;
            operational=true;
            if (phase<4 && assembly.active()<0) {
                int ready=readyMask() & ~assembly.completed(phase);
                if (ready!=0) {
                    assembly.start(1+(phase-1)*8+Integer.numberOfTrailingZeros(ready));
                    dirty();
                }
            }
        }
        if (assembly.active()>=0) work(w);
        else if (phase==4) trial(w);
        else if (phase==5) for (SkyDock dock : docks) dock.output(w);
        if (operational && phase>0) lamps(w);
        sync(w);
    }

    boolean claim(ServerPlayer actor,int gift) {
        if (gift<0 || gift>=4 || !allowed(actor) || project==null || phase<gift+2 ||
                assembly.removing || assembly.repair || !operational) return false;
        int flags=souvenirs.getOrDefault(actor.getUUID(),0), bit=1<<gift;
        if ((flags&bit)!=0) { say(actor,"§e这份纪念品已经领过。"); return false; }
        int slot=actor.getInventory().getFreeSlot();
        if (slot<0) { say(actor,"§e请先在背包中留一个空格。"); return false; }
        var stack=new ItemStack(Sky.gift(gift));
        var n=new CompoundTag();
        n.putUUID("SkyProject",project);
        n.putLong("SkyCenter",worldPosition.asLong());
        n.putLong("SkyDay",days[gift]);
        n.putInt("SkyStreak",onTime);
        stack.set(DataComponents.CUSTOM_DATA,CustomData.of(n));
        actor.getInventory().setItem(slot,stack);
        actor.getInventory().setChanged();
        actor.connection.send(new net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket(
            net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket.PLAYER_INVENTORY,0,slot,stack));
        souvenirs.put(actor.getUUID(),flags|bit);
        dirty();
        sound(actor.serverLevel(),worldPosition,1.72f);
        return true;
    }
    boolean action(ServerPlayer actor,int action,int sector) {
        if (sector!=-1 || !near(actor,sector) || project==null || assembly.removing) return false;
        if (action==0) return begin();
        if (action==1 && assembly.present()) { pause(!paused); return true; }
        if (action==2) return commission();
        if (action==3 && assembly.present() && !assembly.repair) {
            assembly.repair();
            paused=false;
            operational=false;
            retry=0;
            dirty();
            return true;
        }
        if (action>=4 && action<=7) return claim(actor,action-4);
        if (action>=8 && action<24 && phase==5 && access(0)) {
            int i=(action-8)&7;
            if (actor.getInventory().getFreeSlot()<0) { say(actor,"§e请在背包留出一格。"); return false; }
            return action<16 ? SkyReceiver.issue(actor,project,team,i) : SkyReceiver.replace(actor,project,team,i);
        }
        if (action==24 && actor.getUUID().equals(founder)) {
            if (!assembly.present()) { reset(); return true; }
            assembly.dismantle();
            retry=0;
            operational=paused=false;
            dirty();
            say(actor,"§e正在从上往下拆除工程，已交付物资不退。请留在工地附近。");
            return true;
        }
        return false;
    }
    void snapshot(ServerPlayer p,SkyMenu data) {
        ServerLevel w=p.serverLevel();
        data.set(SkyMenu.FLAGS,(project!=null?1:0)|(paused?2:0)|(commissioned?4:0)|(assembly.removing?8:0)|
            (assembly.repair?16:0)|(p.getUUID().equals(founder)?32:0)|(operational?64:0)|(assembly.present()?128:0)|
            (team!=null&&SkyChronicle.get(w).won(team)?256:0));
        data.set(SkyMenu.TIER,phase);
        data.set(SkyMenu.ROUNDS,rounds);
        data.set(SkyMenu.WINDOW,ticksLeft);
        data.set(SkyMenu.PUNCTUAL,onTime);
        data.set(SkyMenu.DONE,assembly.completed(phase));
        data.set(SkyMenu.GIFTS,souvenirs.getOrDefault(p.getUUID(),0));
        data.set(SkyMenu.ACTIVE,assembly.active());
        data.set(SkyMenu.CURSOR,assembly.cursor());
        data.set(SkyMenu.PLACED,assembly.amount());
        data.set(SkyMenu.CODE,fault.code());
        data.set(SkyMenu.X,fault.pos().getX());
        data.set(SkyMenu.Y,fault.pos().getY());
        data.set(SkyMenu.Z,fault.pos().getZ());
        int receivers=0,stamps=0,ready=0;
        for (int i=0;i<8;i++) {
            if (phase==5 && project!=null) receivers|=(SkyReceiver.status(w,project,i)&3)<<(2*i);
            var d=w.hasChunkAt(ports[i]) && w.getBlockEntity(ports[i]) instanceof SkyDock part &&
                project!=null && project.equals(part.projectId()) ? part : null;
            if (d!=null && d.sealed()) stamps |= 1<<i;
            if (d!=null && d.ready()) ready |= 1<<i;
            for (int k=0;k<5;k++) data.set(SkyMenu.PAID+i*5+k,d==null?0:d.amount(k));
        }
        data.set(SkyMenu.READY,ready);
        data.set(SkyMenu.RECEIVERS,receivers);
        data.set(SkyMenu.STAMPS,stamps);
    }

    @Override public CompoundTag getUpdateTag(HolderLookup.Provider provider) {
        var n=new CompoundTag();
        n.putLong("LaunchTick",launchTick);
        n.putInt("Tier",phase); n.putInt("Rounds",rounds);
        n.putBoolean("Lit",visible); n.putBoolean("Commission",commissioned);
        assembly.save(n);
        return n;
    }
    @Override public ClientboundBlockEntityDataPacket getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }
    @Override protected void saveAdditional(CompoundTag n,HolderLookup.Provider lookup) {
        super.saveAdditional(n,lookup);
        if (project==null) return;
        n.putInt("Version",1);
        n.putUUID("Team",team); n.putUUID("Project",project); n.putUUID("Flight",flight); n.putUUID("Founder",founder);
        n.putLong("LaunchTick",launchTick);
        n.putInt("Tier",phase); n.putInt("Rounds",rounds); n.putInt("Remaining",ticksLeft); n.putInt("OnTime",onTime);
        n.putBoolean("Paused",paused); n.putBoolean("Commission",commissioned); n.putBoolean("Delayed",delayed);
        n.putLongArray("Days",days.clone());
        assembly.save(n);
        ListTag collection=new ListTag();
        souvenirs.forEach((actor,gifts)->{
            CompoundTag entry=new CompoundTag();
            entry.putUUID("Player",actor); entry.putInt("Flags",gifts);
            collection.add(entry);
        });
        n.put("Collected",collection);
        for (int i=0;i<8;i++) {
            if (rescues[i]!=null) n.put("Rescue"+i,rescues[i].copy());
            else if (docks[i]!=null && !docks[i].isRemoved() && project.equals(docks[i].projectId()))
                n.put("Rescue"+i,docks[i].saveWithoutMetadata(lookup));
        }
    }
    @Override protected void loadAdditional(CompoundTag n,HolderLookup.Provider lookup) {
        super.loadAdditional(n,lookup);
        phase=Math.clamp(n.getInt("Tier"),0,5);
        rounds=Math.clamp(n.getInt("Rounds"),0,ROUNDS);
        launchTick=n.contains("LaunchTick") ? n.getLong("LaunchTick") : -1;
        visible=n.getBoolean("Lit");
        commissioned=n.getBoolean("Commission");
        if (n.getInt("Version")!=1 || !n.hasUUID("Team") || !n.hasUUID("Project") || !n.hasUUID("Flight") || !n.hasUUID("Founder")) {
            if (n.contains("Built") && !n.contains("Version")) assembly.load(n);
            return;
        }
        team=n.getUUID("Team"); project=n.getUUID("Project"); flight=n.getUUID("Flight"); founder=n.getUUID("Founder");
        assembly.load(n);
        ticksLeft=Math.clamp(n.getInt("Remaining"),0,WINDOW);
        onTime=Math.clamp(n.getInt("OnTime"),0,rounds);
        paused=n.getBoolean("Paused"); delayed=n.getBoolean("Delayed");
        long[] saved=n.getLongArray("Days");
        if (saved.length==4) System.arraycopy(saved,0,days,0,4);
        souvenirs.clear();
        for (var entry:n.getList("Collected",Tag.TAG_COMPOUND)) {
            if (entry instanceof CompoundTag t && t.hasUUID("Player")) souvenirs.put(t.getUUID("Player"),t.getInt("Flags")&15);
        }
        for (int i=0;i<8;i++) rescues[i]=n.contains("Rescue"+i) ? n.getCompound("Rescue"+i).copy() : null;
        Arrays.fill(docks,null);
        lastCheck=Long.MIN_VALUE;
        lightMask=lastVisual=-1;
        operational=false;
        rescan=true;
    }
}
