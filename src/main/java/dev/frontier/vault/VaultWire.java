package dev.frontier.vault;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/** Ordered server-to-client views. The client never sends dictionary offsets or inventory counts back.
 * A complete view replaces its predecessor. Patches explicitly remove vanished keys, including zero stock. */
final class VaultWire {
    private VaultWire(){}
    private static final String PATCH="$diff", DROPPED="$drop";
    private static final Set<String> TABLES=Set.of("stock","available","keep","held","cap","box");
    // The packet version pins this vocabulary. Sort it independently of registry or translation order.
    private static final String[] ITEMS=VaultRules.IDS.keySet().stream().sorted().toArray(String[]::new);
    private static final Map<String,Integer> INDEX=new HashMap<>();
    static { for(int i=0;i<ITEMS.length;i++)INDEX.put(ITEMS[i],i); }
    private static final int UNSET=-1,DENSE=-2;

    static CompoundTag delta(CompoundTag previous,CompoundTag next){
        var packet=new CompoundTag();
        if(previous!=null){
            packet.putBoolean(PATCH,true);
            var removed=new ListTag();
            for(String key:previous.getAllKeys())if(!next.contains(key))removed.add(StringTag.valueOf(key));
            if(!removed.isEmpty())packet.put(DROPPED,removed);
        }
        for(String key:next.getAllKeys()){
            Tag now=next.get(key),before=previous==null?null:previous.get(key);
            if(now.equals(before))continue;
            if(now instanceof CompoundTag rows){
                var prior=before instanceof CompoundTag old?old:null;
                if(TABLES.contains(key))packet.putIntArray(key,encode(prior,rows));
                else packet.put(key,delta(prior,rows));
            }else packet.put(key,now);
        }
        return packet;
    }
    /** A full dense table costs four bytes per catalog item. Small changes cost two ints per row.
     * Zero is a valid user quota, so removals have a separate on-wire marker. */
    private static int[] encode(CompoundTag before,CompoundTag rows){
        int[] pairs=new int[2*Math.min(ITEMS.length,rows.size()+(before==null?0:before.size()))];
        int at=0;
        for(String name:rows.getAllKeys()){
            Integer index=INDEX.get(name);
            if(index==null||!rows.contains(name,Tag.TAG_INT))continue;
            int value=rows.getInt(name);
            if(before!=null&&before.contains(name)&&before.getInt(name)==value)continue;
            pairs[at++]=index;
            pairs[at++]=Math.max(UNSET,value);
        }
        if(before!=null)for(String name:before.getAllKeys()){
            Integer index=INDEX.get(name);
            if(index==null||rows.contains(name))continue;
            pairs[at++]=index;
            pairs[at++]=UNSET;
        }
        if(at<=ITEMS.length)return Arrays.copyOf(pairs,at);
        int[] full=new int[ITEMS.length+1];
        full[0]=DENSE;
        for(int i=0;i<ITEMS.length;i++)full[i+1]=rows.contains(ITEMS[i],Tag.TAG_INT)?rows.getInt(ITEMS[i]):UNSET;
        return full;
    }
    /** Copy only the path that changed. Existing snapshots can still back a rendered screen. */
    static CompoundTag apply(CompoundTag previous,CompoundTag packet){
        boolean diff=packet.getBoolean(PATCH);
        var next=new CompoundTag();
        if(diff&&previous!=null){
            for(String key:previous.getAllKeys())next.put(key,previous.get(key));
            var dropped=packet.getList(DROPPED,Tag.TAG_STRING);
            for(int i=0;i<dropped.size();i++)next.remove(dropped.getString(i));
        }
        for(String key:packet.getAllKeys()){
            if(PATCH.equals(key)||DROPPED.equals(key))continue;
            Tag field=packet.get(key);
            if(field instanceof IntArrayTag values&&TABLES.contains(key)){
                next.put(key,decode(next.getCompound(key),values.getAsIntArray()));
            }else if(field instanceof CompoundTag nested){
                next.put(key,apply(next.getCompound(key),nested));
            }else next.put(key,field);
        }
        return next;
    }
    private static CompoundTag decode(CompoundTag previous,int[] values){
        var rows=new CompoundTag();
        if(values.length==ITEMS.length+1&&values[0]==DENSE){
            for(int i=0;i<ITEMS.length;i++)if(values[i+1]>=0)rows.putInt(ITEMS[i],values[i+1]);
            return rows;
        }
        if(values.length>2*ITEMS.length||values.length%2!=0)throw new IllegalArgumentException("Invalid warehouse table");
        for(String key:previous.getAllKeys())rows.put(key,previous.get(key));
        for(int i=0;i<values.length;i+=2){
            int key=values[i],value=values[i+1];
            if(key<0||key>=ITEMS.length||value<UNSET)throw new IllegalArgumentException("Invalid warehouse row");
            if(value==UNSET)rows.remove(ITEMS[key]);else rows.putInt(ITEMS[key],value);
        }
        return rows;
    }
}
