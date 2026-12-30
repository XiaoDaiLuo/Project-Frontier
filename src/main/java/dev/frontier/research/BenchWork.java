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
    boolean paused(){return t.getBoolean("pause");}
    boolean reading(){return t.getBoolean("read");}
    boolean blank(){
        return batch()==0 && t.getInt("amt0")==0 && t.getInt("amt1")==0 && !t.getBoolean("chuck") &&
                !t.getBoolean("head") && tray()==0 && !t.getBoolean("remote");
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
    int missing(Node n, Sample s){
        if(n==null||s==null||!n.samples().containsKey(s.code()))return 0;
        Node owner=n.owner(s.code());
        return Math.max(0,book.need(owner,s.code())-book.busy(owner,s.code()));
    }
    boolean equipped(Sample s){
        return (!s.chuck()||t.getBoolean("chuck"))&&(!s.head()||t.getBoolean("head"));
    }
    boolean eligible(Node n,Sample s){
        if(n==null||s==null||!n.samples().containsKey(s.code())||!book.open(n))return false;
        Node o=n.owner(s.code());
        return book.open(o)&&book.witnessed(o)&&book.witnessed(n);
    }
    int supplyNeed(int port){
        var n=target();var s=sample();
        if(!eligible(n,s)||!equipped(s))return 0;
        int local=t.getInt("tray"+s.code());
        // "toMake" still includes an unfinished batch. Normal orders already deduct it in missing().
        int reserved=reading()?0:batch();
        int pieces=t.getBoolean("pre")?Math.min(t.getInt("toMake"),64-tray())-reserved:missing(n,s)-local;
        int add=reserved+Math.max(0,Math.min(book.unmade(s.code()),pieces));
        return Math.max(0,Math.min(64,add*s.units(port))-count(port));
    }
    void stopVault(){
        if(t.getBoolean("auto")){
            Vault.stop(book.server,book.team,pos);
            t.remove("auto");book.dirty();
        }
    }
    void pause(boolean value){
        if(value)stopVault();
        t.putBoolean("pause",value);book.dirty();
    }
    void clearPorts(){
        for(int i=0;i<2;i++){t.remove("port"+i);t.remove("limit"+i);}
    }
    boolean select(Node n,Sample s){
        if(batch()!=0||!book.open(n)||!book.capacity(t,n.code()))return false;
        if(s!=null&&(!n.samples().containsKey(s.code())||book.need(n,s.code())<=0))return false;
        if(n!=target()){stopVault();clearPorts();}
        t.putString("target",n.code());t.putString("kind",s==null?"":s.code());
        t.putBoolean("pre",false);t.remove("toMake");pause(false);
        return true;
    }
    void clearBatch(){
        for(String k:List.of("batch","read","owner","elapsed","fast","duration","watts"))t.remove(k);
        book.dirty();
    }
    void cancel(){
        if(batch()>0 && reading())store(sample().code(),batch());
        clearBatch();clearPorts();pause(true);
        t.remove("target");t.remove("kind");t.remove("pre");t.remove("toMake");
    }
    int insert(int port,String key,int request,boolean simulate){
        var n=target();
        if(paused()||request<=0||port<0||port>1||!book.open(n))return 0;
        boolean dual=book.has("M1");
        if(!dual&&(port!=0||!Set.of("D01","D02").contains(n.code())))return 0;
        long now=book.server.overworld().getGameTime();
        String stamp="tick"+port,used="used"+port;
        int before=now==t.getLong(stamp)?t.getInt(used):0;
        int q=Math.min(request,16-before);
        String direct=t.getString("port"+port);
        if(!direct.isEmpty()){
            if(!direct.equals(key))return 0;
            q=Math.min(q,Math.min(t.getInt("limit"+port),book.goods(n,key)));
        }else{
            var s=sample();
            if(!dual||s==null||!s.item(port).equals(key)||count(port)>0&&!stocked(port).equals(key))return 0;
            q=Math.min(q,supplyNeed(port));
        }
        if(q<=0)return 0;
        if(!simulate){
            if(direct.isEmpty())adjust(port,key,q);
            else {
                t.putInt("limit"+port,t.getInt("limit"+port)-q);
                book.credit(n,key,q,true);
            }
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
    int watts(){
        if(batch()>0)return t.getInt("watts");
        Sample s=sample();
        return s==null||book.need(target(),s.code())==0?0:s.power()*(boosted()?3:lanes());
    }
    int receive(int amount,boolean simulate){
        if(paused()||amount<=0||sample()==null||!book.open(target()))return 0;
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
    private boolean enough(Sample s,int n){
        for(int i=0;i<2;i++)if(!stocked(i).equals(s.item(i))||count(i)<n*s.units(i))return false;
        return true;
    }
    private void phase(Sample s,boolean read){
        t.putBoolean("read",read);t.putInt("elapsed",0);
        t.putInt("duration",(read?s.read():s.make())/(t.getBoolean("fast")?2:1));
    }
    private boolean start(Node n,Sample s){
        if(!eligible(n,s)||!equipped(s))return false;
        String k=s.code();
        boolean pre=t.getBoolean("pre");
        int max=pre?Math.min(t.getInt("toMake"),book.unmade(k)):missing(n,s);
        int available=t.getInt("tray"+k);
        boolean use=!pre && available>0;
        int quantity=Math.min(lanes(),max);
        if(use)quantity=Math.min(quantity,available);
        else {
            if(quantity==0||!enough(s,1))return false;
            quantity=Math.min(quantity,Math.min(64-tray(),book.unmade(k)));
            while(quantity>0&&!enough(s,quantity))quantity--;
        }
        if(quantity<=0)return false;
        if(use)store(k,-quantity);
        t.putInt("batch",quantity);
        t.putString("owner",pre?"":n.owner(k).code());
        t.putBoolean("fast",boosted());
        t.putInt("watts",s.power()*quantity*(boosted()?3:1));
        phase(s,use);
        book.dirty();
        return true;
    }
    void vault(Node n){
        if(!t.getBoolean("auto"))return;
        boolean pending=false;
        for(String key:n.goods().keySet()){
            int missing=book.goods(n,key);
            if(missing<=0)continue;
            var item=Research.item(key);
            int paid=Vault.autoPay(book.server,book.team,pos,n.code(),item,missing);
            if(paid>0)book.credit(n,key,paid);
            if(paid<missing&&Vault.remaining(book.server,book.team,pos,n.code(),item)>0)pending=true;
        }
        if(!pending)stopVault();
    }
    void advanceQueue(){
        if(batch()>0||!book.has("M1")||count(0)>0||count(1)>0)return;
        var jobs=t.getList("next",Tag.TAG_STRING);
        while(!jobs.isEmpty()){
            String[] fields=jobs.getString(0).split("/",2);
            Node n=NODES.get(fields[0]);Sample s=fields.length==2?SAMPLES.get(fields[1]):null;
            if(n==null||s==null||book.need(n,s.code())==0){jobs.remove(0);book.dirty();continue;}
            if(eligible(n,s)&&equipped(s)&&select(n,s)){clearPorts();jobs.remove(0);book.dirty();}
            return;
        }
    }
    boolean step(){
        if(paused())return false;
        Node n=target(); Sample s=sample();
        if(batch()>0&&t.getBoolean("pre")&&s!=null&&book.need(n,s.code())==0){
            // A different bench finished the order while this optional sample was still being made.
            cancel();return false;
        }
        if(n==null||book.has(n.code())){
            stopVault();advanceQueue();return false;
        }
        if(!book.open(n))return false;
        vault(n);
        if(s==null){
            // A direct order may itself need samples. Let its successor take over when the
            // bounded belt handoff is complete, without waiting for the whole order to unlock.
            for(int i=0;i<2;i++)if(t.getInt("limit"+i)>0&&book.goods(n,t.getString("port"+i))>0)return false;
            if(!t.getBoolean("auto"))advanceQueue();
            return false;
        }
        if(book.need(n,s.code())==0){advanceQueue();return false;}
        if(batch()<=0&&!start(n,s))return false;
        if(!equipped(s)||!eligible(n,s)||!reading()&&!enough(s,batch()))return false;
        int demand=watts();
        if(t.getInt("fe")<demand)return false;
        t.putInt("fe",t.getInt("fe")-demand);
        t.putInt("elapsed",t.getInt("elapsed")+1);book.dirty();
        if(t.getInt("elapsed")<t.getInt("duration"))return true;
        int qty=batch();
        if(!reading()){
            for(int i=0;i<2;i++)adjust(i,s.item(i),-s.units(i)*qty);
            if(t.getBoolean("pre")){
                store(s.code(),qty);
                int left=t.getInt("toMake")-qty;t.putInt("toMake",left);
                clearBatch();
                if(left==0)pause(true);
                return true;
            }
            if(s.read()>0){phase(s,true);return true;}
        }
        var owner=n.owner(s.code());
        clearBatch();
        book.credit(owner,s.code(),qty);
        return true;
    }
}
