package dev.frontier.core;

import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.RegisterCommandsEvent;

/** Deliberately no commands to grant permits, clone pages, reset receipts or mint missing stock. */
final class LedgerCommands {
    private LedgerCommands() {}

    static void register(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("frontierledger")
                .executes(ctx -> list(ctx.getSource().getPlayerOrException()))
                .then(Commands.literal("audit").requires(source -> source.hasPermission(2))
                        .executes(ctx -> audit(ctx.getSource())))
                .then(Commands.literal("move").then(Commands.argument("from", UuidArgument.uuid())
                        .then(Commands.argument("to", UuidArgument.uuid()).then(Commands.literal("confirm")
                                .executes(ctx -> move(ctx.getSource().getPlayerOrException(),
                                        UuidArgument.getUuid(ctx, "from"), UuidArgument.getUuid(ctx, "to"))))))));
    }

    private static int list(ServerPlayer player) {
        UUID to = IndustryLedger.team(player);
        if (to == null) {
            player.sendSystemMessage(Component.translatable("frontier.ledger.unavailable"));
            return 0;
        }
        var data = LedgerData.get(player.serverLevel().getServer());
        var entry = data.team(to);
        player.sendSystemMessage(Component.translatable("frontier.ledger.team", to.toString(),
                entry.getLong("Generation"), entry.getLong("Revision"), entry.getCompound("Permits").size()));
        if (!IndustryLedger.manager(player, to)) return 1;
        for (String key : data.teams()) {
            if (!data.sourceFor(player.getUUID(), UUID.fromString(key), to)) continue;
            var cmd = "/frontierledger move " + key + " " + to + " confirm";
            player.sendSystemMessage(Component.translatable("frontier.ledger.offer", key)
                    .withStyle(style -> style.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, cmd))));
        }
        return 1;
    }

    private static int move(ServerPlayer player, UUID from, UUID to) {
        boolean ok = IndustryLedger.transfer(player, from, to);
        player.sendSystemMessage(Component.translatable(ok ? "frontier.ledger.moved" : "frontier.ledger.blocked"));
        return ok ? 1 : 0;
    }

    private static int audit(CommandSourceStack source) {
        var data = LedgerData.get(source.getServer());
        source.sendSuccess(() -> Component.translatable("frontier.ledger.audit", data.world().toString(),
                data.checkpoint(), data.interruptions(), data.teams().size(), data.writable() ? "OK" : "IO ERROR"), false);
        for (String key : data.teams()) {
            var entry = data.team(UUID.fromString(key));
            var pages = entry.getCompound("Sections");
            int held = pages.getCompound("vault").getCompound("pending").size();
            if (!entry.hasUUID("Closed") && held == 0) continue;
            String state = entry.hasUUID("Successor") ? entry.getUUID("Successor").toString()
                    : entry.hasUUID("Closed") ? entry.getUUID("Closed").toString() : "—";
            source.sendSuccess(() -> Component.translatable("frontier.ledger.custody", key,
                    entry.getLong("Generation"), state, held), false);
        }
        return 1;
    }
}
