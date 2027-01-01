package dev.frontier.remote;

import java.util.*;
import java.util.function.LongConsumer;
import java.util.function.LongPredicate;

/** Nonpersistent leases. Renewal is independent of whether our own ticket
 * currently keeps the target ticking. Releases always precede new allocations. */
final class TicketPool {
    private final LongConsumer add, remove;
    private final Set<Long> held = new HashSet<>();
    private final ArrayDeque<Long> pending = new ArrayDeque<>();

    TicketPool(LongConsumer add, LongConsumer remove) { this.add = add; this.remove = remove; }

    boolean active() { return !held.isEmpty(); }

    void reconcile(Set<Long> wanted, int tick) {
        held.removeIf(id -> {
            if (wanted.contains(id)) {
                if (tick % 40 == 0) add.accept(id);
                return false;
            }
            remove.accept(id);
            return true;
        });
        // Keep queue order across rescans so an absent chunk cannot starve a valid one.
        pending.removeIf(id -> !wanted.contains(id));
        var scheduled = new HashSet<>(pending);
        for (long id : wanted) if (!held.contains(id) && !scheduled.contains(id)) pending.addLast(id);
    }

    void pump(LongPredicate ready) {
        int added = 0;
        for (int i = Math.min(8,pending.size()); i > 0 && added < 2; i--) {
            long id = pending.removeFirst();
            if (ready.test(id)) {
                add.accept(id);
                held.add(id);
                added++;
            } else pending.addLast(id);
        }
    }
}
