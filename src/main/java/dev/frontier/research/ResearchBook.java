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
        this.team = Objects.requireNonNull(team);
        root = Objects.requireNonNull(IndustryLedger.account(server, team, "research"));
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
        section(root,"pending").putBoolean(n.code(),true);
        dirty();
    }
    private void resolve(Node n) {
        if(!complete(n))return;
        queue(n);
        settle();
    }
    /** A completed receipt must survive a restart before its industrial permission is made visible.
     * If interrupted after the barrier, opening the bench again replays the receipt, never the debit. */
    void settle(){
        if(!root.contains("pending")||!IndustryLedger.active(server,team)||IndustryLedger.checkpoint(server)==0)return;
        var pending=root.getCompound("pending");
        for(String id:List.copyOf(pending.getAllKeys())){
            Node n=NODES.get(id);
            if(n==null)continue;
            publish(n);
            if(has(id)){pending.remove(id);dirty();}
        }
        if(pending.isEmpty())root.remove("pending");
    }
    private void publish(Node n){
        if(!complete(n))return;
        IndustryLedger.unlock(server,team,n.code());
        grants.remove(n.code());
        String next=PARENT.get(n.code());
        if (next!=null&&has(n.code())) publish(NODES.get(next));
    }
    int need(Node n, String key) {
        if (n==null || !n.samples().containsKey(key)) return 0;
        n=n.owner(key);
        return has(n.code()) ? 0 : Math.max(0, n.samples().get(key)-paid(n,key));
    }
    CompoundTag benches(){return section(root,"benches");}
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
    int stock(String k){return root.getInt("spare:"+k);}
    void store(String k,int n){root.putInt("spare:"+k,stock(k)+n);dirty();}
    boolean capacity(CompoundTag local, String code) {
        var held=new HashSet<String>();
        var stations=benches();
        for(String id:stations.getAllKeys()){
            var b=stations.getCompound(id);
            if(b==local)continue;
            String task=b.getString("target");
            if(!task.isEmpty() && !has(task) && (!b.getBoolean("pause") || b.getInt("batch")>0))
                held.add(PARENT.getOrDefault(task,task));
        }
        if (!code.isEmpty()) held.add(PARENT.getOrDefault(code,code));
        return held.size()<=(has("M1")?4:1);
    }
}
