package dev.frontier.grid;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Requests name only an already-open server meter and an action, never a
 * world coordinate, cost, team or remote list supplied by the caller. */
final class WirePanel {
    private static final Map<GridMenu, Session> OPEN = new WeakHashMap<>();
    private static final class Session {
        final WireNode node;
        long last = Long.MIN_VALUE;
        Session(WireNode node) { this.node = node; }
    }

    static void track(GridMenu menu, WireNode node) { OPEN.put(menu, new Session(node)); }

    record Action(int menu, int action) implements CustomPacketPayload {
        static final Type<Action> ID = new Type<>(Grid.id("wire_action"));
        static final StreamCodec<RegistryFriendlyByteBuf, Action> CODEC = StreamCodec.of(
            (buf, request) -> { buf.writeVarInt(request.menu); buf.writeByte(request.action); },
            buf -> new Action(buf.readVarInt(), buf.readUnsignedByte()));
        @Override public Type<Action> type() { return ID; }
    }

    record Report(int menu, List<Component> lines) implements CustomPacketPayload {
        static final Type<Report> ID = new Type<>(Grid.id("wire_report"));
        static final StreamCodec<RegistryFriendlyByteBuf, Report> CODEC = StreamCodec.of(
            (buf, report) -> {
                buf.writeVarInt(report.menu);
                buf.writeByte(report.lines.size());
                for (Component line : report.lines) ComponentSerialization.STREAM_CODEC.encode(buf, line);
            }, buf -> {
                int menu = buf.readVarInt(), count = buf.readUnsignedByte();
                if (count > 16) throw new IllegalArgumentException("Invalid wire report");
                List<Component> lines = new ArrayList<>(count);
                while (count-- > 0) lines.add(ComponentSerialization.STREAM_CODEC.decode(buf));
                return new Report(menu, lines);
            });
        @Override public Type<Report> type() { return ID; }
    }

    static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1");
        registrar.playToServer(Action.ID, Action.CODEC, (request, context) -> {
            if (!(context.player() instanceof ServerPlayer player) || player instanceof FakePlayer
                    || player.isSpectator() || !(player.containerMenu instanceof GridMenu menu)
                    || menu.containerId != request.menu || !menu.getCarried().isEmpty()
                    || !menu.stillValid(player) || request.action > TowerNetwork.RETURN) return;
            Session session = OPEN.get(menu);
            var level = player.serverLevel();
            long now = level.getGameTime();
            if (session == null || session.last == now || !TowerNetwork.ready(level, session.node.getBlockPos())
                    || WireNode.nodeAt(level, session.node.getBlockPos()) != session.node) return;
            session.last = now;
            context.reply(new Report(request.menu, Wiring.get(level).network.panel(player, session.node, request.action)));
        });
        registrar.playToClient(Report.ID, Report.CODEC, (report, context) -> WireControls.report(report));
    }
}
