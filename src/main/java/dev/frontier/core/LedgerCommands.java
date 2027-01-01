package dev.frontier.core;

import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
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
                        .executes(ctx -> audit(ctx.getSource()))));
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
        return 1;
    }

    private static int audit(CommandSourceStack source) {
        var data = LedgerData.get(source.getServer());
        source.sendSuccess(() -> Component.translatable("frontier.ledger.audit", data.world().toString(),
                data.checkpoint(), data.interruptions(), data.teams().size(), data.writable() ? "OK" : "IO ERROR"), false);
        for (String key : data.teams()) {
            var entry = data.team(UUID.fromString(key));
            var pages = entry.getCompound("Sections");
            int held = pages.getCompound("vault").getCompound("pending").size();
            UUID now = IndustryLedger.holder(UUID.fromString(key));
            if (key.equals(now.toString()) && held == 0) continue;
            String state = now.toString();
            source.sendSuccess(() -> Component.translatable("frontier.ledger.custody", key,
                    entry.getLong("Generation"), state, held), false);
        }
        return 1;
    }
}
