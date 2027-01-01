package dev.frontier.industry;

import dev.frontier.core.IndustryLedger;
import dev.frontier.dispatch.Charter;
import dev.frontier.research.ResearchRules;
import dev.frontier.sky.SkyBill;
import dev.frontier.sky.SkyMenu;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.nbt.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import static dev.frontier.industry.ProductionPlan.*;

/** The S3 archive stores team planning figures only. No inventory or world
 * address is part of the request, the card or the comparison. */
@EventBusSubscriber(modid="frontier")
public final class PlanArchive {
    private PlanArchive(){}
    static final int FORMAT=1, SLOTS=8, LIMIT=40;
    static final String KEY="PlanArchiveS3";
    static final int READ=0, PRODUCT=1, SHIP=2, STUDY=3, CONTRACT=4, SKY=5, LOCAL_SKY=6;
    static final int OPEN=0, SAVE=1, CONFIRM=2;
    static final int OK=0, LOCKED=1, STALE=2, INVALID=3, TOO_MANY=4, EMPTY=5, SAVED=6, ASK=7,
        OFFLINE=8, DAMAGED=9, FORBIDDEN=10, BUSY=11;
    static final Spec VIEW=new Spec(READ,0,0,0,false,false);
    static final List<String> PRODUCTS=OPTIONS.keySet().stream().sorted().toList();

    /** Only bounded choices from the installed catalog cross the wire. */
    record Spec(int kind,int index,int option,int amount,boolean wet,boolean raw){
        Spec mode(boolean showRaw){return new Spec(kind,index,option,amount,wet,showRaw);}
        static Spec sky(SkyBill bill,boolean wet){
            for(int port=-1;port<8;port++)for(int tier=0;tier<=4;tier++)
                if(SkyBill.of(port,tier,null).title().equals(bill.title()))
                    return new Spec(bill.net()?LOCAL_SKY:SKY,port,tier,1,wet,bill.targets().size()>LIMIT);
            return VIEW;
        }
    }
    record Card(long version,long tick,String icon,String title,boolean raw,boolean wet,Map<String,Long> rows){
        Card{
            rows=Collections.unmodifiableMap(new TreeMap<>(rows));
            if(version<0||tick<0||icon.length()>96||title.isBlank()||title.length()>96
                ||rows.isEmpty()||rows.size()>LIMIT||!validId(icon))throw new IllegalArgumentException();
            rows.forEach((id,n)->{
                if(!validId(id)||n<=0||n>(1L<<48))throw new IllegalArgumentException();
            });
        }
        Card number(long n){return new Card(n,tick,icon,title,raw,wet,rows);}
        private static boolean validId(String key){
            return key.length()<=96&&(key.startsWith("frontier:")||key.startsWith("minecraft:"))
                &&ResourceLocation.tryParse(key)!=null;
        }
    }
    record Preview(int status,Card card){}
    static Preview compute(Spec q,SkyMenu menu,long tick){
        int index=q.index,n=q.amount,v=q.option;
        String icon,title;
        ProductionPlan plan;
        switch(q.kind){
            case READ->{require(VIEW.equals(q));return new Preview(OK,null);}
            case PRODUCT->{
                require(index>=0&&index<PRODUCTS.size());
                icon=PRODUCTS.get(index);
                var choices=OPTIONS.get(icon);
                require(!icon.equals(ARK)&&v>=0&&v<choices.size()&&n>=1&&n<=(FLUIDS.contains(icon)?100_000_000:4096));
                plan=new ProductionPlan(icon,n,choices.get(v),q.wet,Map.of());
                title="× "+n+(FLUIDS.contains(icon)?" mB":" 件")+" · 工艺 "+(v+1);
            }
            case SHIP->{
                require(index==0&&v>=1&&v<=ARK_LOTS&&n>=1&&n<=4096);
                plan=ark(v,n,q.wet,Map.of());
                icon=ARK;title=(v==ARK_LOTS?"整船":"备件 "+v+"/"+ARK_LOTS)+" × "+n;
            }
            case STUDY->{
                require(index>=0&&index<ResearchRules.ALL.size()&&n==1);
                var node=ResearchRules.ALL.get(index);
                require(v==0||v==1&&node.scale()&&!node.code().endsWith("3"));
                plan=new Study(node,v==1,Map.of()).plan(q.wet,Map.of());
                icon="frontier:trial_bench";title=node.code()+" "+node.name()+(v==1?" 算到满级":"")+" · 含已交";
            }
            case CONTRACT->{
                require(index>=0&&index<Charter.ALL.size()&&v==0);
                Charter order=Charter.ALL.get(index);
                require(n>=1&&n<=order.rounds());
                plan=new ProductionPlan(order,n,q.wet,Map.of());
                icon="frontier:seal_"+order.id();title=order.title()+" × "+n+" 轮";
            }
            case SKY,LOCAL_SKY->{
                require(index>=-1&&index<8&&v>=0&&v<=4&&n==1);
                if(q.kind==LOCAL_SKY&&menu==null)return new Preview(OFFLINE,null);
                // SkyBill reads only the existing menu's synchronized quota fields.
                var bill=SkyBill.of(index,v,q.kind==LOCAL_SKY?menu:null);
                if(q.kind==LOCAL_SKY&&!bill.net())return new Preview(OFFLINE,null);
                icon=SkyBill.KEY;title=bill.title()+(bill.net()?" · 现场还差":" · 总量");
                plan=new ProductionPlan(bill.targets(),bill.fee(),q.wet,Map.of());
            }
            default->throw new IllegalArgumentException();
        }
        var rows=q.raw?plan.raw:plan.targets;
        if(rows.size()>LIMIT)return new Preview(TOO_MANY,null);
        if(rows.isEmpty())return new Preview(EMPTY,null);
        return new Preview(OK,new Card(0,tick,icon,title,q.raw,q.wet,rows));
    }
    private static void require(boolean ok){if(!ok)throw new IllegalArgumentException();}

    /** A board revision is shared by all slots. No automatic reset on unknown versions. */
    record Board(long revision,Map<Integer,Card> slots){
        Board{slots=Collections.unmodifiableMap(new TreeMap<>(slots));}
        Board replace(int slot,Card draft){
            require(slot>=0&&slot<SLOTS&&revision>=0&&revision<Long.MAX_VALUE&&draft.version==0);
            var copy=new TreeMap<>(slots);
            copy.put(slot,draft.number(revision+1));
            return new Board(revision+1,copy);
        }
        CompoundTag encode(){
            var page=new CompoundTag();
            page.putInt("Format",FORMAT);page.putLong("Revision",revision);
            var entries=new CompoundTag();
            slots.forEach((i,c)->{
                var tag=new CompoundTag();
                tag.putLong("Version",c.version);tag.putLong("Tick",c.tick);
                tag.putString("Icon",c.icon);tag.putString("Title",c.title);
                tag.putBoolean("Raw",c.raw);tag.putBoolean("Wet",c.wet);
                var rows=new CompoundTag();c.rows.forEach(rows::putLong);
                tag.put("Rows",rows);entries.put(i.toString(),tag);
            });
            page.put("Cards",entries);
            return page;
        }
        static Board read(CompoundTag research){
            if(!research.contains(KEY))return new Board(0,Map.of());
            var page=research.getCompound(KEY);
            require(page.contains("Format",Tag.TAG_INT)&&page.getInt("Format")==FORMAT
                &&page.contains("Revision",Tag.TAG_LONG)&&page.contains("Cards",Tag.TAG_COMPOUND));
            long rev=page.getLong("Revision");
            var entries=page.getCompound("Cards");
            require(rev>0&&entries.size()>0&&entries.size()<=SLOTS);
            var cards=new TreeMap<Integer,Card>();
            var versions=new HashSet<Long>();
            for(String key:entries.getAllKeys()){
                require(key.length()==1&&key.charAt(0)>='0'&&key.charAt(0)<'0'+SLOTS);
                var tag=entries.getCompound(key);
                long version=tag.getLong("Version");
                require(tag.contains("Version",Tag.TAG_LONG)&&version>0&&version<=rev&&versions.add(version)
                    &&tag.contains("Tick",Tag.TAG_LONG)&&tag.contains("Raw",Tag.TAG_BYTE)&&tag.contains("Wet",Tag.TAG_BYTE));
                var fields=tag.getCompound("Rows");
                require(fields.size()<=LIMIT);
                var rows=new TreeMap<String,Long>();
                for(String id:fields.getAllKeys()){
                    require(fields.contains(id,Tag.TAG_LONG));
                    rows.put(id,fields.getLong(id));
                }
                cards.put(key.charAt(0)-'0',new Card(version,tag.getLong("Tick"),tag.getString("Icon"),tag.getString("Title"),
                    tag.getBoolean("Raw"),tag.getBoolean("Wet"),rows));
            }
            require(versions.contains(rev));
            return new Board(rev,cards);
        }
    }

    record Request(int format,int sequence,int action,int slot,long token,long revision,Spec spec) implements CustomPacketPayload{
        static final Type<Request> ID=new Type<>(Industry.id("plan_request"));
        static final StreamCodec<RegistryFriendlyByteBuf,Request> CODEC=StreamCodec.of((b,r)->{
            b.writeByte(r.format);b.writeInt(r.sequence);b.writeByte(r.action);b.writeByte(r.slot);
            b.writeLong(r.token);b.writeLong(r.revision);
            var q=r.spec;b.writeByte(q.kind);b.writeInt(q.index);b.writeInt(q.option);b.writeInt(q.amount);
            b.writeBoolean(q.wet);b.writeBoolean(q.raw);
        },b->new Request(b.readUnsignedByte(),b.readInt(),b.readUnsignedByte(),b.readByte(),b.readLong(),b.readLong(),
            new Spec(b.readUnsignedByte(),b.readInt(),b.readInt(),b.readInt(),b.readBoolean(),b.readBoolean())));
        public Type<Request> type(){return ID;}
    }
    record Reply(int sequence,int status,long token,boolean manager,int pending,Board board,Card preview) implements CustomPacketPayload{
        static final Type<Reply> ID=new Type<>(Industry.id("plan_reply"));
        static final StreamCodec<RegistryFriendlyByteBuf,Reply> CODEC=StreamCodec.of((b,r)->{
            b.writeByte(FORMAT);b.writeInt(r.sequence);b.writeByte(r.status);b.writeLong(r.token);
            b.writeBoolean(r.manager);b.writeByte(r.pending);
            b.writeLong(r.board.revision);
            for(int i=0;i<SLOTS;i++)write(b,r.board.slots.get(i));
            write(b,r.preview);
        },b->{
            require(b.readUnsignedByte()==FORMAT);
            int sequence=b.readInt(),status=b.readUnsignedByte();
            long token=b.readLong();boolean manager=b.readBoolean();int pending=b.readByte();
            long revision=b.readLong();
            var cards=new TreeMap<Integer,Card>();
            for(int i=0;i<SLOTS;i++){
                var card=read(b);
                if(card!=null)cards.put(i,card);
            }
            return new Reply(sequence,status,token,manager,pending,new Board(revision,cards),read(b));
        });
        public Type<Reply> type(){return ID;}
        private static void write(RegistryFriendlyByteBuf b,Card c){
            b.writeBoolean(c!=null);
            if(c==null)return;
            b.writeLong(c.version);b.writeLong(c.tick);b.writeUtf(c.icon,96);b.writeUtf(c.title,96);
            b.writeBoolean(c.raw);b.writeBoolean(c.wet);b.writeByte(c.rows.size());
            c.rows.forEach((id,count)->{b.writeUtf(id,96);b.writeLong(count);});
        }
        private static Card read(RegistryFriendlyByteBuf b){
            if(!b.readBoolean())return null;
            long version=b.readLong(),tick=b.readLong();String icon=b.readUtf(96),title=b.readUtf(96);
            boolean raw=b.readBoolean(),wet=b.readBoolean();int size=b.readUnsignedByte();
            require(size>0&&size<=LIMIT);
            var rows=new TreeMap<String,Long>();
            for(int i=0;i<size;i++)require(rows.put(b.readUtf(96),b.readLong())==null);
            return new Card(version,tick,icon,title,raw,wet,rows);
        }
    }
    @SubscribeEvent public static void register(RegisterPayloadHandlersEvent e){
        e.registrar("2")
            .playToServer(Request.ID,Request.CODEC,(packet,ctx)->{
                if(ctx.player() instanceof ServerPlayer p){
                    Reply result=handle(p,packet);
                    if(result!=null)ctx.reply(result);
                }
            }).playToClient(Reply.ID,Reply.CODEC,(packet,ctx)->PlanArchiveScreen.receive(packet));
    }
    private record Ticket(UUID team,long epoch,long rights,long expires,long revision,long token,
                          Spec spec,Card preview,int menu,int pending){}
    private static final class Session{
        long next,warning;
        Ticket ticket;
    }
    private static final Map<ServerPlayer,Session> USERS=new WeakHashMap<>();
    // While a preview is valid, revoke its display if the owner or rights
    // change. The write path independently validates all these fields.
    @SubscribeEvent public static void revoke(ServerTickEvent.Post event){
        var server=event.getServer();
        if(USERS.isEmpty()||server.getTickCount()%10!=0)return;
        long now=server.overworld().getGameTime();
        for(var it=USERS.entrySet().iterator();it.hasNext();){
            var entry=it.next();var p=entry.getKey();var session=entry.getValue();
            if(p.getServer()!=server)continue;
            if(p.isRemoved()||p.hasDisconnected()){it.remove();continue;}
            var t=session.ticket;
            if(t==null){if(now>=session.warning&&now>=session.next)it.remove();continue;}
            if(now<=t.expires&&p.isAlive()&&IndustryLedger.member(p,t.team)&&IndustryLedger.unlocked(server,t.team,"S3")
                &&IndustryLedger.epoch(server,t.team)==t.epoch&&IndustryLedger.revision(server,t.team)==t.rights)continue;
            session.ticket=null;
            PacketDistributor.sendToPlayer(p,new Reply(0,STALE,t.token,false,-1,new Board(0,Map.of()),null));
        }
    }
    private static Reply error(Request r,int status){
        return new Reply(r.sequence,status,0,false,-1,new Board(0,Map.of()),null);
    }
    private static SkyMenu local(ServerPlayer p){
        return p.containerMenu instanceof SkyMenu m&&m.stillValid(p)?m:null;
    }
    /** Main thread only. A second writer or membership change invalidates the whole preview. */
    static Reply handle(ServerPlayer p,Request r){
        var server=p.getServer();
        if(server==null||!server.isSameThread())return null;
        long now=server.overworld().getGameTime();
        var s=USERS.computeIfAbsent(p,ignored->new Session());
        if(now<s.next){
            if(now<s.warning)return null;
            s.warning=now+20;
            return error(r,BUSY);
        }
        s.next=now+4;
        var previous=s.ticket;s.ticket=null;
        if(!p.isAlive()||r.format!=FORMAT||r.sequence<=0||r.action<OPEN||r.action>CONFIRM)return error(r,INVALID);
        UUID team=IndustryLedger.team(p);
        if(team==null||!IndustryLedger.unlocked(server,team,"S3"))return error(r,LOCKED);
        long epoch=IndustryLedger.epoch(server,team),rights=IndustryLedger.revision(server,team);
        boolean manager=IndustryLedger.manager(p,team);
        if(r.action==OPEN){
            if(r.slot!=-1||r.token!=0||r.revision!=0)return error(r,INVALID);
        }else{
            if(!manager)return error(r,FORBIDDEN);
            if(r.slot<0||r.slot>=SLOTS||previous==null||!team.equals(previous.team)||previous.epoch!=epoch
                ||previous.rights!=rights||previous.expires<now||previous.token!=r.token||r.revision!=previous.revision
                ||!previous.spec.equals(r.spec)||previous.preview==null)return error(r,STALE);
        }
        CompoundTag research;Board board;
        try{
            research=IndustryLedger.account(server,team,"research");
            board=Board.read(research);
        }catch(IllegalStateException|IllegalArgumentException bad){return error(r,DAMAGED);}
        int status=OK,pending=-1,menu=-1;
        Card preview;
        if(r.action==OPEN){
            var active=r.spec.kind==LOCAL_SKY?local(p):null;
            if(active!=null)menu=active.containerId;
            try{
                var result=compute(r.spec,active,now);
                preview=result.card;status=result.status;
            }catch(IllegalArgumentException|ArithmeticException ex){return error(r,INVALID);}
        }else{
            if(board.revision!=previous.revision)return error(r,STALE);
            if(previous.menu>=0){
                var m=local(p);
                if(m==null||m.containerId!=previous.menu||!SkyBill.of(r.spec.index,r.spec.option,m).net())return error(r,OFFLINE);
            }
            menu=previous.menu;
            preview=previous.preview;
            if(r.action==SAVE&&board.slots.containsKey(r.slot)){
                status=ASK;pending=r.slot;
            }else{
                if(r.action==CONFIRM&&(previous.pending!=r.slot||!board.slots.containsKey(r.slot)))return error(r,STALE);
                if(board.revision==Long.MAX_VALUE)return error(r,DAMAGED);
                board=board.replace(r.slot,preview);
                research.put(KEY,board.encode());
                IndustryLedger.dirty(server);
                status=SAVED;
            }
        }
        long token=ThreadLocalRandom.current().nextLong(1,Long.MAX_VALUE);
        s.ticket=new Ticket(team,epoch,rights,now+1200,board.revision,token,r.spec,preview,menu,pending);
        return new Reply(r.sequence,status,token,manager,pending,board,preview);
    }
}
