package dev.frontier.tech;

import dev.frontier.industry.Catalog;
import dev.frontier.tech.Technology.Rates;
import java.util.Locale;
import net.minecraft.world.inventory.ContainerData;

/** The current batch is quoted by the server. Fields 16 and 17 describe the NEXT batch. */
public record BatchReading(Rates rate, int progress) {
    public static final int QUOTE = 25, MODULE = 26, NEXT_REASON = 27, CLAIMED = 28, NEXT_LIMIT = 29;

    // Sent after the rate fields so a recipe switch cannot briefly reuse the previous quote.
    public static int quoteKey(int index, int module) {
        return index < 0 ? 0 : (index + 1) * 4 + module;
    }

    public static BatchReading read(Catalog.Process job, ContainerData data) {
        boolean active = data.getCount() > MODULE && data.get(24) == 1;
        int module = data.get(active ? MODULE : 14);
        if (module < 0 || module > 2) module = 0;
        int watts = Math.max(0, data.get(6));
        int step = module == 1 ? 2 : 1;
        if (job == null) return new BatchReading(new Rates(0, watts, step), 0);
        int selected = active || data.get(0) < 0 ? data.get(1) : data.get(0);
        var list = Catalog.list(job.machine);
        boolean matches = selected >= 0 && selected < list.size() && list.get(selected) == job
                && (data.getCount() > QUOTE ? data.get(QUOTE) == quoteKey(selected, module) : selected == data.get(1));
        int target = data.getCount() > 15 ? data.get(15) : job.ticks;
        if (!matches || target <= 0 || watts == 0) {
            // StockReadout can preview the ark while no process has matched the inventory yet.
            int installed = Math.clamp(data.get(14), 0, 2);
            return new BatchReading(Technology.rates(job, installed, false, 0), 0);
        }
        int done = data.get(1) == selected ? Math.clamp(data.get(3), 0, target) : 0;
        return new BatchReading(new Rates(target, watts, step), done);
    }

    public int percent() { return rate.ticks() <= 0 ? 0 : (int)(100L * progress / rate.ticks()); }
    public double unitsPerMinute(int units) {
        return rate.duration() <= 0 ? 0 : units * 1200.0 / rate.duration();
    }
    public long cost() { return (long) rate.watts() * rate.duration(); }
    public long remaining() {
        return (long) rate.watts() * Math.ceilDiv(Math.max(0, rate.ticks() - progress), rate.step());
    }
    public static String seconds(int duration) {
        return String.format(Locale.ROOT, duration % 2 == 0 ? "%.1f" : "%.2f", duration / 20.0);
    }
}
