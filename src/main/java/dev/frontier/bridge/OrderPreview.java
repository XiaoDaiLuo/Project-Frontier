package dev.frontier.bridge;

import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;
import java.util.function.Consumer;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** The request contains only a screen nonce. No item, team, quantity or payment action. */
@EventBusSubscriber(modid = "frontier")
public final class OrderPreview {
    private OrderPreview() {}
    private static final WeakHashMap<ServerPlayer,Long> LAST = new WeakHashMap<>();
    static Consumer<Report> receive;

    record Request(int nonce) implements CustomPacketPayload {
        static final Type<Request> ID = new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","old_orders_query"));
        static final StreamCodec<RegistryFriendlyByteBuf,Request> CODEC = StreamCodec.of(
                (out,r) -> out.writeInt(r.nonce), in -> new Request(in.readInt()));
        public Type<Request> type() { return ID; }
    }
    record Report(int nonce, List<OldOrders.Row> rows) implements CustomPacketPayload {
        static final Type<Report> ID = new Type<>(ResourceLocation.fromNamespaceAndPath("frontier","old_orders_view"));
        static final StreamCodec<RegistryFriendlyByteBuf,Report> CODEC = StreamCodec.of((out,r) -> {
            out.writeInt(r.nonce);
            for (var row : r.rows) {
                out.writeEnum(row.status());
                out.writeVarInt(row.received());
                out.writeVarInt(row.personal());
                out.writeVarInt(row.shared());
                out.writeVarInt(row.inBag());
            }
        }, in -> {
            int nonce = in.readInt();
            var rows = new ArrayList<OldOrders.Row>();
            for (int i=0; i<OldOrders.LINES.size(); i++)
                rows.add(new OldOrders.Row(in.readEnum(OldOrders.Status.class),in.readVarInt(),in.readVarInt(),
                        in.readVarInt(),in.readVarInt()));
            return new Report(nonce,List.copyOf(rows));
        });
        public Type<Report> type() { return ID; }
    }

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1");
        registrar.playToServer(Request.ID,Request.CODEC,(query,ctx) -> {
            if (!(ctx.player() instanceof ServerPlayer player)) return;
            long now = player.serverLevel().getGameTime();
            Long last = LAST.get(player);
            if (last != null && now >= last && now-last < 5) return;
            LAST.put(player,now);
            PacketDistributor.sendToPlayer(player,new Report(query.nonce(),OldOrders.read(player)));
        });
        registrar.playToClient(Report.ID,Report.CODEC,(report,ctx) -> {
            if (receive != null) receive.accept(report);
        });
    }
}
