package dev.frontier.remote;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.ChunkScanAccess;

/** A level-32 region ticket also requests a FULL ring. Do not explore terrain through
 * a stale wire entry. Check the nine chunks without loading them or waiting for I/O. */
final class ExistingChunks {
    private final ChunkScanAccess scanner;
    private final Predicate<ChunkPos> loaded;
    private final Map<Long,CompletableFuture<Boolean>> probes = new HashMap<>();
    private final Set<Long> known = new HashSet<>(), absent = new HashSet<>();
    private final Set<Long> skipped = new HashSet<>();
    private int remaining;

    ExistingChunks(ChunkScanAccess scanner, Predicate<ChunkPos> loaded) {
        this.scanner = scanner;
        this.loaded = loaded;
    }

    void restrict(Set<Long> wanted, Set<Long> candidates) {
        skipped.retainAll(candidates);
        probes.entrySet().removeIf(entry -> {
            if (!entry.getValue().isDone()) return false;
            (entry.getValue().getNow(false) ? known : absent).add(entry.getKey());
            return true;
        });
        if (wanted.isEmpty()) {
            known.clear();
            absent.clear();
        } else {
            var keep = new HashSet<Long>();
            for (long id : wanted) {
                var center = new ChunkPos(id);
                for (int x = center.x-1; x <= center.x+1; x++)
                    for (int z = center.z-1; z <= center.z+1; z++) keep.add(ChunkPos.asLong(x,z));
            }
            known.retainAll(keep);
            absent.retainAll(keep);
        }
    }

    void begin() { remaining = 12; }

    /** Once a missing ring was confirmed it must not displace a live lease
     * every few seconds. Only genuine exploration can restore the site. */
    boolean eligible(long key) {
        if (!skipped.contains(key)) return true;
        var c = new ChunkPos(key);
        for (int x = c.x-1; x <= c.x+1; x++)
            for (int z = c.z-1; z <= c.z+1; z++)
                if (!loaded.test(new ChunkPos(x,z))) return false;
        skipped.remove(key);
        return true;
    }

    boolean ready(ChunkPos center) {
        boolean all = true;
        for (int x = center.x-1; x <= center.x+1; x++)
            for (int z = center.z-1; z <= center.z+1; z++)
                if (!full(x,z)) {
                    all = false;
                    if (absent.contains(ChunkPos.asLong(x,z))) skipped.add(center.toLong());
                }
        if (all) skipped.remove(center.toLong());
        return all;
    }

    private boolean full(int x, int z) {
        long id = ChunkPos.asLong(x,z);
        if (known.contains(id)) return true;
        var pos = new ChunkPos(x,z);
        if (loaded.test(pos)) {
            known.add(id);
            return true;
        }
        if (absent.contains(id)) return false;
        var probe = probes.get(id);
        if (probe == null) {
            if (remaining <= 0 || probes.size() >= 48) return false;
            remaining--;
            var fields = new CollectFields(new FieldSelector(StringTag.TYPE,"Status"));
            probe = scanner.scanChunk(pos,fields)
                    .handle((ignored,error) -> error == null && fields.getResult() instanceof CompoundTag tag
                            && tag.getString("Status").equals("minecraft:full"));
            probes.put(id,probe);
        }
        if (!probe.isDone()) return false;
        probes.remove(id);
        boolean full = probe.getNow(false);
        (full ? known : absent).add(id);
        return full;
    }
}
