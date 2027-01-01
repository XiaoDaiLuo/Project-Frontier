package dev.frontier.core;

import dev.frontier.vault.VaultMigration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/**
 * Brings a second account into the one its owner uses now. Progress is copied, so a player who later
 * leaves keeps what they had. Goods, benches and ports move, so nothing exists twice.
 * Pure data and safe to repeat: anything that does not fit stays behind for the next pass.
 */
final class AccountMerge {
    private static final UUID UNKNOWN = new UUID(0, 0);
    private AccountMerge() {}

    private static CompoundTag child(CompoundTag parent, String key) {
        if (!parent.contains(key, Tag.TAG_COMPOUND)) parent.put(key, new CompoundTag());
        return parent.getCompound(key);
    }

    /** True if anything changed. {@code to} must differ from {@code from}. */
    static boolean fold(CompoundTag from, CompoundTag to, UUID keeper) {
        if (from == to || keeper == null || UNKNOWN.equals(keeper)) return false;
        boolean changed = false;
        for (String permit : from.getCompound("Permits").getAllKeys()) {
            if (from.getCompound("Permits").getBoolean(permit) && !to.getCompound("Permits").getBoolean(permit)) {
                to.getCompound("Permits").putBoolean(permit, true);
                changed = true;
            }
        }
        var source = from.getCompound("Sections");
        var target = to.getCompound("Sections");
        if (source.contains("research", Tag.TAG_COMPOUND))
            changed |= research(source.getCompound("research"), child(target, "research"), to.getCompound("Permits"));
        // A permit alone can finish a shared sample row on a paid delivery.
        // Let the research scheduler publish it after its persistence barrier.
        if (changed && target.contains("research", Tag.TAG_COMPOUND))
            target.getCompound("research").putBoolean("reconcile", true);
        if (source.contains("vault", Tag.TAG_COMPOUND) && to.contains("Sections", Tag.TAG_COMPOUND)
                && (!target.contains("vault") || target.contains("vault", Tag.TAG_COMPOUND)))
            changed |= vault(source.getCompound("vault"), child(target, "vault"), keeper, to.getLong("Revision"));
        return changed;
    }

    private static boolean research(CompoundTag from, CompoundTag to, CompoundTag permits) {
        boolean changed = false;
        for (String key : List.copyOf(from.getAllKeys())) {
            if (key.startsWith("spare:") || key.equals("reconcile")) continue;
            if (key.equals("benches") || key.equals("cases")) {
                changed |= rows(from, to, key);
            } else if (key.startsWith("prepaid:")) {
                // Inputs paid ahead are spendable material, unlike permanent research progress.
                // Leave malformed or overflowing balances untouched instead of silently losing them.
                if (!from.contains(key, Tag.TAG_INT) || to.contains(key) && !to.contains(key, Tag.TAG_INT)) continue;
                int moving = from.getInt(key), balance = to.getInt(key);
                if (moving < 0 || balance < 0 || moving > Integer.MAX_VALUE - balance) continue;
                if (moving != 0) to.putInt(key, balance + moving);
                from.remove(key);
                changed = true;
            } else if (key.startsWith("paid:")) {
                if (from.getInt(key) > to.getInt(key)) {
                    to.putInt(key, from.getInt(key));
                    changed = true;
                }
            } else if (key.equals("lot") || key.startsWith("seen:")) {
                if (from.getBoolean(key) && !to.getBoolean(key)) {
                    to.putBoolean(key, true);
                    changed = true;
                }
            } else if (key.equals("pending")) {
                var open = from.getCompound(key);
                for (String code : open.getAllKeys()) if (!to.getCompound(key).contains(code) && !permits.getBoolean(code)) {
                    child(to, key).put(code, open.get(code).copy());
                    changed = true;
                }
            } else if (!to.contains(key)) {
                // The flight seal and the plan board. A second copy grants nothing.
                to.put(key, from.get(key).copy());
                changed = true;
            }
        }
        if (changed) {
            recount(from);
            recount(to);
        }
        return changed;
    }

    /** Finished samples are exactly those lying in the benches and packed in unopened cases. */
    static void recount(CompoundTag research) {
        for (String key : List.copyOf(research.getAllKeys())) if (key.startsWith("spare:")) research.remove(key);
        for (String table : List.of("benches", "cases")) {
            var rows = research.getCompound(table);
            for (String id : rows.getAllKeys()) {
                var row = rows.getCompound(id);
                if (table.equals("cases")) count(research, row.getString("kind"), row.getInt("n"));
                else for (String key : row.getAllKeys())
                    if (key.startsWith("tray")) count(research, key.substring(4), row.getInt(key));
            }
        }
    }

    private static void count(CompoundTag research, String sample, int n) {
        if (n > 0 && !sample.isEmpty()) research.putInt("spare:" + sample, research.getInt("spare:" + sample) + n);
    }

    /** A new captain inherits the rights the old one gave out. */
    static void grants(CompoundTag from, CompoundTag to, long revision) {
        var moving = from.getCompound("grants");
        var before = List.copyOf(moving.getAllKeys());
        if (!rows(from, to, "grants")) return;
        for (String who : before) if (!moving.contains(who))
            to.getCompound("grants").getCompound(who).putLong("revision", revision);
    }

    private static boolean rows(CompoundTag from, CompoundTag to, String key) {
        if (!from.contains(key, Tag.TAG_COMPOUND) || from.getCompound(key).isEmpty()) return false;
        boolean changed = false;
        var source = from.getCompound(key);
        var target = child(to, key);
        for (String row : List.copyOf(source.getAllKeys())) if (!target.contains(row)) {
            target.put(row, source.get(row));
            source.remove(row);
            changed = true;
        }
        return changed;
    }

    private static boolean signed(CompoundTag data, String key) {
        return data.hasUUID(key) && !UNKNOWN.equals(data.getUUID(key));
    }

    /** Index each unresolved receipt once. Never infer a zero hold from a broken page. */
    private static Map<String, Long> receipts(CompoundTag page) {
        if (page.contains("id") && !signed(page, "id")) return null;
        for (String key : List.of("stock", "held", "pending", "keep", "cap"))
            if (page.contains(key) && !page.contains(key, Tag.TAG_COMPOUND)) return null;
        var pending = page.getCompound("pending");
        if (pending.isEmpty()) return Map.of();
        if (pending.size() > 256) return null;
        Map<String, Long> totals = new HashMap<>();
        for (String serial : pending.getAllKeys()) {
            var row = pending.getCompound(serial);
            String item = row.getString("item");
            if (item.isBlank() || !signed(row, "actor") || !row.contains("n", Tag.TAG_INT) || row.getInt("n") <= 0)
                return null;
            totals.merge(item, (long)row.getInt("n"), Long::sum);
        }
        return totals;
    }

    private static boolean balanced(CompoundTag held, Map<String, Long> receipts, String item, int count) {
        if (held.contains(item) && !held.contains(item, Tag.TAG_INT)) return false;
        int n = held.getInt(item);
        return n >= 0 && n <= count && n == receipts.getOrDefault(item, 0L);
    }

    private static boolean stock(CompoundTag from, CompoundTag to) {
        var source = from.getCompound("stock");
        if (source.isEmpty()) return false;
        var sourcePending = receipts(from);
        var targetPending = receipts(to);
        if (sourcePending == null || targetPending == null) return false;
        var sourceHeld = from.getCompound("held");
        var targetHeld = to.getCompound("held");
        var target = to.getCompound("stock");
        if (target == source) return false;
        boolean changed = false;
        for (String item : List.copyOf(source.getAllKeys())) {
            if (item.isBlank() || !source.contains(item, Tag.TAG_INT)) continue;
            if (target.contains(item) && (!target.contains(item, Tag.TAG_INT) || target.getInt(item) <= 0)) continue;
            int stored = source.getInt(item), current = target.getInt(item);
            if (!balanced(sourceHeld, sourcePending, item, stored)
                    || !balanced(targetHeld, targetPending, item, current)) continue;
            // Holds and their serials stay together on the original account. Only the
            // representable portion moves; the next settlement retries any remainder.
            int moved = Math.min(stored - sourceHeld.getInt(item), Integer.MAX_VALUE - current);
            if (moved <= 0) continue;
            target.putInt(item, current + moved);
            if (stored == moved) source.remove(item); else source.putInt(item, stored - moved);
            changed = true;
        }
        if (changed && !to.contains("stock")) to.put("stock", target);
        return changed;
    }

    private static boolean devices(CompoundTag from, CompoundTag to, String table, UUID keeper, long revision) {
        if (to.contains(table) && !to.contains(table, Tag.TAG_COMPOUND)) return false;
        var source = from.getCompound(table);
        boolean changed = false;
        for (String key : List.copyOf(source.getAllKeys())) {
            var row = source.getCompound(key);
            if (!signed(row, "by") || to.getCompound(table).contains(key)) continue;
            if (table.equals("ports")) {
                if (!signed(row, "serial")) continue;
                row.putUUID("by", keeper);
            } else {
                // A study debit follows its actual signer. Vault.authorized rechecks
                // their current membership and rights before spending the new stock.
                if (!row.contains("left", Tag.TAG_INT) || row.getInt("left") <= 0 || row.getInt("left") > 8192)
                    continue;
                for (String transientKey : List.of("checked", "asked", "due", "share")) row.remove(transientKey);
            }
            row.putLong("revision", revision);
            child(to, table).put(key, row);
            source.remove(key);
            changed = true;
        }
        return changed;
    }

    private static boolean former(CompoundTag to, String id) {
        if (to.getCompound("former").contains(id)) return false;
        try {
            UUID prior = UUID.fromString(id);
            if (UNKNOWN.equals(prior) || !prior.toString().equals(id)) return false;
        } catch (IllegalArgumentException malformed) { return false; }
        if (!to.hasUUID("id")) to.putUUID("id", UUID.randomUUID());
        if (to.getUUID("id").toString().equals(id)) return false;
        child(to, "former").putBoolean(id, true);
        return true;
    }

    private static boolean vault(CompoundTag from, CompoundTag to, UUID keeper, long revision) {
        if (from == to) return false;
        boolean fresh = to.isEmpty();
        boolean changed = VaultMigration.migrateTeam(from);
        changed |= VaultMigration.migrateTeam(to);
        // A joining member cannot override the receiving team's settings, or
        // silently reapply an old limit after the captain clears it.
        if (fresh) {
            for (String key : List.of("keep", "cap"))
                if (!from.getCompound(key).isEmpty()) to.put(key, from.getCompound(key).copy());
            for (String key : List.of("limit0", "limit1", "limit2"))
                if (from.contains(key, Tag.TAG_INT) && from.getInt(key) >= 0) to.putInt(key, from.getInt(key));
        }
        changed |= stock(from, to);
        changed |= devices(from, to, "ports", keeper, revision);
        changed |= devices(from, to, "auto", keeper, revision);
        // A wire bought from the old stock can still be refunded. Never turn
        // a disabled or malformed refund reference into an active one.
        if (to.contains("id") && !signed(to, "id")
                || to.contains("former") && !to.contains("former", Tag.TAG_COMPOUND)) return changed;
        if (signed(from, "id")) changed |= former(to, from.getUUID("id").toString());
        var history = from.getCompound("former");
        for (String id : history.getAllKeys())
            if (history.contains(id, Tag.TAG_BYTE) && history.getByte(id) == 1) changed |= former(to, id);
        return changed;
    }
}
