package dev.frontier.sky;

import dev.frontier.core.IndustryLedger;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

/** Server-wide seats live in SavedData. Looking one up never loads the home project. */
final class ReceiverLedger extends SavedData {
    private static final Factory<ReceiverLedger> FACTORY = new Factory<>(ReceiverLedger::new, ReceiverLedger::read, null);
    private final Map<UUID, Seat[]> projects = new HashMap<>();
    private record Retirement(UUID founder, UUID flight) {}
    private final Map<UUID, Retirement> retired = new HashMap<>();

    static ReceiverLedger get(ServerLevel world) {
        return world.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY, "frontier_sky_receivers");
    }

    static boolean valid(int index) { return index >= 0 && index < 8; }

    @Nullable Seat find(UUID project, int index) {
        Seat[] entries = projects.get(project);
        return entries == null || !valid(index) ? null : entries[index];
    }

    /** Only the confirmed handover of a personal or dissolved-team station may
     * rebind its eight seats. Positions, keys and already used power are preserved.
     * Deployed receivers check land ownership on site, without loading chunks. */
    boolean handover(UUID project, UUID oldTeam, UUID newTeam) {
        Seat[] entries = projects.get(project);
        if (entries == null) return true;
        for (Seat s : entries) if (s != null && (s.busy || !IndustryLedger.same(s.team,oldTeam))) return false;
        for (Seat s : entries) if (s != null) s.team = newTeam;
        setDirty();
        return true;
    }

    /** After paid demolition there is no longer a console. Keep only the two
     * links needed to recover the independent receiver seats, never a chunk. */
    void retire(UUID project, UUID founder, UUID flight) {
        if (!projects.containsKey(project)) return;
        retired.put(project,new Retirement(founder,flight));
        setDirty();
    }

    int recover(UUID founder, UUID flight, UUID destination, java.util.function.Consumer<Seat> installed) {
        int seats=0;
        for (var row:retired.entrySet()) {
            Retirement record=row.getValue();
            if (!record.founder().equals(founder) || !record.flight().equals(flight)) continue;
            Seat[] group=projects.get(row.getKey());
            if (group==null) continue;
            UUID previous=null;
            for (var seat:group) if (seat!=null) { previous=seat.team; break; }
            if (previous==null) continue;
            if (!IndustryLedger.same(previous,destination)) {
                if (!previous.equals(founder) && !SkySite.dissolved(previous)) continue;
                if (!handover(row.getKey(),previous,destination)) continue;
            }
            for (var seat:group) if (seat!=null && IndustryLedger.same(seat.team,destination)) {
                seats++;
                if (seat.installed()) installed.accept(seat);
            }
        }
        return seats;
    }

    @Nullable Seat issue(UUID project, UUID team, int index, boolean replace) {
        if (team == null || project == null || !valid(index)) return null;
        Seat[] entries = projects.get(project);
        if (entries == null) {
            if (replace) return null;
            entries = new Seat[8];
            projects.put(project, entries);
        }
        for (Seat entry : entries) if (entry != null && !IndustryLedger.same(entry.team,team)) return null;
        Seat old = entries[index];
        if (replace) {
            if (old == null || old.busy || old.installed()) return null;
            old.rotate();
        } else {
            if (old != null) return null;
            entries[index] = new Seat(project, team, index, UUID.randomUUID());
        }
        setDirty();
        return entries[index];
    }

    /** The grant, the physical machine and the reclaimed item all use
     * distinct credentials. The per-tick allowance follows the seat on a move. */
    final class Seat {
        final UUID project;
        private UUID team;
        UUID owner() { return team; }
        @Nullable ResourceLocation dimension() { return dimension; }
        BlockPos socket() { return BlockPos.of(position); }
        final int index;
        private UUID key;
        @Nullable private ResourceLocation dimension;
        private long position;
        private long tick = Long.MIN_VALUE;
        private int sent;
        boolean busy;

        Seat(UUID project, UUID team, int index, UUID key) {
            this.project = project;
            this.team = team;
            this.index = index;
            this.key = key;
        }

        UUID key() { return key; }
        boolean installed() { return dimension != null; }

        boolean matches(ServerLevel world, BlockPos pos, UUID proof) {
            return !busy && key.equals(proof) && world.dimension().location().equals(dimension)
                && position == pos.asLong();
        }

        private void rotate() {
            key = UUID.randomUUID();
            setDirty();
        }

        void attach(ServerLevel world, BlockPos core) {
            dimension = world.dimension().location();
            position = core.asLong();
            rotate();
        }

        void detach() {
            dimension = null;
            position = 0L;
            rotate();
        }

        int draw(ServerLevel world, int requested, boolean simulate) {
            if (!installed() || busy || requested <= 0) return 0;
            long now = world.getServer().overworld().getGameTime();
            int used = tick == now ? sent : 0;
            int amount = Math.min(SkyReceiver.OUTPUT - used, requested);
            if (!simulate && amount > 0) {
                tick = now;
                sent = used + amount;
                setDirty();
            }
            return amount;
        }

        void refund(int amount) {
            if (amount > 0) sent = Math.max(0, sent - amount);
        }

        CompoundTag encode() {
            CompoundTag out = new CompoundTag();
            out.putUUID("Project", project);
            out.putUUID("Owner", team);
            out.putInt("Index", index);
            out.putUUID("Key", key);
            if (dimension != null) {
                out.putString("Dimension", dimension.toString());
                out.putLong("Position", position);
            }
            if (sent > 0) {
                out.putLong("Tick", tick);
                out.putInt("Sent", sent);
            }
            return out;
        }
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag rows = new ListTag();
        for (Seat[] entries : projects.values()) {
            for (Seat entry : entries) if (entry != null) rows.add(entry.encode());
        }
        tag.put("Seats", rows);
        ListTag history=new ListTag();
        retired.forEach((project,record)->{
            CompoundTag n=new CompoundTag();
            n.putUUID("Project",project);
            n.putUUID("Founder",record.founder());
            n.putUUID("Flight",record.flight());
            history.add(n);
        });
        tag.put("Retired",history);
        return tag;
    }

    private static ReceiverLedger read(CompoundTag tag, HolderLookup.Provider registries) {
        var ledger = new ReceiverLedger();
        for (var raw : tag.getList("Seats", Tag.TAG_COMPOUND)) {
            CompoundTag row = (CompoundTag)raw;
            if (!row.hasUUID("Project") || !row.hasUUID("Owner") || !row.hasUUID("Key")
                    || !row.contains("Index", Tag.TAG_INT)) continue;
            int index = row.getInt("Index");
            if (!valid(index)) continue;
            UUID project = row.getUUID("Project");
            Seat[] group = ledger.projects.computeIfAbsent(project, ignored -> new Seat[8]);
            if (group[index] != null) continue;
            var entry = ledger.new Seat(project, row.getUUID("Owner"), index, row.getUUID("Key"));
            if (row.contains("Dimension")) {
                entry.dimension = ResourceLocation.tryParse(row.getString("Dimension"));
                if (entry.dimension == null || !row.contains("Position", Tag.TAG_LONG)) continue;
                entry.position = row.getLong("Position");
            }
            entry.tick = row.getLong("Tick");
            entry.sent = Math.clamp(row.getInt("Sent"), 0, SkyReceiver.OUTPUT);
            group[index] = entry;
        }
        for (var raw:tag.getList("Retired",Tag.TAG_COMPOUND)) {
            CompoundTag n=(CompoundTag)raw;
            if (n.hasUUID("Project")&&n.hasUUID("Founder")&&n.hasUUID("Flight")&&ledger.projects.containsKey(n.getUUID("Project")))
                ledger.retired.put(n.getUUID("Project"),new Retirement(n.getUUID("Founder"),n.getUUID("Flight")));
        }
        return ledger;
    }
}
