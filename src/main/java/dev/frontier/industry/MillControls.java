package dev.frontier.industry;

import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Client can only choose a rotation or a direction. Position and footprint are always recomputed server-side. */
final class MillControls {
    private static final String KEY="frontier:placement_turn";
    static void init(IEventBus bus) {
        bus.addListener(MillControls::register);
        NeoForge.EVENT_BUS.addListener(MillControls::reset);
    }
    static int turns(Player p){return p==null?0:p.getPersistentData().getByte(KEY)&3;}
    static void set(Player p,int n){p.getPersistentData().putByte(KEY,(byte)(n&3));}
    private static final String BELT="frontier:belt_direction";
    private static final String SLOPE="frontier:belt_slope";
    static Direction belt(Player p) {
        int id=p==null?0:p.getPersistentData().getByte(BELT);
        return id>=1&&id<=6?Direction.from3DDataValue(id-1):null;
    }
    static void belt(Player p,Direction face) {
        belt(p,face,0);
    }
    static int slope(Player p) {
        return p==null ? 0 : Integer.signum(p.getPersistentData().getByte(SLOPE));
    }
    static void belt(Player p,Direction face,int slope) {
        p.getPersistentData().putByte(BELT,(byte)(face==null?0:face.get3DDataValue()+1));
        p.getPersistentData().putByte(SLOPE,(byte)(face!=null&&face.getAxis().isVertical()?0:Integer.signum(slope)));
    }
    private static void reset(PlayerEvent.PlayerLoggedInEvent e){
        set(e.getEntity(),0);
        belt(e.getEntity(),null);
    }
    record BeltDirection(Direction face,int slope) implements CustomPacketPayload {
        BeltDirection(Direction face){this(face,0);}
        static final Type<BeltDirection> ID=new Type<>(Industry.id("turn_belt"));
        static final StreamCodec<RegistryFriendlyByteBuf,BeltDirection> CODEC=StreamCodec.of(
            (out,n)->out.writeByte((n.face==null?0:n.face.get3DDataValue()+1)|(n.slope>0?8:n.slope<0?16:0)), buf->{
                int bits=buf.readUnsignedByte(),id=bits&7;
                return new BeltDirection(id>=1&&id<=6?Direction.from3DDataValue(id-1):null,
                    switch(bits>>3){case 1->1;case 2->-1;default->0;});
            });
        public Type<BeltDirection> type(){return ID;}
    }
    record Orient(int turns) implements CustomPacketPayload {
        static final Type<Orient> ID=new Type<>(Industry.id("turn_mill"));
        static final StreamCodec<RegistryFriendlyByteBuf,Orient> CODEC=StreamCodec.of(
            (out,n)->out.writeByte(n.turns()&3),buf->new Orient(buf.readUnsignedByte()&3));
        public Type<Orient> type(){return ID;}
    }
    private static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("2").playToServer(BeltDirection.ID,BeltDirection.CODEC,(packet,ctx)->belt(ctx.player(),packet.face(),packet.slope()));
        event.registrar("2").playToServer(Orient.ID,Orient.CODEC,(packet,ctx)->set(ctx.player(),packet.turns()));
    }
}

