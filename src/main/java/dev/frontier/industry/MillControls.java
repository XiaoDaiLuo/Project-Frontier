package dev.frontier.industry;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.entity.player.Player;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Client can only choose a quarter turn. Position and footprint are always recomputed server-side. */
final class MillControls {
    private static final String KEY="frontier:placement_turn";
    static void init(IEventBus bus) {
        bus.addListener(MillControls::register);
        NeoForge.EVENT_BUS.addListener(MillControls::reset);
    }
    static int turns(Player p){return p==null?0:p.getPersistentData().getByte(KEY)&3;}
    static void set(Player p,int n){p.getPersistentData().putByte(KEY,(byte)(n&3));}
    private static void reset(PlayerEvent.PlayerLoggedInEvent e){set(e.getEntity(),0);}
    record Orient(int turns) implements CustomPacketPayload {
        static final Type<Orient> ID=new Type<>(Industry.id("turn_mill"));
        static final StreamCodec<RegistryFriendlyByteBuf,Orient> CODEC=StreamCodec.of(
            (out,n)->out.writeByte(n.turns()&3),buf->new Orient(buf.readUnsignedByte()&3));
        public Type<Orient> type(){return ID;}
    }
    private static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("2").playToServer(Orient.ID,Orient.CODEC,(packet,ctx)->set(ctx.player(),packet.turns()));
    }
}

