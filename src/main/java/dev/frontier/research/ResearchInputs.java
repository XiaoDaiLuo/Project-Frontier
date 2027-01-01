package dev.frontier.research;

import dev.frontier.research.ResearchRules.Node;
import dev.frontier.research.ResearchRules.Sample;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import static dev.frontier.research.ResearchRules.SAMPLES;

/**
 * Unprocessed sample ingredients belong to the team and to a specific sample
 * owner. D02 and M1 both reference M1/B. The two input items are paid
 * independently and can arrive at different benches, even across restarts.
 * A payment is never an extractable item stack or a completed test result.
 */
final class ResearchInputs {
    private ResearchInputs() {}

    private static String key(Node n, Sample s, int side) {
        return "prepaid:"+n.owner(s.code()).code()+"/"+s.code()+"/"+side;
    }
    static int held(ResearchBook b, Node n, Sample s, int side) {
        return b.root.getInt(key(n,s,side));
    }
    static int waiting(ResearchBook b, Node n, Sample s) {
        return Math.max(0,b.need(n,s.code())-b.busy(n.owner(s.code()),s.code()));
    }
    /** Merged accounts may have paid for the same work twice. Shared samples
     * use their single canonical owner's remaining quota. They cannot become
     * inventory or transferable credit for an unrelated project. */
    static void trim(ResearchBook b){
        for(Node n:ResearchRules.ALL)for(String k:n.samples().keySet()){
            if(n.owner(k)!=n)continue;
            var s=SAMPLES.get(k);
            if(held(b,n,s,0)<=0&&held(b,n,s,1)<=0)continue;
            int left=waiting(b,n,s);
            for(int side=0;side<2;side++){
                int limit=left*s.units(side);
                if(held(b,n,s,side)<=limit)continue;
                String key=key(n,s,side);
                if(limit==0)b.root.remove(key);else b.root.putInt(key,limit);
                b.dirty();
            }
        }
    }
    static int ready(ResearchBook b, Node n, Sample s) {
        return Math.min(held(b,n,s,0)/s.a(),held(b,n,s,1)/s.b());
    }
    static void reinstate(ResearchBook b,Node n,Sample s,int quantity){
        int waiting=waiting(b,n,s);
        for(int side=0;side<2;side++){
            int available=held(b,n,s,side);
            int total=Math.min(waiting*s.units(side),available+quantity*s.units(side));
            if(total>available)b.root.putInt(key(n,s,side),total);
        }
        b.dirty();
    }
    /** Never apply a legacy sample to a partially paid pair of ingredients. */
    static int spare(ResearchBook b, Node n, Sample s, int waiting) {
        int stock=b.stock(s.code());
        if(stock<=0)return 0;
        return s.legacyAvailable(waiting,stock,held(b,n,s,0),held(b,n,s,1));
    }
    static void start(ResearchBook b,Node n,Sample s,int count) {
        if(count<=0||ready(b,n,s)<count)throw new IllegalStateException("Research shortfall");
        for(int side=0;side<2;side++){
            String key=key(n,s,side);
            int left=b.root.getInt(key)-s.units(side)*count;
            if(left==0)b.root.remove(key);else b.root.putInt(key,left);
        }
        b.dirty();
    }
    static boolean eligible(ResearchBook b,Node n){
        if(!b.open(n)||!b.witnessed(n))return false;
        for(String k:n.samples().keySet()){
            Node owner=n.owner(k);
            if(!b.has(owner.code())&&(!b.open(owner)||!b.witnessed(owner)))return false;
        }
        return true;
    }
    private static int outstanding(ResearchBook b,Node n,Sample s) {
        int waiting=waiting(b,n,s);
        return waiting-spare(b,n,s,waiting);
    }
    static int due(ResearchBook b,Node n,Sample s,int side,int outstanding) {
        return Math.max(0,outstanding*s.units(side)-held(b,n,s,side));
    }
    static int need(ResearchBook b,Node n,String id) {
        int left=b.goods(n,id);
        for(String k:n.samples().keySet()){
            Sample s=SAMPLES.get(k);
            for(int i=0;i<2;i++)if(id.equals(s.item(i)))left+=due(b,n,s,i,outstanding(b,n,s));
        }
        return left;
    }
    /** Called on the server thread immediately after inventory debit, or by a
     * real belt transfer. Publication is deferred until the whole operation ends. */
    static void pay(ResearchBook b,Node n,String id,int amount) {
        if(amount<=0)throw new IllegalArgumentException("Non-positive research payment");
        for(String k:n.samples().keySet()){
            Sample s=SAMPLES.get(k);
            for(int i=0;i<2;i++)if(id.equals(s.item(i))){
                int accepted=Math.min(amount,due(b,n,s,i,outstanding(b,n,s)));
                if(accepted>0){
                    b.root.putInt(key(n,s,i),held(b,n,s,i)+accepted);
                    amount-=accepted;b.dirty();
                    if(amount==0)return;
                }
            }
        }
        b.credit(n,id,amount,true);
    }
    private static void add(Map<String,CompoundTag> lines,String id,int total,int due) {
        CompoundTag row=lines.computeIfAbsent(id,i->new CompoundTag());
        row.putString("id",id);
        row.putInt("need",row.getInt("need")+total);
        row.putInt("paid",row.getInt("paid")+total-due);
    }
    static ListTag rows(ResearchBook b, Node n){
        Map<String,CompoundTag> lines=new LinkedHashMap<>();
        for(var e:n.samples().entrySet()){
            Sample s=SAMPLES.get(e.getKey());
            int remaining=outstanding(b,n,s);
            for(int i=0;i<2;i++)add(lines,s.item(i),e.getValue()*s.units(i),due(b,n,s,i,remaining));
        }
        n.goods().forEach((id,total)->add(lines,id,total,b.has(n.code())?0:Math.max(0,total-b.paid(n,id))));
        var result=new ListTag();result.addAll(lines.values());return result;
    }
}
