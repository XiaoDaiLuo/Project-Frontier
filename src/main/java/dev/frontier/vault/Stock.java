package dev.frontier.vault;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import java.util.UUID;

import static dev.frontier.vault.VaultRules.*;

/** One durable owner page. Inventory includes locked goods, so abort never needs free space. */
final class Stock {
    final CompoundTag data;
    final Size size;
    Stock(CompoundTag data,Size size){
        this.data=data;this.size=size;
    }
    static CompoundTag child(CompoundTag data,String key){
        if(!data.contains(key))data.put(key,new CompoundTag());
        if(!data.contains(key,Tag.TAG_COMPOUND))throw new IllegalStateException("Damaged material ledger: "+key);
        return data.getCompound(key);
    }
    UUID identity(){
        if(!data.contains("id"))data.putUUID("id",UUID.randomUUID());
        return data.getUUID("id");
    }
    int count(String id){return data.getCompound("stock").getInt(id);}
    int held(String id){return data.getCompound("held").getInt(id);}
    int floor(String id){return data.getCompound("keep").getInt(id);}
    int cap(String id){
        var limits=data.getCompound("cap");
        return limits.contains(id)?Math.min(limits.getInt(id),size.each()):size.each();
    }
    int groupLimit(int group){
        String key="limit"+group;
        return data.contains(key)?Math.min(data.getInt(key),size.total()):size.total()*3/4;
    }
    // Never credit a missing or damaged counter as free stock. A pending external receipt
    // remains in custody until the owning operation is explicitly resolved.
    private boolean consistent(String id){
        if(!IDS.containsKey(id)||data.contains("id")&&!data.hasUUID("id"))return false;
        for(String section:SECTIONS)if(data.contains(section)&&!data.contains(section,Tag.TAG_COMPOUND))return false;
        var pending=data.getCompound("pending");
        if(pending.size()>256)return false;
        int sum=0;
        for(String key:pending.getAllKeys()){
            var row=pending.getCompound(key);
            int n=row.getInt("n");
            if(n<=0||n>2048||!row.hasUUID("actor")||!IDS.containsKey(row.getString("item")))return false;
            if(id.equals(row.getString("item")))sum+=n;
        }
        return sum==held(id)&&sum<=count(id);
    }
    private static final String[] SECTIONS={"stock","keep","cap","pending","held"};
    int spendable(String id){
        if(!consistent(id))return 0;
        int n=count(id),l=held(id),f=floor(id);
        return n>=0&&n<=2048&&l>=0&&l<=n&&f>=0&&f<=2048?Math.max(0,n-l-f):0;
    }
    int total(int group){
        CompoundTag rows=data.getCompound("stock");
        int n=0;
        for(String key:rows.getAllKeys()){
            var kind=IDS.get(key);
            int value=rows.getInt(key);
            if(kind==null||value<=0||value>2048)return Integer.MAX_VALUE;
            if(group<0||kind==group)n+=value;
        }
        return n;
    }
    int room(String id){
        Integer group=IDS.get(id);
        if(group==null||!consistent(id))return 0;
        return size.space(total(-1),data.getCompound("stock").size(),count(id),total(group),groupLimit(group),cap(id));
    }
    boolean add(String id,int n){
        if(n<=0||room(id)<n)return false;
        child(data,"stock").putInt(id,count(id)+n);
        return true;
    }
    boolean remove(String id,int n){
        if(n<=0||n>spendable(id))return false;
        set("stock",id,count(id)-n);
        return true;
    }
    void set(String section,String key,int n){
        if(n<0)throw new IllegalArgumentException("Negative material count");
        var rows=child(data,section);
        if(n==0)rows.remove(key);else rows.putInt(key,n);
    }
    // Record unresolved holds, including interrupted external actions. Never auto-release on restart.
    long lock(String id,int n,String use,UUID actor){
        if(n<=0||n>spendable(id)||data.getCompound("pending").size()>=256)return 0;
        long serial=data.getLong("next")+1;
        if(serial<=0||data.getCompound("pending").contains(Long.toString(serial)))return 0;
        var row=new CompoundTag();
        row.putString("item",id);row.putInt("n",n);row.putString("use",use);row.putUUID("actor",actor);
        child(data,"pending").put(Long.toString(serial),row);
        data.putLong("next",serial);
        set("held",id,held(id)+n);
        return serial;
    }
    boolean finish(long serial,boolean pay){
        String key=Long.toString(serial);
        var pending=data.getCompound("pending");
        var row=pending.getCompound(key);
        String id=row.getString("item");int n=row.getInt("n");
        if(n<=0||!consistent(id)||n>held(id)||held(id)>count(id))return false;
        if(pay)set("stock",id,count(id)-n);
        set("held",id,held(id)-n);
        pending.remove(key);
        return true;
    }
    static int credit(CompoundTag page){
        return page.contains("credit")?Math.clamp(page.getInt("credit"),0,BURST):BURST;
    }
    static void restore(CompoundTag page,int n){page.putInt("credit",Math.min(BURST,credit(page)+n));}
    static void charge(CompoundTag page,int n){page.putInt("credit",credit(page)-n);}

    /** Called only by bench rows that really got a work tick. Skipped windows never accumulate.
     * A rotating cursor shares one team budget, including when several benches ask in the same tick. */
    int automatic(long now,String key,int missing,int budget){
        var orders=data.getCompound("auto");
        var row=orders.getCompound(key);
        int need=Math.min(missing,row.getInt("left"));
        if(need<=0||budget<=0)return 0;
        row.putLong("checked",now);row.putInt("asked",need);
        if(!data.contains("roundTime")||data.getLong("roundTime")!=now){
            data.putLong("roundTime",now);
            int step=data.getInt("window")+1;
            data.putInt("window",step>=20?0:step);
            if(step>=20)divide(orders,now,budget);
        }
        if(!row.contains("due")||row.getLong("due")!=now)return 0;
        int count=Math.min(need,row.getInt("share"));
        row.remove("due");row.remove("share");
        return count;
    }
    private void divide(CompoundTag orders,long now,int budget){
        var rows=new java.util.ArrayList<String>();
        for(String key:orders.getAllKeys()){
            var row=orders.getCompound(key);
            if(row.contains("checked")&&row.getLong("checked")>=now-1&&row.getInt("left")>0){
                row.putInt("share",0);rows.add(key);
            }
        }
        if(rows.isEmpty())return;
        rows.sort(String::compareTo);
        int cursor=Math.floorMod(data.getInt("cursor"),rows.size());
        java.util.Map<String,Integer> available=new java.util.HashMap<>();
        for(int dry=0;dry<rows.size()&&budget>0;){
            String key=rows.get(cursor);
            cursor=(cursor+1)%rows.size();
            var row=orders.getCompound(key);
            String item=key.substring(key.lastIndexOf('/')+1);
            int left=available.computeIfAbsent(item,this::spendable);
            int share=row.getInt("share");
            if(left<=0||share>=Math.min(row.getInt("asked"),row.getInt("left"))){dry++;continue;}
            available.put(item,left-1);row.putLong("due",now);row.putInt("share",share+1);
            budget--;dry=0;
        }
        data.putInt("cursor",cursor);
    }
}
