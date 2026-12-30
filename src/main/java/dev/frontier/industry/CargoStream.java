package dev.frontier.industry;

import java.util.*;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.shorts.Short2ObjectOpenHashMap;
import net.minecraft.core.*;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.*;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * A visual channel, completely independent of inventory, item components and block updates.
 * Nearby viewers share immutable section snapshots. Entries are sorted spatially for compression.
 * No player can set a cargo state. Wire data travels strictly from server to client.
 */
final class CargoStream {
    private static final int RADIUS=32, MAX_SECTION=4096, LIMIT=8192, MAX_SECTIONS=125;
    private static final Map<ServerLevel,CargoStream> WORLDS=new IdentityHashMap<>();
    private final Long2ObjectOpenHashMap<Section> occupied=new Long2ObjectOpenHashMap<>();
    private final IdentityHashMap<ServerPlayer,Watch> previous=new IdentityHashMap<>();
    private long version;
    private int active;
    // Client render thread only. A new frame implicitly clears *all* omitted pictures,
    // without retaining old client levels, chunk references or stacks in a global table.
    static long picture;
    private record Slice(long section,short[] cells,int[] cargo){
        Slice clip(Vec3 eye,double radius2,int budget){
            var s=SectionPos.of(section);
            double dx=eye.x-s.minBlockX()-.5,dy=eye.y-s.minBlockY()-.5,dz=eye.z-s.minBlockZ()-.5;
            if(cells.length<=budget){
                double x=7.5+Math.abs(dx-7.5),y=7.5+Math.abs(dy-7.5),z=7.5+Math.abs(dz-7.5);
                if(x*x+y*y+z*z<=radius2)return this;
            }
            int limit=Math.min(cells.length,budget),size=0;
            short[] positions=new short[limit];int[] items=new int[limit];
            for(int i=0;i<cells.length&&size<limit;i++){
                short cell=(short)(cells[i]&4095);
                double x=dx-SectionPos.sectionRelativeX(cell),y=dy-SectionPos.sectionRelativeY(cell),z=dz-SectionPos.sectionRelativeZ(cell);
                if(x*x+y*y+z*z>radius2)continue;
                positions[size]=cells[i];items[size++]=cargo[i];
            }
            return new Slice(section,size==limit?positions:Arrays.copyOf(positions,size),size==limit?items:Arrays.copyOf(items,size));
        }
    }
    private record Frame(ResourceLocation dimension,long tick,List<Slice> slices) implements CustomPacketPayload {
        static final Type<Frame> ID=new Type<>(Industry.id("cargo"));
        static final StreamCodec<RegistryFriendlyByteBuf,Frame> STREAM=StreamCodec.ofMember(Frame::encode,Frame::decode);
        @Override public Type<Frame> type(){return ID;}
        void encode(RegistryFriendlyByteBuf out){
            out.writeResourceLocation(dimension);out.writeVarLong(tick);out.writeVarInt(slices.size());
            for(var s:slices){
                out.writeLong(s.section);out.writeVarInt(s.cells.length);
                // Delta in the low twelve bits, movement phase in the high four.
                int last=0;
                for(int i=0;i<s.cells.length;i++){
                    int cell=s.cells[i]&4095;
                    out.writeShort((s.cells[i]&0xf000)|(cell-last));
                    out.writeVarInt(s.cargo[i]);last=cell;
                }
            }
        }
        static Frame decode(RegistryFriendlyByteBuf in){
            var dim=in.readResourceLocation();
            long tick=in.readVarLong();
            int size=in.readVarInt(),budget=LIMIT;
            if(size<0||size>MAX_SECTIONS)throw new IllegalArgumentException("Invalid cargo section count");
            var list=new ArrayList<Slice>(size);
            for(int j=0;j<size;j++){
                long key=in.readLong();int count=in.readVarInt();
                if(count<=0||count>MAX_SECTION||count>budget)throw new IllegalArgumentException("Invalid visual batch");
                budget-=count;
                var cells=new short[count];var items=new int[count];
                int pos=0;
                for(int i=0;i<count;i++){
                    int entry=in.readUnsignedShort();
                    pos+=entry&4095;
                    if(pos>4095)throw new IllegalArgumentException("Invalid cargo offset");
                    cells[i]=(short)((entry&0xf000)|pos);
                    items[i]=in.readVarInt();
                }
                list.add(new Slice(key,cells,items));
            }
            return new Frame(dim,tick,list);
        }
        void apply(Level level){
            if(!level.isClientSide||!level.dimension().location().equals(dimension))return;
            long id=++picture;
            long now=level.getGameTime();
            CargoMotion.begin(tick,now);
            var p=new BlockPos.MutableBlockPos();
            for(var slice:slices){
                var sec=SectionPos.of(slice.section);
                var chunk=level.getChunkSource().getChunkNow(sec.x(),sec.z());
                if(chunk==null)continue;
                for(int i=0;i<slice.cells.length;i++){
                    short v=slice.cells[i],local=(short)(v&4095);
                    p.set(sec.relativeToBlockX(local),sec.relativeToBlockY(local),sec.relativeToBlockZ(local));
                    if(chunk.getBlockEntity(p) instanceof LineEntity line&&!line.kind.wet&&!line.kind.depot){
                        line.picture(id,now,slice.cargo[i],(v>>>12)&15);
                        if(line.visible())CargoMotion.add(line,(v>>>12)&15);
                    }
                }
            }
        }
    }
    // Keep a stable index of previously occupied links. A transfer within a
    // loaded factory touches two counters; it doesn't remove or insert a map
    // entry. Sorting is only necessary after construction or chunk changes.
    static final class Section {
        final CargoStream owner;
        final long key;
        final Short2ObjectOpenHashMap<LineEntity> links=new Short2ObjectOpenHashMap<>(4);
        long changed,builtAt=-1,movingUntil;
        int count;
        short[] order;
        Slice cached;
        Section(CargoStream owner,long key){this.owner=owner;this.key=key;}
        void update(boolean had,boolean has){
            if(had!=has){
                int delta=has?1:-1;
                count+=delta;owner.active+=delta;
            }
            changed=++owner.version;
            cached=null;
        }
        void detach(LineEntity line,boolean visible){
            if(!links.remove(SectionPos.sectionRelativePos(line.getBlockPos()),line))return;
            order=null;
            update(visible,false);
            if(links.isEmpty())owner.occupied.remove(key);
        }
        Slice sample(long tick){
            if(builtAt==tick&&cached!=null)return cached;
            if(order==null){order=links.keySet().toShortArray();Arrays.sort(order);}
            short[] cells=new short[count];int[] items=new int[count];int n=0;
            for(short pos:order){
                var line=links.get(pos);
                var stack=line.display();
                if(stack.isEmpty()||n==count)continue;
                cells[n]=(short)(pos|(line.remaining(tick)<<12));
                items[n++]=(Item.getId(stack.getItem())<<9)|((Math.min(64,stack.getCount())-1)<<3)|line.arrival().ordinal();
            }
            builtAt=tick;
            return cached=new Slice(key,n==count?cells:Arrays.copyOf(cells,n),n==count?items:Arrays.copyOf(items,n));
        }
    }
    private static final class Watch {
        final ArrayList<Section> sections=new ArrayList<>();
        long revision=-1,sent=-1,eye;
        boolean shown;
    }
    static void init(IEventBus bus){
        bus.addListener(CargoStream::register);
        NeoForge.EVENT_BUS.addListener(CargoStream::tick);
        NeoForge.EVENT_BUS.addListener(CargoStream::unload);
    }
    private static void register(RegisterPayloadHandlersEvent event){
        event.registrar("2").playToClient(Frame.ID,Frame.STREAM,(packet,context)->packet.apply(context.player().level()));
    }
    private static void unload(LevelEvent.Unload e){
        if(e.getLevel() instanceof ServerLevel w)WORLDS.remove(w);
        else if(e.getLevel().isClientSide()){picture++;CargoMotion.clear();}
    }
    static Section attach(ServerLevel world,LineEntity line){
        CargoStream stream=WORLDS.computeIfAbsent(world,w->new CargoStream());
        var pos=line.getBlockPos();
        long key=SectionPos.asLong(pos);
        short index=SectionPos.sectionRelativePos(pos);
        var section=stream.occupied.get(key);
        if(section==null){section=new Section(stream,key);stream.occupied.put(key,section);}
        var prior=section.links.put(index,line);
        if(prior!=null&&!prior.display().isEmpty())section.update(true,false);
        section.order=null;
        return section;
    }
    private static void tick(LevelTickEvent.Post e){
        if(!(e.getLevel() instanceof ServerLevel w)||(w.getGameTime()&1)!=0)return;
        var stream=WORLDS.get(w);
        if(stream==null)return;
        var viewers=w.players();
        if(!stream.previous.isEmpty())stream.previous.keySet().removeIf(p->p.isRemoved()||!viewers.contains(p));
        for(var sp:viewers)if(sp.connection!=null&&sp.connection.getConnection().isConnected())
            stream.send(sp,w.getGameTime());
    }
    private static double gap(double coord,int section){return Math.max(0,Math.abs(coord-((section<<4)+8))-8);}
    private static double distance(Vec3 eye,int x,int y,int z){
        double dx=gap(eye.x,x),dy=gap(eye.y,y),dz=gap(eye.z,z);
        return dx*dx+dy*dy+dz*dz;
    }
    private void send(ServerPlayer sp,long tick){
        var old=previous.get(sp);
        if(active==0&&old==null)return;
        Vec3 eye=sp.getCamera().getEyePosition();
        int x=SectionPos.blockToSectionCoord(eye.x),y=SectionPos.blockToSectionCoord(eye.y),z=SectionPos.blockToSectionCoord(eye.z);
        var nearby=new ArrayList<Section>();
        long revision=0,movingUntil=0;int total=0;
        for(int ax=x-2;ax<=x+2;ax++)for(int ay=y-2;ay<=y+2;ay++)for(int az=z-2;az<=z+2;az++){
            var s=occupied.get(SectionPos.asLong(ax,ay,az));
            if(s==null||s.count==0||distance(eye,ax,ay,az)>RADIUS*RADIUS)continue;
            nearby.add(s);revision=Math.max(revision,s.changed);total+=s.count;
            movingUntil=Math.max(movingUntil,s.movingUntil);
        }
        if(nearby.isEmpty()){
            if(old!=null){
                previous.remove(sp);
                if(old.shown)PacketDistributor.sendToPlayer(sp,new Frame(sp.level().dimension().location(),tick,List.of()));
            }
            return;
        }
        if(old==null){old=new Watch();previous.put(sp,old);}
        long view=BlockPos.containing(eye).asLong();
        // A lone slow belt may not change inventory for eight ticks. Deliver
        // its intermediate positions and final resting point before idling.
        if(revision==old.revision&&old.sent>=movingUntil&&tick-old.sent<20&&old.eye==view&&nearby.equals(old.sections))return;
        old.sections.clear();old.sections.addAll(nearby);old.revision=revision;old.sent=tick;old.eye=view;
        double radius2=RADIUS*RADIUS;
        if(total>LIMIT){
            // A 12-block sphere fits the budget even at one load per block.
            // Tighten the radius at the first overflowing section instead of
            // hiding an entire nearby belt at a section boundary.
            nearby.sort(Comparator.comparingDouble(s->distance(eye,SectionPos.x(s.key),SectionPos.y(s.key),SectionPos.z(s.key))));
            int seen=0;
            for(var s:nearby)if((seen+=s.count)>LIMIT){
                radius2=Math.max(144,distance(eye,SectionPos.x(s.key),SectionPos.y(s.key),SectionPos.z(s.key)));
                break;
            }
        }
        int budget=LIMIT;
        var slices=new ArrayList<Slice>(nearby.size());
        for(var s:nearby){
            if(budget==0)break;
            if(distance(eye,SectionPos.x(s.key),SectionPos.y(s.key),SectionPos.z(s.key))>radius2)continue;
            var slice=s.sample(tick).clip(eye,radius2,budget);
            if(slice.cells.length==0)continue;
            slices.add(slice);
            budget-=slice.cells.length;
        }
        // Edge sections can be within the bounding sphere while every load
        // misses it. Never stream empty packets to that outer shell.
        boolean show=!slices.isEmpty();
        if(show||old.shown)PacketDistributor.sendToPlayer(sp,new Frame(sp.level().dimension().location(),tick,slices));
        old.shown=show;
    }
}
