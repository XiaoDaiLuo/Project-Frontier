package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import dev.frontier.remote.RemoteWorks;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import java.util.*;

/** A station is either ticking physically or supplied by the M4 team clock. Never both. */
final class BenchScheduler {
    private static final Map<MinecraftServer,BenchScheduler> SERVERS=new IdentityHashMap<>();
    private final ArrayList<TrialBench> local=new ArrayList<>();
    private final Set<UUID> settling=new LinkedHashSet<>();
    private int cursor;
    static void init(){
        NeoForge.EVENT_BUS.addListener(EventPriority.LOW,BenchScheduler::end);
        NeoForge.EVENT_BUS.addListener(BenchScheduler::shutdown);
    }
    private static void shutdown(ServerStoppedEvent e){SERVERS.remove(e.getServer());}
    private static BenchScheduler get(MinecraftServer s){return SERVERS.computeIfAbsent(s,k->new BenchScheduler());}
    static void schedule(ServerLevel level,TrialBench b){get(level.getServer()).local.add(b);}
    static void defer(ResearchBook book){get(book.server).settling.add(book.team);}
    static CompoundTag index(ServerLevel l){return IndustryLedger.global(l.getServer(),"researchSites");}
    static boolean protectedAt(ServerLevel l,BlockPos pos){
        return l.dimension()==Level.OVERWORLD && l.getServer().isSameThread() && index(l).hasUUID(Long.toString(pos.asLong()));
    }
    static boolean toggle(net.minecraft.server.level.ServerPlayer p,BenchWork work,boolean on){
        ServerLevel level=p.serverLevel();var book=work.book;
        if(!IndustryLedger.manager(p,book.team)||on&&(!book.has("M4")||!IndustryLedger.owns(level,work.pos,book.team)))return false;
        if(on==work.t.getBoolean("remote"))return true;
        if(!RemoteWorks.setManaged(p,work.pos,on))return false;
        String k=Long.toString(work.pos.asLong());
        if(on){
            index(level).putUUID(k,book.team);
            work.t.remove("fieldBuilt");
            if(level.getBlockEntity(work.pos) instanceof TrialBench bench)bench.managedBy(book.team);
        }else index(level).remove(k);
        work.t.putBoolean("remote",on);work.stopVault();book.dirty();
        return true;
    }
    static BenchWork remote(ServerLevel l,UUID team,BlockPos p){
        if(team==null||!protectedAt(l,p)||!IndustryLedger.same(team,index(l).getUUID(Long.toString(p.asLong())))||
                !RemoteWorks.active(l.getServer(),team)||!RemoteWorks.active(l,team,p)||
                !IndustryLedger.owns(l,p,team)||!IndustryLedger.online(l.getServer(),team))return null;
        var book=new ResearchBook(l.getServer(),team);
        var state=book.benches().getCompound(Long.toString(p.asLong()));
        if(!state.getBoolean("remote")||!state.hasUUID("seal")||!RemoteWorks.ownsExternal(l,team,p,state.getUUID("seal"))
                ||!TrialBench.valid(l,p,book,state))return null;
        return new BenchWork(book,p,state);
    }
    private static void end(ServerTickEvent.Post e){
        MinecraftServer server=e.getServer();
        ServerLevel l=server.overworld();if(l==null)return;
        var scheduler=get(server);
        Set<UUID> inspect=server.getTickCount()%200==0?new HashSet<>():null;
        try{
            var sites=index(l);
            List<String> registered=List.copyOf(sites.getAllKeys());
            int count=scheduler.local.size()+registered.size();
            if(count==0)return;
            int at=scheduler.cursor%count;
            for(int i=0,used=0;i<count && used<64;i++){
                int which=at;at=(at+1)%count;
                BenchWork w;TrialBench be=null;
                if(which<scheduler.local.size()){
                    be=scheduler.local.get(which);w=be.live();
                }else{
                    String k=registered.get(which-scheduler.local.size());
                    if(!sites.hasUUID(k))continue;
                    w=remote(l,sites.getUUID(k),BlockPos.of(Long.parseLong(k)));
                }
                if(w!=null&&(w.book.root.getBoolean("reconcile")
                        ||server.getTickCount()%200==0&&w.book.root.contains("pending")))defer(w.book);
                if(w!=null&&inspect!=null&&inspect.add(w.book.team))w.book.releaseDeparted();
                if(w==null||w.target()==null&&w.t.getList("next",net.minecraft.nbt.Tag.TAG_STRING).isEmpty()){
                    if(be!=null)be.light(false);
                    continue;
                }
                used++;
                boolean running=w.step();
                if(be!=null)be.light(running);
            }
            scheduler.cursor=at;
        }finally{
            scheduler.local.clear();
            for(UUID team:scheduler.settling)new ResearchBook(server,team).settle();
            scheduler.settling.clear();
        }
    }
}
