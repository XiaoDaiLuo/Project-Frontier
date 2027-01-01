package dev.frontier.research;

import dev.frontier.research.ResearchRules.*;
import dev.frontier.vault.Vault;
import net.minecraft.core.*;
import net.minecraft.nbt.*;
import java.util.*;
import static dev.frontier.research.ResearchRules.*;

/** One server-thread operation on a team-owned bench. No world lookups or client prices. */
final class BenchWork {
    final ResearchBook book;
    final BlockPos pos;
    final CompoundTag t;
    BenchWork(ResearchBook b,BlockPos p,CompoundTag state){book=b;pos=p;t=state;}
    Direction facing(){return Direction.from3DDataValue(t.getInt("face"));}
    int side(Direction d){return d==facing().getClockWise()?0:d==facing().getCounterClockWise()?1:-1;}
    Node target(){return NODES.get(t.getString("target"));}
    Sample sample(){return SAMPLES.get(t.getString("kind"));}
    int batch(){return t.getInt("batch");}
    boolean reading(){return t.getBoolean("read");}
    boolean blank(){
        return batch()==0 && t.getInt("amt0")==0 && t.getInt("amt1")==0 && !t.getBoolean("chuck") &&
                !t.getBoolean("head") && !t.getBoolean("remote");
    }
    int tray(){int x=0;for(String k:SAMPLES.keySet())x+=t.getInt("tray"+k);return x;}
    void store(String key,int q){
        t.putInt("tray"+key,t.getInt("tray"+key)+q);
        book.store(key,q);
    }
    int count(int i){return t.getInt("amt"+i);}
    String stocked(int i){return t.getString("id"+i);}
    void adjust(int i,String id,int delta){
        int q=count(i)+delta;
        if(q<0||q>64||count(i)>0&&!stocked(i).equals(id))throw new IllegalStateException("bad trial stock");
        t.putInt("amt"+i,q);t.putString("id"+i,q==0?"":id);book.dirty();
    }
    boolean equipped(Sample s){
        return (!s.chuck()||t.getBoolean("chuck"))&&(!s.head()||t.getBoolean("head"));
    }
    void stopVault(){
        if(t.getBoolean("auto")){
            Vault.stop(book.server,book.team,pos);
            t.remove("auto");book.dirty();
        }
    }
    void clearBatch(){
        for(String k:List.of("batch","read","owner","elapsed","fast","duration","watts","inputsPaid","pre","toMake","fromTray"))
            t.remove(k);
        t.putLong("workSerial",t.getLong("workSerial")+1);
        book.dirty();
    }
    /** An installed bench may change hands. Its paid order does not. Stop
     * the batch exactly once and put only the original team's inputs back
     * into that project's ledger. Old samples remain old samples. */
    void detach(){
        migrateBatch();
        var n=target();var s=sample();int q=batch();
        boolean legacy=t.getBoolean("fromTray")||reading()&&!t.getBoolean("inputsPaid");
        boolean paid=t.getBoolean("inputsPaid");
        clearBatch();
        if(q>0&&s!=null){
            if(legacy)store(s.code(),q);
            else if(paid&&n!=null&&n.samples().containsKey(s.code()))ResearchInputs.reinstate(book,n,s,q);
        }
        book.keepSamples(t);
        stopVault();
        for(String key:List.of("target","kind","intake","next","mode"))t.remove(key);
        t.putLong("orderSerial",t.getLong("orderSerial")+1);
        book.dirty();
    }
    /** One-time conversion of the previous machine-local input buffers.
     * Existing stock for a running batch is debited once before any loose
     * ingredients are assigned. Old public shelf authorizations are cancelled. */
    void migrateBatch(){
        if(t.getBoolean("teamInputs"))return;
        var n=target();var s=sample();
        if(batch()>0&&!reading()&&!t.getBoolean("inputsPaid")){
            int count=batch();
            if(s==null||t.getInt("elapsed")<=0||!s.first().equals(stocked(0))||!s.second().equals(stocked(1))
                    ||count(0)<count*s.a()||count(1)<count*s.b())clearBatch();
            else{
                adjust(0,s.first(),-count*s.a());adjust(1,s.second(),-count*s.b());
                t.putBoolean("inputsPaid",true);
            }
        }
        stopVault();
        if(n!=null&&s!=null&&!t.getBoolean("pre")&&ResearchInputs.eligible(book,n)){
            for(int i=0;i<2;i++)if(count(i)>0&&s.item(i).equals(stocked(i))){
                int used=Math.min(count(i),ResearchInputs.need(book,n,s.item(i)));
                if(used>0){
                    adjust(i,s.item(i),-used);
                    ResearchInputs.pay(book,n,s.item(i),used);
                }
            }
        }
        if(batch()==0){t.remove("pre");t.remove("toMake");}
        for(String k:List.of("pause","port0","port1","limit0","limit1"))t.remove(k);
        t.putBoolean("teamInputs",true);
        book.dirty();
    }
    /** Inspecting a different research page never changes this assignment. */
    boolean activate(Node n){
        if(!ResearchInputs.eligible(book,n)||!book.capacity(t,n.code())||batch()>0&&target()!=n)return false;
        if(target()!=n||!t.getBoolean("intake")){
            stopVault();
            t.putLong("orderSerial",t.getLong("orderSerial")+1);
            t.putString("target",n.code());
            if(batch()==0)t.remove("kind");
            t.putBoolean("intake",true);book.dirty();
        }
        return true;
    }
    int insert(int port,String key,int request,boolean simulate){
        var n=target();
        if(!t.getBoolean("intake")||request<=0||port<0||port>1||port==1&&!book.has("M1")
                ||!ResearchInputs.eligible(book,n))return 0;
        long now=book.server.overworld().getGameTime();
        String stamp="tick"+port,used="used"+port;
        int before=now==t.getLong(stamp)?t.getInt(used):0;
        int q=Math.min(Math.min(request,16-before),ResearchInputs.need(book,n,key));
        if(q<=0)return 0;
        if(!simulate){
            ResearchInputs.pay(book,n,key,q);
            t.putLong(stamp,now);t.putInt(used,before+q);book.dirty();
        }
        return q;
    }
    int mode(){return t.getInt("mode");}
    int lanes(){
        if(mode()!=1)return 1;
        for(int i=3;i>0;i--)if(book.has("KB"+i))return i+1;
        return 1;
    }
    boolean boosted(){return mode()==2&&book.has("B4");}
    private int cost(Sample s,int qty){return s.power()*qty*(boosted()?3:1);}
    private int planned(Node n,Sample s){
        int waiting=ResearchInputs.waiting(book,n,s);
        if(waiting==0)return 0;
        int ready=ResearchInputs.ready(book,n,s);
        if(ready==0)ready=ResearchInputs.spare(book,n,s,waiting);
        return Math.min(Math.min(waiting,lanes()),ready);
    }
    /** Prefer a ready sample to a blocked earlier row. A pending row is
     * still returned for a useful missing-material or fixture hint. */
    private Sample next(Node n){
        if(n==null||!book.open(n))return null;
        Sample fallback=null;
        for(String k:n.samples().keySet()){
            var s=SAMPLES.get(k);
            if(ResearchInputs.waiting(book,n,s)==0)continue;
            if(equipped(s)&&planned(n,s)>0)return s;
            if(fallback==null)fallback=s;
        }
        return fallback;
    }
    int watts(){
        if(batch()>0)return t.getInt("watts");
        Node n=target();var s=next(n);
        return s==null||!equipped(s)?0:cost(s,Math.max(1,planned(n,s)));
    }
    int receive(int amount,boolean simulate){
        if(amount<=0||batch()==0&&!ResearchInputs.eligible(book,target()))return 0;
        int balance=t.getInt("fe");
        long now=book.server.overworld().getGameTime();
        int used=t.getLong("chargeTick")==now?t.getInt("charge"):0;
        int q=Math.min(Math.min(2048-used,amount),Math.min(16384,watts()*20)-balance);
        if(q<=0)return 0;
        if(!simulate){
            t.putInt("fe",balance+q);t.putLong("chargeTick",now);t.putInt("charge",used+q);book.dirty();
        }
        return q;
    }
    private void phase(Sample s,boolean read){
        t.putBoolean("read",read);t.putInt("elapsed",0);
        t.putInt("duration",(read?s.read():s.make())/(t.getBoolean("fast")?2:1));
    }
    String status(){
        Node n=target();
        if(n==null)return "空闲";
        if(batch()>0){
            if(t.getInt("fe")<watts())return "缺电，来电后继续";
            return (reading()?"检测中":"制作中")+" ×"+batch();
        }
        if(book.has(n.code()))return "已完成";
        if(!ResearchInputs.eligible(book,n))return "请先完成前置或出示物品";
        Sample s=next(n);
        if(s==null){
            for(String id:n.goods().keySet())if(book.goods(n,id)>0)return "等待交货";
            for(String k:n.samples().keySet())if(book.need(n,k)>0)return "队友的试验台正在检测";
            return "正在结算";
        }
        if(!equipped(s))return s.chuck()&&!t.getBoolean("chuck")?"缺夹座":"缺光读头";
        int qty=planned(n,s);
        if(qty>0)return t.getInt("fe")<cost(s,qty)?"缺电，请从背面供电":"就绪";
        for(int i=0;i<2;i++){
            int gap=s.units(i)-ResearchInputs.held(book,n,s,i);
            if(gap>0)return "缺"+Research.item(s.item(i)).getDescription().getString()+" ×"+gap;
        }
        return "等待原料";
    }
    private boolean start(Node n,Sample s){
        if(!equipped(s))return false;
        int qty=planned(n,s);
        if(qty<=0)return false;
        int watts=cost(s,qty);
        if(t.getInt("fe")<watts)return false;
        boolean old=ResearchInputs.ready(book,n,s)==0;
        if(old)book.takeSamples(s.code(),qty);
        else ResearchInputs.start(book,n,s,qty);
        t.putBoolean("fromTray",old);
        t.putBoolean("inputsPaid",true);
        t.putLong("workSerial",t.getLong("workSerial")+1);
        t.putInt("batch",qty);t.putString("owner",n.owner(s.code()).code());
        t.putBoolean("fast",boosted());t.putInt("watts",watts);
        phase(s,old);
        book.dirty();return true;
    }
    void advanceQueue(){
        if(batch()>0||!book.has("M1"))return;
        var jobs=t.getList("next",Tag.TAG_STRING);
        while(!jobs.isEmpty()){
            String[] fields=jobs.getString(0).split("/",2);
            Node n=NODES.get(fields[0]);
            if(n==null||book.has(n.code())){jobs.remove(0);book.dirty();continue;}
            if(activate(n)){
                // Old rows selected one recipe, not unrestricted belt intake.
                if(fields.length>1)t.remove("intake");
                jobs.remove(0);book.dirty();
            }
            return;
        }
    }
    boolean step(){
        migrateBatch();
        Node n=target();Sample s=sample();
        if(batch()==0){
            if(n==null||book.has(n.code())){
                if(t.getBoolean("intake")){t.remove("intake");book.dirty();}
                advanceQueue();return false;
            }
            if(!ResearchInputs.eligible(book,n))return false;
            s=next(n);
            String k=s==null?"":s.code();
            if(!k.equals(t.getString("kind"))){t.putString("kind",k);book.dirty();}
            if(s==null||!start(n,s))return false;
        }
        if(n==null||s==null||!equipped(s))return false;
        int demand=watts();
        if(t.getInt("fe")<demand)return false;
        t.putInt("fe",t.getInt("fe")-demand);
        t.putInt("elapsed",t.getInt("elapsed")+1);book.dirty();
        if(t.getInt("elapsed")<t.getInt("duration"))return true;
        int qty=batch();
        if(!reading()){
            if(t.getBoolean("pre")){store(s.code(),qty);clearBatch();return true;}
            if(s.read()>0){phase(s,true);return true;}
        }
        var owner=n.owner(s.code());
        int credit=Math.min(qty,book.need(n,s.code()));
        if(credit<qty)store(s.code(),qty-credit);
        clearBatch();
        if(credit>0)book.credit(owner,s.code(),credit);
        return true;
    }
}
