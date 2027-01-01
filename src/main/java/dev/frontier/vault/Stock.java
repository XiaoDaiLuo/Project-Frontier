package dev.frontier.vault;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static dev.frontier.vault.VaultRules.*;

/** One sparse ledger per owner. Holds remain part of stock, so abort never needs free space. */
final class Stock {
    // Read-only fallback. CompoundTag.getCompound creates a fresh object for every missing key.
    private static final CompoundTag EMPTY=new CompoundTag();
    private static final String[] SECTIONS={"stock","keep","cap","pending","held"};
    final CompoundTag data;
    final Size size;
    Stock(CompoundTag data,Size size){
        this.data=data;this.size=size;
    }
    static boolean migratePersonal(CompoundTag data){return VaultMigration.migratePersonal(data);}
    static boolean migrateTeam(CompoundTag data){return VaultMigration.migrateTeam(data);}
    static CompoundTag child(CompoundTag data,String key){
        if(!data.contains(key))data.put(key,new CompoundTag());
        if(!data.contains(key,Tag.TAG_COMPOUND))throw new IllegalStateException("Damaged material ledger: "+key);
        return data.getCompound(key);
    }
    UUID identity(){
        if(!data.contains("id"))data.putUUID("id",UUID.randomUUID());
        return data.getUUID("id");
    }
    private CompoundTag read(String name){return data.get(name) instanceof CompoundTag rows?rows:EMPTY;}
    private static int counter(CompoundTag rows,String id){
        if(!rows.contains(id))return 0;
        return rows.contains(id,Tag.TAG_INT)?rows.getInt(id):-1;
    }
    int count(String id){return counter(read("stock"),id);}
    int held(String id){return counter(read("held"),id);}
    int floor(String id){return counter(read("keep"),id);}
    int cap(String id){
        var limits=read("cap");
        return limits.contains(id)?Math.min(counter(limits,id),size.each()):size.each();
    }
    int groupLimit(int group){
        String key="limit"+group;
        return data.contains(key)?Math.min(counter(data,key),size.total()):size.total();
    }
    // Never credit a missing or damaged counter as free stock. A pending external receipt
    // remains in custody until the owning operation is explicitly resolved.
    private boolean validSections(){
        if(data.contains("id")&&!data.hasUUID("id"))return false;
        for(String section:SECTIONS)if(data.contains(section)&&!data.contains(section,Tag.TAG_COMPOUND))return false;
        return read("pending").size()<=256;
    }
    // A direct action checks one material without allocating a map. Snapshots index all receipts once.
    private int pending(String id,Map<String,Integer> index){
        var pending=read("pending");
        int sum=0;
        for(String key:pending.getAllKeys()){
            var row=pending.getCompound(key);
            int n=counter(row,"n");
            var item=row.getString("item");
            if(n<=0||!row.hasUUID("actor")||!IDS.containsKey(item))return -1;
            if(index!=null){
                int before=index.getOrDefault(item,0);
                if(n>Integer.MAX_VALUE-before)return -1;
                index.put(item,before+n);
            }else if(item.equals(id)){
                if(n>Integer.MAX_VALUE-sum)return -1;
                sum+=n;
            }
        }
        return sum;
    }
    private boolean consistent(String id){
        if(!IDS.containsKey(id)||!validSections())return false;
        int stored=count(id),locked=held(id);
        return stored>=0&&locked>=0&&locked<=stored&&locked==pending(id,null)
            &&(stored!=0||!read("stock").contains(id));
    }
    int spendable(String id){
        if(!consistent(id))return 0;
        int keep=floor(id);
        return keep<0?0:Math.max(0,count(id)-held(id)-keep);
    }
    /** Only occupied material IDs are visited, regardless of the number of stored items. */
    CompoundTag available(int rights){
        var result=new CompoundTag();
        if(!validSections())return result;
        Map<String,Integer> reservations=Map.of();
        if(!read("pending").isEmpty()){
            reservations=new HashMap<>();
            if(pending(null,reservations)<0)return result;
        }
        var stock=read("stock");var held=read("held");var keep=read("keep");
        for(String id:stock.getAllKeys()){
            if(!applicable(rights,id))continue;
            int n=counter(stock,id),locked=counter(held,id),floor=counter(keep,id);
            if(locked<0||n<=locked||floor<0||locked!=reservations.getOrDefault(id,0))continue;
            int free=n-locked-floor;
            if(free>0)result.putInt(id,free);
        }
        return result;
    }
    long totalLong(int group){
        if(data.contains("stock")&&!data.contains("stock",Tag.TAG_COMPOUND))return Long.MAX_VALUE;
        var rows=read("stock");
        long n=0;
        for(String key:rows.getAllKeys()){
            var kind=IDS.get(key);
            int value=counter(rows,key);
            if(kind==null||value<=0)return Long.MAX_VALUE;
            if(group<0||kind==group)n+=value;
        }
        return n;
    }
    int room(String id){
        Integer group=IDS.get(id);
        if(size.total()==0||group==null||!consistent(id))return 0;
        int limit=cap(id),n=count(id),category=groupLimit(group);
        if(limit<=n||category<=0)return 0;
        // The sentinel means no category quota, not a shared 32-bit budget for different items.
        if(category==Integer.MAX_VALUE)return limit-n;
        long used=totalLong(group);
        return used>=category?0:(int)Math.min(limit-n,category-used);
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
        if(n<=0||actor==null||use==null||n>spendable(id)||read("pending").size()>=256)return 0;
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
