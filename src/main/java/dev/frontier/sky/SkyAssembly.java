package dev.frontier.sky;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import dev.frontier.grid.ClaimAccess;
import static dev.frontier.sky.SkySite.*;

/**
 * A paid phase owns exactly one prefix of its deterministic blueprint. Never
 * remove another player's replacement, and never repair an unpaid cell.
 */
final class SkyAssembly {
    private static final int ALL_COMPLETE = (1 << 25) - 1;
    private final BlockPos base;
    final List<BlockPos> sections;
    private int mask, active = -1, cursor;
    private int readPhase, readIndex;
    private int damagePhase = -1, damageIndex;
    boolean repair, removing;

    SkyAssembly(BlockPos base) {
        this.base = base.immutable();
        sections = region(base);
    }

    int mask() { return mask; }
    int active() { return active; }
    int cursor() { return cursor; }
    boolean present() { return mask != 0 || active >= 0; }
    boolean built(int phase) { return (mask & (1 << phase)) != 0; }
    int paid(int phase) {
        return phase == active ? cursor : built(phase) ? SkyShape.stage(phase).size() : 0;
    }
    int amount() {
        int result = 0;
        for (int phase = 0; phase < 25; phase++) result += paid(phase);
        return result;
    }
    int requiredTier() {
        if (!built(0)) return 0;
        for (int t = 1; t <= 3; t++) if (completed(t) != 255) return t;
        return 4;
    }
    int completed(int t) {
        return t > 0 && t < 4 ? (mask >>> (1 + 8 * (t - 1))) & 255 : t >= 4 ? 255 : 0;
    }
    void start(int phase) {
        if (active >= 0 || phase < 0 || phase > 24 || built(phase) || removing || repair) return;
        active = phase;
        cursor = 0;
    }
    private static Unit unit(BlockPos base, SkyShape.Cell cell) {
        return new Unit(at(base,cell), Sky.block(cell.key()).defaultBlockState());
    }
    Problem build(ServerLevel w, ServerPlayer p) {
        if (active < 0 || removing || repair) return GOOD;
        var cells = SkyShape.stage(active);
        var work = new ArrayList<Unit>(BATCH);
        for (int n = cursor; n < Math.min(cells.size(),cursor+BATCH); n++) work.add(unit(base,cells.get(n)));
        Problem problem = put(w,p,base,work);
        if (!problem.good()) return problem;
        cursor += work.size();
        if (cursor == cells.size()) {
            mask |= 1 << active;
            active = -1;
            cursor = 0;
        }
        return GOOD;
    }

    /** A full scan at activation / transitions. Otherwise rotate a short watch. */
    Problem inspect(ServerLevel w, boolean full) {
        if (!present()) return GOOD;
        // While disabled, check a known obstruction before rescanning a whole
        // station. A cleared obstruction always triggers the complete check.
        if (damagePhase >= 0) {
            if (damageIndex < paid(damagePhase)) {
                var cell = SkyShape.stage(damagePhase).get(damageIndex);
                var p = at(base,cell);
                if (!matches(w,p,cell)) return issue(w.isEmptyBlock(p) ? BROKEN : OCCUPIED,p);
            }
            damagePhase = -1;
            full = true;
        }
        if (full) resetScan();
        var pos = new BlockPos.MutableBlockPos();
        int left = full ? ALL.size() : 128;
        for (int phases = 0; phases < 25; phases++) {
            var cells = SkyShape.stage(readPhase);
            int stop = paid(readPhase);
            while (readIndex < stop) {
                var cell = cells.get(readIndex);
                pos.setWithOffset(base,cell.x(),cell.y(),cell.z());
                if (!matches(w,pos,cell)) {
                    damagePhase = readPhase;
                    damageIndex = readIndex;
                    return issue(w.isEmptyBlock(pos) ? BROKEN : OCCUPIED,pos);
                }
                ++readIndex;
                if (--left == 0) return GOOD;
            }
            readIndex = 0;
            readPhase = (readPhase + 1) % 25;
        }
        return GOOD;
    }
    private void resetScan() { readPhase=0; readIndex=0; }
    void repair() { if (!removing) { repair = true; resetScan(); } }
    Problem restore(ServerLevel w, ServerPlayer p) {
        if (!repair || removing) return GOOD;
        var work = new ArrayList<Unit>(BATCH);
        var pos = new BlockPos.MutableBlockPos();
        int left = 1024, phase = readPhase, cell = readIndex;
        while (phase < 25 && left > 0 && work.size() < BATCH) {
            int limit = paid(phase);
            var list = SkyShape.stage(phase);
            while (cell < limit && left > 0 && work.size() < BATCH) {
                var c = list.get(cell++);
                pos.setWithOffset(base,c.x(),c.y(),c.z());
                if (!matches(w,pos,c)) {
                    if (!w.isEmptyBlock(pos)) return issue(OCCUPIED,pos);
                    work.add(unit(base,c));
                }
                left--;
            }
            if (cell == limit) { ++phase; cell = 0; }
        }
        var problem = put(w,p,base,work);
        if (problem.good()) {
            readPhase = phase;
            readIndex = cell;
            if (phase == 25) { repair = false; resetScan(); }
        }
        return problem;
    }
    void dismantle() {
        damagePhase = -1;
        removing = true;
        repair = false;
        resetScan();
    }
    Problem remove(ServerLevel w, ServerPlayer p) {
        if (!removing) return GOOD;
        int left = BATCH;
        while (left > 0 && present()) {
            if (active < 0) {
                active = 31-Integer.numberOfLeadingZeros(mask);
                mask &= ~(1 << active);
                cursor = SkyShape.stage(active).size();
            }
            var cells = SkyShape.stage(active);
            while (left > 0 && cursor > 0) {
                var c = cells.get(cursor-1);
                var position = at(base,c);
                if (!ClaimAccess.canEdit(p,position) || !ClaimAccess.sameClaim(w,base,position)) return issue(NO_RIGHTS,position);
                if (matches(w,position,c) && !w.setBlock(position,Blocks.AIR.defaultBlockState(),Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS))
                    return issue(CHANGED,position);
                cursor--;
                left--;
            }
            if (cursor == 0) active = -1;
        }
        if (!present()) removing = false;
        return GOOD;
    }
    void save(CompoundTag n) {
        n.putInt("Built",mask);
        n.putInt("Active",active);
        n.putInt("Cursor",cursor);
        n.putBoolean("Repair",repair);
        n.putBoolean("Removing",removing);
    }
    void load(CompoundTag n) {
        damagePhase = -1;
        mask = n.getInt("Built") & ALL_COMPLETE;
        active = n.contains("Active") ? n.getInt("Active") : -1;
        if (active < 0 || active > 24 || built(active)) active = -1;
        cursor = active < 0 ? 0 : Math.clamp(n.getInt("Cursor"),0,SkyShape.stage(active).size());
        removing = n.getBoolean("Removing") && present();
        repair = !removing && n.getBoolean("Repair");
        resetScan();
    }
}
