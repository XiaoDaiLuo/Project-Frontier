package dev.frontier.core;

import java.util.List;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/** Unknown pages and unresolved physical bindings remain in custody until their owner clears them. */
final class TransferRules {
    private TransferRules() {}

    private static boolean populated(CompoundTag page, String key) {
        return page.contains(key) && (!page.contains(key, Tag.TAG_COMPOUND) || !page.getCompound(key).isEmpty());
    }

    static boolean empty(CompoundTag entry) {
        if (!entry.getCompound("Permits").isEmpty()) return false;
        var sections = entry.getCompound("Sections");
        var research = sections.getCompound("research");
        for (String key : research.getAllKeys()) {
            if (!key.equals("lot") && !key.equals("benches")) return false;
        }
        var vault = sections.getCompound("vault");
        return !populated(vault, "stock") && !populated(vault, "grants") && !vault.contains("next");
    }

    static boolean detached(CompoundTag entry, CompoundTag global, UUID id) {
        var sections = entry.getCompound("Sections");
        for (String name : sections.getAllKeys()) {
            if (!sections.contains(name, Tag.TAG_COMPOUND)) return false;
            var page = sections.getCompound(name);
            switch (name) {
                case "research" -> { if (populated(page, "benches")) return false; }
                case "vault" -> {
                    for (String key : List.of("ports", "auto", "pending", "held")) if (populated(page, key)) return false;
                }
                case "remote" -> {
                    if (populated(page, "Units") || !List.of("Units", "Clock").containsAll(page.getAllKeys())) return false;
                }
                case "haul" -> {
                    for (String key : page.getAllKeys()) if (populated(page, key)) return false;
                }
                default -> { if (!page.isEmpty()) return false; }
            }
        }
        var wiring = global.getCompound("wiring");
        var lines = wiring.getCompound("Lines");
        for (String group : List.of("Active", "Pending")) {
            var rows = lines.getCompound(group);
            for (String key : rows.getAllKeys()) {
                var row = rows.getCompound(key);
                if (row.getInt("Source") == 2 && row.hasUUID("Owner") && id.equals(row.getUUID("Owner"))) return false;
            }
        }
        var grid = wiring.getCompound("Network");
        for (String group : List.of("Nodes", "Isolated")) {
            var rows = grid.getCompound(group);
            for (String key : rows.getAllKeys()) {
                var row = rows.getCompound(key);
                if (row.hasUUID("Team") && id.equals(row.getUUID("Team"))) return false;
            }
        }
        return true;
    }
}
