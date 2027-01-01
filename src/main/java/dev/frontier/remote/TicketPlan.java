package dev.frontier.remote;

import java.util.*;

/** Pure, deterministic allocation. A machine never wins just the chunk containing its socket.
 * Many sockets on the same footprint share one turn, and one ticket per physical chunk. */
final class TicketPlan {
    record Demand(UUID team, long socket, List<Long> footprint) {}
    record Result(Set<Long> chunks, Set<Long> waiting) {}

    static Result allocate(List<Demand> requests, Map<UUID,Integer> limits, int capacity) {
        var teams = new TreeMap<UUID,Quota>();
        // Preserve a stable order when the underlying network gets rebuilt in a different order.
        requests.stream().sorted(Comparator.comparingLong(Demand::socket)).forEach(d -> {
            if (!d.footprint.isEmpty()) teams.computeIfAbsent(d.team, id -> new Quota(limits.getOrDefault(id,0)))
                    .groups.add(d.footprint);
        });
        var chunks = new LinkedHashSet<Long>();
        var rounds = new ArrayDeque<>(teams.values());
        while (!rounds.isEmpty()) {
            var q = rounds.removeFirst();
            while (!q.groups.isEmpty()) {
                var group = q.groups.removeFirst();
                if (chunks.containsAll(group)) continue;
                if (q.used.size() + extra(q.used,group) > q.limit
                        || chunks.size() + extra(chunks,group) > capacity) continue;
                q.used.addAll(group);
                chunks.addAll(group);
                if (!q.groups.isEmpty()) rounds.addLast(q);
                break;
            }
        }
        var waiting = new HashSet<Long>();
        for (var d : requests) if (!chunks.containsAll(d.footprint)) waiting.add(d.socket);
        return new Result(chunks,waiting);
    }

    private static int extra(Set<Long> existing, List<Long> group) {
        int count = 0;
        for (long chunk : group) if (!existing.contains(chunk)) count++;
        return count;
    }

    private static final class Quota {
        final int limit;
        final Set<Long> used = new HashSet<>();
        final LinkedHashSet<List<Long>> groups = new LinkedHashSet<>();
        Quota(int limit) { this.limit = limit; }
    }
}
