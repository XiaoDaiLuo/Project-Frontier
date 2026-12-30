package dev.frontier.tech;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.nbt.CompoundTag;

/** Server-only handles refer to a particular registration, even if a position is reused. */
final class Roster {
    record Handle(String key, CompoundTag entry) {}
    record Observation(boolean replaced, boolean remote, Commissioning.Reading reading) {
        static final Observation REPLACED = new Observation(true, false, null);
        static final Observation UNKNOWN = new Observation(false, false, null);
    }
    record Row(Handle handle, Observation observation) {}
    private final ArrayList<Row> rows = new ArrayList<>();
    private final int limit;
    private final CompoundTag entries;

    Roster(CompoundTag entries, int limit, long now, Function<CompoundTag,Observation> observe) {
        this.entries = entries;
        this.limit = limit;
        int used = 0;
        for (String key : entries.getAllKeys().stream().sorted().toList()) {
            var entry = entries.getCompound(key);
            var status = observe.apply(entry);
            if (status.replaced) {
                entries.remove(key);
                continue;
            }
            if (status.reading != null) entry.putLong("Seen", now);
            int n = entry.getInt("Slot");
            if (n <= 0 || n > 16 || (used & 1 << (n - 1)) != 0) entry.remove("Slot");
            else used |= 1 << (n - 1);
            rows.add(new Row(new Handle(key,entry),status));
        }
        // Assign stable numbers to legacy entries only after reserving existing numbers.
        for (Row row : rows) {
            var entry = row.handle.entry;
            if (entry.contains("Slot")) continue;
            int i = Integer.numberOfTrailingZeros(~used);
            entry.putInt("Slot", i + 1);
            used |= 1 << i;
        }
        rows.sort(Comparator.comparingInt(r -> r.handle.entry.getInt("Slot")));
    }

    boolean add(String dimension, long at, long now, Commissioning.Reading local) {
        String id = dimension + "/" + at;
        if (entries.size() >= limit || entries.contains(id)) return false;
        var entry = new CompoundTag();
        entry.putString("Level",dimension);
        entry.putLong("At",at);
        entry.putLong("Seen",now);
        int used = 0;
        for (var key : entries.getAllKeys()) used |= 1 << (entries.getCompound(key).getInt("Slot") - 1);
        entry.putInt("Slot", Integer.numberOfTrailingZeros(~used) + 1);
        entries.put(id,entry);
        rows.add(new Row(new Handle(id,entry),new Observation(false,false,local)));
        rows.sort(Comparator.comparingInt(r -> r.handle.entry.getInt("Slot")));
        return true;
    }

    void detach(String key) {
        entries.remove(key);
        rows.removeIf(row -> row.handle.key.equals(key));
    }

    private UUID token;
    CompoundTag report(String group, boolean manager, long tick) {
        var view = new CompoundTag();
        view.putString("Group",group);
        view.putInt("Size",rows.size());
        view.putInt("Limit",limit);
        view.putLong("Tick",tick);
        token = manager ? UUID.randomUUID() : null;
        if (token != null) view.putUUID("Token",token);
        int watts = 0;
        double total = 0, slowest = Double.MAX_VALUE;
        for (int i = 0; i < rows.size(); ++i) {
            var item = rows.get(i);
            var entry = item.handle.entry;
            var row = new CompoundTag();
            row.putInt("Slot",entry.getInt("Slot"));
            row.putLong("Seen",entry.getLong("Seen"));
            view.put(Integer.toString(i),row);
            var reading = item.observation.reading;
            if (reading == null) continue;
            row.putLong("At",entry.getLong("At"));
            row.putBoolean("Remote",item.observation.remote);
            row.putString("Product",reading.product());
            row.putString("State",reading.state());
            row.putBoolean("Running",reading.running());
            row.putInt("Watts",reading.watts());
            row.putDouble("Rate",reading.batchesPerMinute());
            if (!reading.running()) continue;
            watts += reading.watts();
            total += reading.batchesPerMinute();
            if (reading.batchesPerMinute() < slowest) {
                slowest = reading.batchesPerMinute();
                view.putInt("Slow",row.getInt("Slot"));
            }
        }
        view.putInt("Watts",watts);
        view.putDouble("Rate",total);
        return view;
    }

    boolean remove(CompoundTag live, UUID request, int index) {
        if (token == null || !token.equals(request) || index < 0 || index >= rows.size()) return false;
        token = null;
        var handle = rows.get(index).handle;
        if (entries != live || live.get(handle.key) != handle.entry) return false;
        detach(handle.key);
        return true;
    }
}
