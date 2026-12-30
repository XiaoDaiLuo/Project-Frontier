package dev.frontier.haul;

import java.lang.ref.WeakReference;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Display only. The server sends visible cars, never waypoints, manifests or inventories. */
public final class HaulView {
    private HaulView() {}
    public record Body(UUID line, int index, int count, String kind, double x, double y, double z,
                       float yaw, float pitch, int load, boolean reverse, boolean fault, float open) {
        private Body interpolate(Body b, float t) {
            if (b == null || b.fault || !kind.equals(b.kind) || count != b.count
                    || Math.abs(x-b.x)+Math.abs(y-b.y)+Math.abs(z-b.z) > 7) return this;
            return new Body(line,index,count,kind,Mth.lerp(t,b.x,x),Mth.lerp(t,b.y,y),Mth.lerp(t,b.z,z),
                    Mth.rotLerp(t,b.yaw,yaw),Mth.lerp(t,b.pitch,pitch),load,reverse,fault,Mth.lerp(t,b.open,open));
        }
    }
    private record Key(UUID line, int car) {}
    private static final List<String> TYPES = List.of("motor","dry","tank","power");
    private static WeakReference<Level> world = new WeakReference<>(null);
    private static Map<Key,Body> previous = Map.of(), current = Map.of();
    private static long received;
    private static int interval;

    /** Called on the render thread. Hold the last sample, never extrapolate past a station. */
    public static List<Body> visible(float partialTick) {
        Level level = world.get();
        if (level == null || current.isEmpty() || level.getGameTime()-received > 30) return List.of();
        float t = Mth.clamp((level.getGameTime()-received+partialTick)/Math.max(1,interval),0,1);
        List<Body> result = new ArrayList<>(current.size());
        current.forEach((key,b) -> {
            if (dev.frontier.sky.ClientChunks.loaded(level,BlockPos.containing(b.x,b.y,b.z)))
                result.add(b.fault ? b : b.interpolate(previous.get(key),t));
        });
        return List.copyOf(result);
    }

    private record Frame(List<Body> cars) implements CustomPacketPayload {
        static final Type<Frame> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","haul_view"));
        static final StreamCodec<RegistryFriendlyByteBuf, Frame> CODEC = StreamCodec.ofMember(Frame::write,Frame::read);
        @Override public Type<Frame> type() { return TYPE; }
        private void write(RegistryFriendlyByteBuf buf) {
            Map<UUID,List<Body>> lines = new LinkedHashMap<>();
            for (Body b : cars) lines.computeIfAbsent(b.line,k->new ArrayList<>()).add(b);
            buf.writeVarInt(lines.size());
            lines.forEach((id,bodies)->{
                Body first = bodies.getFirst();
                BlockPos base = BlockPos.containing(first.x,first.y,first.z);
                buf.writeUUID(id);
                buf.writeBlockPos(base);
                buf.writeByte(first.count | (first.reverse ? 8 : 0) | (first.fault ? 16 : 0));
                buf.writeByte(Math.round(255*first.open));
                buf.writeByte(bodies.size());
                for (Body b : bodies) {
                    buf.writeByte(b.index | TYPES.indexOf(b.kind)<<3 | b.load<<5);
                    buf.writeShort((int)Math.round((b.x-base.getX())*512));
                    buf.writeShort((int)Math.round((b.y-base.getY())*512));
                    buf.writeShort((int)Math.round((b.z-base.getZ())*512));
                    buf.writeShort(Math.round(b.yaw*128));
                    buf.writeShort(Math.round(b.pitch*128));
                }
            });
        }
        private static Frame read(RegistryFriendlyByteBuf buf) {
            int n = buf.readVarInt();
            if (n < 0 || n > 128) throw new IllegalArgumentException("Invalid line count");
            List<Body> bodies = new ArrayList<>();
            for (int i=0; i<n; i++) {
                UUID id = buf.readUUID();
                BlockPos base = buf.readBlockPos();
                int flags = buf.readUnsignedByte(), count = flags & 7;
                float open = buf.readUnsignedByte()/255f;
                int size = buf.readUnsignedByte();
                if (count<1 || count>6 || size>count+1) throw new IllegalArgumentException("Invalid consist");
                for (int j=0; j<size; j++) {
                    int f = buf.readUnsignedByte();
                    bodies.add(new Body(id,f&7,count,TYPES.get((f>>3)&3),
                            base.getX()+buf.readShort()/512d, base.getY()+buf.readShort()/512d,
                            base.getZ()+buf.readShort()/512d,buf.readShort()/128f,buf.readShort()/128f,
                            (f>>5)&3,(flags&8)!=0,(flags&16)!=0,open));
                }
            }
            return new Frame(bodies);
        }
        private void accept(Level level) {
            if (!level.isClientSide || level.dimension()!=Level.OVERWORLD) return;
            long now = level.getGameTime();
            previous = world.get()==level && now>=received && now-received<=10 ? current : Map.of();
            interval = Math.clamp(now-received,1,5);
            current = new LinkedHashMap<>();
            for (Body b : cars) current.put(new Key(b.line,b.index),b);
            world = new WeakReference<>(level);
            received = now;
        }
    }
    static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").playToClient(Frame.TYPE,Frame.CODEC,(frame,context)->frame.accept(context.player().level()));
    }
    static void send(ServerPlayer player, List<Body> cars) {
        PacketDistributor.sendToPlayer(player,new Frame(List.copyOf(cars)));
    }
    static void unload(Level level) {
        if (level.isClientSide && world.get()==level) {
            world.clear();
            previous = current = Map.of();
        }
    }
}
