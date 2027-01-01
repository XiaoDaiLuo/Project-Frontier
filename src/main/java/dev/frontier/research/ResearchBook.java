package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import dev.frontier.bridge.QuestBridge;
import dev.frontier.research.ResearchRules.Node;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import java.util.*;
import static dev.frontier.research.ResearchRules.*;

/** Short lived view of the authoritative main-thread team account. */
final class ResearchBook {
    final MinecraftServer server;
    final UUID team;
    final CompoundTag root;
    private final Map<String,Boolean> grants=new HashMap<>();
    static CompoundTag section(CompoundTag parent, String key) {
        if (!parent.contains(key)) parent.put(key, new CompoundTag());
        return parent.getCompound(key);
    }
    ResearchBook(MinecraftServer server, UUID team) {
        this.server = server;
        this.team = IndustryLedger.holder(Objects.requireNonNull(team));
        root = Objects.requireNonNull(IndustryLedger.account(server, this.team, "research"));
    }
    void dirty() { IndustryLedger.dirty(server); }
    boolean has(String key) { return grants.computeIfAbsent(key,k->IndustryLedger.unlocked(server,team,k)); }
    void checkFirst(ServerPlayer player) {
        if (!root.getBoolean("lot") && QuestBridge.firstLot(player)) {
            root.putBoolean("lot", true);
            dirty();
        }
    }
    boolean witnessed(Node n) { return n.witness().isEmpty() || root.getBoolean("seen:"+n.witness()); }
    void observe(String id) {
        root.putBoolean("seen:"+id, true);
        dirty();
        for (Node n:ALL) if (id.equals(n.witness())) resolve(n);
    }
    String missing(Node n) {
        for (String k : n.requires()) if (!has(k)) return k;
        if ((n.code().equals("D01") || n.code().equals("M1")) && !root.getBoolean("lot")) return "first_lot";
        return "";
    }
    boolean open(Node n) { return n != null && !has(n.code()) && missing(n).isEmpty(); }
    int paid(Node n, String line) { return root.getInt("paid:"+n.code()+"/"+line); }
    int goods(Node n, String item) {
        return n != null && n.goods().containsKey(item) && open(n) ? Math.max(0, n.goods().get(item)-paid(n,item)) : 0;
    }
    /** Called only after the provider committed on this same server thread. */
    void credit(Node n, String line, int count) {
        credit(n,line,count,false);
    }
    void credit(Node n,String line,int count,boolean fromPort){
        int price = n.goods().getOrDefault(line,n.samples().getOrDefault(line,0));
        int paid = paid(n,line);
        if (count<=0 || paid+count>price) throw new IllegalStateException("research overpayment "+n.code());
        root.putInt("paid:"+n.code()+"/"+line, paid+count);
        dirty();
        if(fromPort){
            // An inbound capability has not returned to the belt yet. Never checkpoint inside its mutation.
            if(complete(n)){queue(n);BenchScheduler.defer(this);}
        }else resolve(n);
    }
    private boolean complete(Node n){
        if (!open(n) || !witnessed(n)) return false;
        for (String key:n.goods().keySet()) if (paid(n,key)<n.goods().get(key)) return false;
        for (var e:n.samples().entrySet()) {
            Node owner=n.owner(e.getKey());
            if (owner==n ? paid(n,e.getKey())<e.getValue() : !has(owner.code())) return false;
        }
        return true;
    }
    private void queue(Node n){
        var pending=section(root,"pending");
        if(pending.getBoolean(n.code()))return;
        pending.putBoolean(n.code(),true);
        dirty();
    }
    private void resolve(Node n) {
        if(!complete(n))return;
        queue(n);
        settle();
    }
    /** Joining teams can complete several rows without a final credit() call.
     * Rebuild missing receipts on open, submit and after a team fold. Every
     * debit (including a newly reachable child) predates this single barrier.
     * A restart after the barrier replays only the unlock, never the debit. */
    void settle(){
        if(!IndustryLedger.active(server,team))return;
        releaseDeparted();
        ResearchInputs.trim(this);
        for(Node n:ALL)if(complete(n))queue(n);
        if(root.contains("reconcile")){root.remove("reconcile");dirty();}
        if(!root.contains("pending")||IndustryLedger.checkpoint(server)==0)return;
        var pending=root.getCompound("pending");
        // A merged receipt for a prerequisite may also complete another
        // already-paid project. Do not depend on map or chapter order.
        boolean changed;
        do{
            changed=false;
            for(Node n:ALL)if(complete(n)){
                IndustryLedger.unlock(server,team,n.code());
                grants.remove(n.code());
                if(has(n.code()))changed=true;
            }
        }while(changed);
        for(String id:List.copyOf(pending.getAllKeys()))if(has(id)){pending.remove(id);dirty();}
        if(pending.isEmpty())root.remove("pending");
        ResearchInputs.trim(this);
    }
    int need(Node n, String key) {
        if (n==null || !n.samples().containsKey(key)) return 0;
        n=n.owner(key);
        return has(n.code()) ? 0 : Math.max(0, n.samples().get(key)-paid(n,key));
    }
    CompoundTag benches(){return section(root,"benches");}
    /** A departed builder's chunk may be unloaded. Check the stored builder
     * and claim register without loading that chunk or touching the device. */
    void releaseDeparted(){countStations(false);}
    boolean atLimit(){return benches().size()>=8&&countStations(true)>=8;}
    private int countStations(boolean includeIdle){
        var stations=root.getCompound("benches");
        int count=stations.size();
        for(String key:stations.getAllKeys()){
            var t=stations.getCompound(key);
            boolean occupied=t.getInt("batch")>0||t.getBoolean("intake")||t.contains("next");
            if(t.getBoolean("remote")||!t.hasUUID("builder")||!occupied&&!includeIdle)continue;
            net.minecraft.core.BlockPos pos;
            try{pos=net.minecraft.core.BlockPos.of(Long.parseLong(key));}
            catch(NumberFormatException ignored){continue;}
            UUID current=t.getBoolean("fieldBuilt")?null:IndustryLedger.claim(server.overworld(),pos);
            if(current==null)current=t.getUUID("builder");
            if(!IndustryLedger.UNKNOWN_CLAIM.equals(current)&&!IndustryLedger.same(team,current)
                    &&IndustryLedger.active(server,current)){
                count--;
                if(occupied)new BenchWork(this,pos,t).detach();
            }
        }
        return count;
    }
    // One persistent work lock per bench. It is included even when the level unloads.
    int busy(Node node,String key) {
        int total=0;
        var stations=benches();
        for(String id:stations.getAllKeys()){
            var b=stations.getCompound(id);
            if (node.code().equals(b.getString("owner")) && key.equals(b.getString("kind"))) total+=b.getInt("batch");
        }
        return total;
    }
    int unmade(String key) {
        int left=0;
        for (Node n:ALL) if (n.samples().containsKey(key) && n.owner(key)==n) left+=need(n,key);
        return Math.min(256,left)-stock(key)-locked(key);
    }
    int locked(String key) {
        int total=0;
        var stations=benches();
        for(String id:stations.getAllKeys()){
            var b=stations.getCompound(id);
            if (key.equals(b.getString("kind"))) total+=b.getInt("batch");
        }
        return total;
    }
    int stock(String k){
        int expected=root.getInt("spare:"+k);
        if(expected<=0)return 0;
        // A partially migrated save may still carry a summary after a row
        // was moved. Never consume more than existing trays and tickets.
        int total=0;
        var stations=root.getCompound("benches");
        for(String id:stations.getAllKeys())total+=Math.max(0,stations.getCompound(id).getInt("tray"+k));
        if(total>=expected)return expected;
        var tickets=root.getCompound("cases");
        for(String id:tickets.getAllKeys()){
            var row=tickets.getCompound(id);
            if(k.equals(row.getString("kind")))total+=Math.max(0,row.getInt("n"));
            if(total>=expected)return expected;
        }
        return total;
    }
    void store(String k,int n){root.putInt("spare:"+k,root.getInt("spare:"+k)+n);dirty();}
    /** 1.2.5 trays and ticket rows already contribute to spare:. Redeem a
     * sample once from the backing row, never from a copied token item. */
    void takeSamples(String kind,int amount){
        if(amount<=0||amount>stock(kind))throw new IllegalStateException("Missing research samples");
        int left=amount;
        for(String table:List.of("benches","cases")){
            var rows=root.getCompound(table);
            boolean boxed=table.equals("cases");
            String field=boxed?"n":"tray"+kind;
            for(String id:List.copyOf(rows.getAllKeys())){
                CompoundTag row=rows.getCompound(id);
                if(boxed&&!kind.equals(row.getString("kind")))continue;
                int found=row.getInt(field);
                if(found<=0)continue;
                int count=Math.min(found,left);
                if(found==count){
                    if(boxed)rows.remove(id);else row.remove(field);
                }else row.putInt(field,found-count);
                left-=count;
                if(left==0){store(kind,-amount);return;}
            }
        }
        throw new IllegalStateException("Research sample ledger mismatch");
    }
    /** A retired bench must not strand or duplicate the previous version's stock. */
    void keepSamples(CompoundTag t){
        for(String k:SAMPLES.keySet()){
            int amount=t.getInt("tray"+k);
            if(amount<=0)continue;
            var row=new CompoundTag();
            row.putString("kind",k);row.putInt("n",amount);
            section(root,"cases").put(UUID.randomUUID().toString(),row);
            t.remove("tray"+k);
            dirty();
        }
    }
    boolean capacity(CompoundTag local, String code) {
        var held=new HashSet<String>();
        var stations=benches();
        for(String id:stations.getAllKeys()){
            var b=stations.getCompound(id);
            if(b==local)continue;
            String task=b.getString("target");
            if(!task.isEmpty() && !has(task) && (b.getBoolean("intake") || b.getInt("batch")>0))
                held.add(PARENT.getOrDefault(task,task));
        }
        if (!code.isEmpty()) held.add(PARENT.getOrDefault(code,code));
        return held.size()<=(has("M1")?4:1);
    }
}
