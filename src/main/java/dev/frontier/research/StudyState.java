package dev.frontier.research;

import dev.frontier.core.IndustryLedger;
import java.nio.ByteBuffer;
import java.util.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Read-only planner data. The network request contains only a correlation number.
 * No menu, station, destination team, proof, permission grant or settlement is involved. */
@EventBusSubscriber(modid="frontier")
public final class StudyState {
    private StudyState(){}
    private static final int PERIOD=10, WATCH=100;
    static final int TTL=60;
    private static final UUID NONE=new UUID(0,0);
    private static final Map<ServerPlayer,Session> sessions=new IdentityHashMap<>();
    private record Identity(UUID team,long epoch,long revision){}
    private record Session(int tick,Identity viewer){}
    private static Identity identity(ServerPlayer player){
        if(player==null||player.getServer()==null||!player.getServer().isSameThread()||!player.isAlive())return null;
        UUID team=IndustryLedger.team(player);
        if(team==null||!IndustryLedger.active(player.getServer(),team))return null;
        return new Identity(team,IndustryLedger.epoch(player.getServer(),team),IndustryLedger.revision(player.getServer(),team));
    }
    /** The same sparse, immutable values used by ProductionPlan.Study. Never expose raw account tags. */
    public static Map<String,Integer> paid(ServerPlayer player){
        var viewer=identity(player);
        return viewer==null?Map.of():payments(player,viewer,grants(player,viewer));
    }
    public static Set<String> unlocks(ServerPlayer player){
        var viewer=identity(player);
        return viewer==null?Set.of():grants(player,viewer);
    }
    private static Map<String,Integer> payments(ServerPlayer player,Identity viewer,Set<String> grants){
        var book=new ResearchBook(player.getServer(),viewer.team);
        // Index the same locks as ResearchBook.busy once for the whole bill. A
        // read-only preview must not allocate an empty benches table in the save.
        var stations=book.root.getCompound("benches");
        var busy=new HashMap<String,Integer>();
        for(String id:stations.getAllKeys()){
            var row=stations.getCompound(id);
            int batch=row.getInt("batch");
            if(batch>0)busy.merge(row.getString("owner")+"/"+row.getString("kind"),batch,Integer::sum);
        }
        Map<String,Integer> result=new LinkedHashMap<>();
        for(var n:ResearchRules.ALL){
            boolean done=grants.contains(n.code());
            n.goods().forEach((id,count)->{
                int credit=done?count:book.paid(n,id);
                if(credit>0&&credit<=count)result.put(n.code()+"/"+id,credit);
            });
            n.samples().forEach((key,count)->{
                if(n.owner(key)!=n)return;
                String line=n.code()+"/"+key;
                int tested=done?count:book.paid(n,key);
                if(tested<0||tested>count)tested=0;
                if(tested>0)result.put(line,tested);
                if(tested==count)return;
                var sample=ResearchRules.SAMPLES.get(key);
                int left=count-tested,waiting=Math.max(0,left-busy.getOrDefault(line,0));
                for(int side=0;side<2;side++){
                    // Unread samples already on a bench or paid in part reduce
                    // material demand without being reported to JEI as complete.
                    int credit=left*sample.units(side)-ResearchInputs.due(book,n,sample,side,waiting);
                    if(credit>0)result.put(line+"/"+side,credit);
                }
            });
        }
        // Legacy stock is shared across levels. The planner must allocate it
        // once per combined bill, never once per project in the snapshot.
        Bill.STOCK.forEach((key,limit)->{
            int count=Math.min(limit,book.stock(key));
            if(count>0)result.put("spare/"+key,count);
        });
        return Map.copyOf(result);
    }
    private static Set<String> grants(ServerPlayer player,Identity viewer){
        Set<String> result=new HashSet<>();
        for(String code:Bill.CODES)if(IndustryLedger.unlocked(player.getServer(),viewer.team,code))result.add(code);
        return Set.copyOf(result);
    }
    /** Request periodically while showing a live estimate. Use ready() to distinguish a fresh team from a cache miss. */
    public static void request(){if(FMLEnvironment.dist.isClient())StudyClient.request();}
    private static Values current(){return FMLEnvironment.dist.isClient()?StudyClient.current():null;}
    public static boolean ready(){return current()!=null;}
    public static Map<String,Integer> paid(){var v=current();return v==null?Map.of():v.paid;}
    public static Set<String> unlocks(){var v=current();return v==null?Set.of():v.unlocks;}

    record Values(Map<String,Integer> paid,Set<String> unlocks){}
    /** Fixed-size, ordered by the bundled catalogue. No transmitted keys or variable-length counts. */
    static final class Bill {
        record Row(String key,int limit){
            int bits(){return Integer.SIZE-Integer.numberOfLeadingZeros(limit);}
        }
        static final List<String> CODES=ResearchRules.ALL.stream().map(ResearchRules.Node::code).toList();
        static final Map<String,Integer> STOCK=stockLimits();
        static final List<Row> ROWS=rows();
        static final int BYTES=4+(CODES.size()+7)/8+(ROWS.stream().mapToInt(Row::bits).sum()+7)/8;
        static final int SCHEMA=Objects.hash(CODES,ROWS);
        static final int CAP=512;
        static {if(BYTES>CAP)throw new IllegalStateException("Update study packet bounds");}
        private static Map<String,Integer> stockLimits(){
            var limits=new LinkedHashMap<String,Integer>();
            for(var n:ResearchRules.ALL)n.samples().forEach((k,count)->{
                if(n.owner(k)==n)limits.merge(k,count,Integer::sum);
            });
            return Collections.unmodifiableMap(limits);
        }
        private static List<Row> rows(){
            List<Row> list=new ArrayList<>();
            for(var n:ResearchRules.ALL){
                n.goods().forEach((id,count)->add(list,n.code()+"/"+id,count));
                n.samples().forEach((k,count)->{
                    if(n.owner(k)!=n)return;
                    String line=n.code()+"/"+k;
                    add(list,line,count);
                    for(int i=0;i<2;i++)add(list,line+"/"+i,count*ResearchRules.SAMPLES.get(k).units(i));
                });
            }
            STOCK.forEach((key,count)->add(list,"spare/"+key,count));
            return List.copyOf(list);
        }
        private static void add(List<Row> rows,String key,int price){
            if(price<1||price>65535)throw new IllegalStateException("Invalid study cost "+key);
            rows.add(new Row(key,price));
        }
        static byte[] encode(Values values){
            var body=ByteBuffer.allocate(BYTES).putInt(SCHEMA);
            for(int i=0;i<CODES.size();i+=8){
                int flags=0;
                for(int j=0;j<8&&i+j<CODES.size();j++)if(values.unlocks.contains(CODES.get(i+j)))flags|=1<<j;
                body.put((byte)flags);
            }
            // Each field needs at most 16 bits. At most 7 bits carry over.
            int pending=0,bits=0;
            for(var row:ROWS){
                int count=values.paid.getOrDefault(row.key,0);
                if(count<0||count>row.limit)throw new IllegalArgumentException("Invalid study credit "+row.key);
                pending|=count<<bits;
                bits+=row.bits();
                while(bits>=8){body.put((byte)pending);pending>>>=8;bits-=8;}
            }
            if(bits>0)body.put((byte)pending);
            return body.array();
        }
        static Values decode(byte[] bytes){
            if(bytes.length!=BYTES)return null;
            var body=ByteBuffer.wrap(bytes);
            if(body.getInt()!=SCHEMA)return null;
            Set<String> grants=new HashSet<>();
            for(int i=0;i<CODES.size();i+=8){
                int flags=Byte.toUnsignedInt(body.get());
                for(int j=0;j<8;j++)if((flags&(1<<j))!=0){
                    if(i+j>=CODES.size())return null;
                    grants.add(CODES.get(i+j));
                }
            }
            Map<String,Integer> paid=new LinkedHashMap<>();
            int pending=0,bits=0;
            for(var row:ROWS){
                int width=row.bits();
                while(bits<width){pending|=Byte.toUnsignedInt(body.get())<<bits;bits+=8;}
                int n=pending&((1<<width)-1);
                pending>>>=width;
                bits-=width;
                if(n>row.limit)return null;
                if(n>0)paid.put(row.key,n);
            }
            if(pending!=0)return null;
            return new Values(Map.copyOf(paid),Set.copyOf(grants));
        }
    }
    record Query(long ticket) implements CustomPacketPayload {
        static final Type<Query> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","study_query"));
        static final StreamCodec<RegistryFriendlyByteBuf,Query> CODEC=StreamCodec.of(
                (b,q)->b.writeLong(q.ticket),b->new Query(b.readLong()));
        @Override public Type<Query> type(){return ID;}
    }
    private record Reply(long ticket,UUID team,byte[] body) implements CustomPacketPayload {
        static final Type<Reply> ID=new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","study_view"));
        static final StreamCodec<RegistryFriendlyByteBuf,Reply> CODEC=StreamCodec.of(
                (b,r)->{b.writeLong(r.ticket);b.writeUUID(r.team);b.writeByteArray(r.body);},
                b->new Reply(b.readLong(),b.readUUID(),b.readByteArray(Bill.CAP)));
        @Override public Type<Reply> type(){return ID;}
    }
    @SubscribeEvent public static void register(RegisterPayloadHandlersEvent event){
        var net=event.registrar("2");
        net.playToServer(Query.ID,Query.CODEC,(q,ctx)->{
            if(q.ticket==0||!(ctx.player() instanceof ServerPlayer p))return;
            int now=p.serverLevel().getServer().getTickCount();
            var previous=sessions.get(p);
            if(previous!=null&&now-previous.tick<PERIOD)return;
            var viewer=identity(p);
            sessions.put(p,new Session(now,viewer));
            if(viewer==null){PacketDistributor.sendToPlayer(p,new Reply(q.ticket,NONE,new byte[0]));return;}
            var unlocked=grants(p,viewer);
            var body=Bill.encode(new Values(payments(p,viewer,unlocked),unlocked));
            PacketDistributor.sendToPlayer(p,new Reply(q.ticket,viewer.team,body));
        });
        net.playToClient(Reply.ID,Reply.CODEC,(r,ctx)->StudyClient.receive(r.ticket,r.team,r.body));
    }
    /** Only recently queried connections receive revocations. A->B->A also changes the revision. */
    @SubscribeEvent public static void tick(ServerTickEvent.Post event){
        int now=event.getServer().getTickCount();
        for(var it=sessions.entrySet().iterator();it.hasNext();){
            var e=it.next();ServerPlayer p=e.getKey();Session session=e.getValue();
            if(p.getServer()!=event.getServer())continue;
            if(p.isRemoved()||p.hasDisconnected()||now-session.tick>=WATCH){it.remove();continue;}
            if(session.viewer!=null&&!session.viewer.equals(identity(p))){
                e.setValue(new Session(now-PERIOD,null));
                PacketDistributor.sendToPlayer(p,new Reply(0,NONE,new byte[0]));
            }
        }
    }
    @SubscribeEvent public static void logout(PlayerEvent.PlayerLoggedOutEvent e){
        if(e.getEntity() instanceof ServerPlayer p)sessions.remove(p);
    }
    @SubscribeEvent public static void stopped(ServerStoppedEvent event){sessions.clear();}
}
