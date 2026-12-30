package dev.frontier.industry;

import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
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
    private static final String CARGO="freight_container";
    static InteractionHand hand(Player p) {
        if(p==null||p.isSpectator())return null;
        var hand=p.getMainHandItem().isEmpty()?InteractionHand.OFF_HAND:InteractionHand.MAIN_HAND;
        return key(p.getItemInHand(hand)).isEmpty()?null:hand;
    }
    private static String key(ItemStack stack) {
        if(stack.getItem() instanceof MillItem item)return item.key();
        return stack.is(Industry.FREIGHT.get().asItem())?CARGO:"";
    }
    static String held(Player p) {
        var hand=hand(p);
        return hand==null?"":key(p.getItemInHand(hand));
    }
    // Per-player session settings. A different machine, belt or crate never
    // inherits the previous machine's turn or mirror.
    private static String field(String key){return CARGO.equals(key)?KEY:"frontier:mill_pose/"+key;}
    static int turns(Player p){return turns(p,held(p));}
    static int turns(Player p,String key){return p==null?0:p.getPersistentData().getByte(field(key))&3;}
    static boolean mirrored(Player p){return mirrored(p,held(p));}
    static boolean mirrored(Player p,String key) {
        return p!=null && Mill.supports(key) && (p.getPersistentData().getByte(field(key))&4)!=0;
    }
    static void set(Player p,int n){set(p,n,false);}
    static void set(Player p,int n,boolean mirror) {
        String key=held(p);
        if(n<0||n>3||key.isEmpty()||mirror&&!Mill.supports(key))return;
        p.getPersistentData().putByte(field(key),(byte)(n|(mirror?4:0)));
    }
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
        var data=e.getEntity().getPersistentData();
        data.remove(KEY);
        for(String key:Mill.DESIGNS.keySet())data.remove(field(key));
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
    record Orient(String key,int turns,boolean mirrored) implements CustomPacketPayload {
        static final Type<Orient> ID=new Type<>(Industry.id("turn_mill"));
        static final StreamCodec<RegistryFriendlyByteBuf,Orient> CODEC=StreamCodec.of(
            (out,n)->out.writeUtf(n.key,32).writeByte(n.turns<0||n.turns>3?255:n.turns|(n.mirrored?4:0)),
            buf->{
                String key=buf.readUtf(32);
                int bits=buf.readUnsignedByte();
                // Preserve reserved bits as invalid turns. Never mask malformed
                // packets into a valid change of the player's placement settings.
                return new Orient(key,bits&~4,(bits&4)!=0);
            });
        public Type<Orient> type(){return ID;}
    }
    private static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("2").playToServer(BeltDirection.ID,BeltDirection.CODEC,(packet,ctx)->belt(ctx.player(),packet.face(),packet.slope()));
        event.registrar("3").playToServer(Orient.ID,Orient.CODEC,(packet,ctx)->{
            Player player=ctx.player();
            if(player.mayBuild() && !player.isSpectator() && player.containerMenu==player.inventoryMenu
                    && packet.key.equals(held(player)))set(player,packet.turns,packet.mirrored);
        });
    }
}

