package dev.frontier.remote;

import dev.frontier.tech.Commissioning;
import java.util.List;
import net.minecraft.nbt.CompoundTag;

/** Deterministic work for one admitted tick. All fields are references into a
 * single team's saved page. There is deliberately no Level or wall clock here. */
final class Work {
    record Part(String key, int amount, int capacity, boolean retained) {
        Part(String key, int amount, int capacity) { this(key,amount,capacity,false); }
    }
    record Recipe(String key, List<Part> inputs, List<Part> outputs, Part consume, Part produce) {
        int inputLimit(String id) {
            for (Part part : inputs) if (part.key.equals(id))
                return part.retained ? part.amount : part.capacity;
            return 0;
        }
    }
    record Rate(int ticks, int watts, int step, int module, boolean improve, int tier) {}

    final CompoundTag page, data;
    final Stock stock;
    final int capacity, input, output, production;
    private int received, sent;
    String status = "待机";
    // Ephemeral last work step. No read of this view advances a batch.
    private int demand, duration;
    private boolean running;
    String missing;

    Commissioning.Reading reading(String product, String detail) {
        if (duration <= 0 || demand <= 0 || data.getBoolean("paused")
                || page.getBoolean("Paused") || page.contains("Fault")) return null;
        return new Commissioning.Reading(product,detail,demand,running ? 1200.0/duration : 0,running);
    }

    Work(CompoundTag page, int slots, int capacity, int input, int output, int production) {
        this.page = page;
        this.data = page.getCompound("Native");
        stock = new Stock(page.getCompound("Slots"), slots);
        this.capacity = capacity;
        this.input = input;
        this.output = output;
        this.production = production;
    }

    int energy() { return page.getInt("FE"); }
    int progress() { return data.getInt("progress"); }
    boolean storage() { return input > 0 && output > 0; }
    void begin() { received = sent = 0; }

    int receive(int amount, boolean simulate) {
        int n = Math.max(0, Math.min(amount, Math.min(input - received, capacity - energy())));
        if (n > 0 && !simulate) {
            page.putInt("FE", energy() + n);
            received += n;
        }
        return n;
    }

    int extract(int amount, boolean simulate) {
        int n = Math.max(0, Math.min(amount, Math.min(output - sent, energy())));
        if (n > 0 && !simulate) {
            page.putInt("FE", energy() - n);
            sent += n;
        }
        return n;
    }

    void transfer(Work target) {
        int n = target.receive(extract(Integer.MAX_VALUE, true), true);
        if (n > 0) {
            extract(n, false);
            target.receive(n, false);
        }
    }

    private void pay(int cost) {
        if (cost <= 0 || cost > energy()) throw new IllegalStateException("电量不够开工");
        page.putInt("FE", energy() - cost);
    }

    void generate(int fuelTicks) {
        if (capacity - energy() < production) { status = "满电"; return; }
        int left = data.getInt("Burning");
        if (left == 0) {
            if (stock.count(0) == 0 || fuelTicks <= 0) { status = "缺燃料"; return; }
            stock.take(0, 1);
            left = fuelTicks;
            data.putInt("Batch", left);
        }
        data.putInt("Burning", left - 1);
        page.putInt("FE", energy() + production);
        status = "发电中";
    }

    void pump() {
        int delay = page.getInt("Water") - 1;
        if (delay > 0) { page.putInt("Water",delay); return; }
        page.putInt("Water",0);
        if (fill("Tank","minecraft:water",1000,4000,true) != 1000) { status = "出液口堵了"; return; }
        page.putInt("Water",20);
        if (energy() < 240) { status = "缺电"; return; }
        pay(240);
        if (volume("Tank") == 0) page.putInt("Wait",4);
        fill("Tank","minecraft:water",1000,4000,false);
        status = "泵送中";
    }

    void drill(Part ore, int period, boolean turbo, boolean improve) {
        int delay = page.getInt("Pulse") - 1;
        page.putInt("Pulse", delay <= 0 ? 5 : delay);
        if (delay > 0) return;
        // The first work in a pulse can finish a previous batch. Reprice only
        // the unused portion, after proving that the next whole output fits.
        for (int remaining = 5; remaining > 0;) {
            if (stock.room(0,ore.key,ore.capacity) < ore.amount) { status = "出口已满"; return; }
            boolean saving = progress() > 0 ? data.getBoolean("TechBatchImprove") : improve;
            int watts = turbo ? 160 : saving ? 20 : 24;
            int paid = Math.min(remaining, Math.min(period - progress(), energy() / watts));
            if (paid <= 0) { status = "缺电"; return; }
            if (progress() == 0) data.putBoolean("TechBatchImprove", saving);
            pay(paid * watts);
            remaining -= paid;
            status = "采矿中";
            int done = progress() + paid;
            if (done == period) {
                stock.add(0, ore.key, ore.amount, ore.capacity);
                data.remove("TechBatchImprove");
                done = 0;
            }
            data.putInt("progress", done);
        }
    }

    String liquid(String tank) { return page.getCompound(tank).getString("id"); }
    int volume(String tank) { return page.getCompound(tank).getInt("n"); }
    int fill(String tank, String key, int amount, int capacity, boolean simulate) {
        if (key.isEmpty() || amount <= 0 || volume(tank) > 0 && !key.equals(liquid(tank))) return 0;
        int n = Math.min(amount, capacity - volume(tank));
        if (!simulate && n > 0) {
            CompoundTag v = new CompoundTag();
            v.putString("id", key);
            v.putInt("n", volume(tank) + n);
            page.put(tank, v);
        }
        return n;
    }

    void drain(String tank, int amount) {
        int left = volume(tank) - amount;
        if (amount <= 0 || left < 0) throw new IllegalStateException("液体不足");
        if (left == 0) page.remove(tank);
        else page.getCompound(tank).putInt("n", left);
    }

    void lock(String key, Rate rate) {
        data.putString("TechJob",key);
        data.putInt("TechTicks",rate.ticks);
        data.putInt("TechWatts",rate.watts);
        data.putInt("TechStep",rate.step);
        data.putInt("TechModule",rate.module);
        data.putBoolean("TechBatchImprove",rate.improve);
        data.putInt("TechBatchTier",rate.tier);
    }

    boolean supplied(Recipe recipe) {
        for (Part item : recipe.inputs)
            if (!stock.inputs(item.key, item.amount, false)) {
                missing = item.key;
                status = "等待原料";
                return false;
            }
        Part take = recipe.consume;
        if (take != null && (!take.key.equals(liquid("In")) || volume("In") < take.amount)) {
            status = "缺液体"; return false;
        }
        return true;
    }

    void charge(Recipe recipe) {
        for (Part item : recipe.inputs)
            if (!item.retained) stock.inputs(item.key, item.amount, true);
        if (recipe.consume != null) drain("In", recipe.consume.amount);
        data.putBoolean("TechConsumed",true);
        data.putBoolean("TechBatchFixed",true);
    }

    void process(Recipe recipe, Rate next) {
        running = false;
        missing = null;
        demand = duration = 0;
        if (data.getBoolean("paused")) { status = "批数做满或已暂停"; return; }
        boolean quoted = progress() > 0;
        demand = quoted ? data.getInt("TechWatts") : next.watts;
        duration = quoted ? Math.ceilDiv(data.getInt("TechTicks"),data.getInt("TechStep"))
                : Math.ceilDiv(next.ticks,next.step);
        Part give = recipe.produce;
        // Prior versions charged on completion. Such a batch must still pay once,
        // at its first powered step, even when its progress is already nonzero.
        boolean charge = !quoted || !data.getBoolean("TechConsumed");
        if (charge && !supplied(recipe)) return;
        for (int i = 0; i < recipe.outputs.size(); i++) {
            Part part = recipe.outputs.get(i);
            if (stock.room(6+i,part.key,part.capacity) < part.amount) { status = "输出已满"; return; }
        }
        if (give != null && fill("Out",give.key,give.amount,16000,true) < give.amount) {
            status = "输出已满"; return;
        }
        if (energy() < demand) { status = "供电不足"; return; }
        if (progress() == 0) {
            lock(recipe.key, next);
            data.putInt("current", data.getInt("locked"));
        }
        if (charge) charge(recipe);
        pay(demand);
        running = true;
        status = "生产中";
        int done = progress() + data.getInt("TechStep");
        if (done < data.getInt("TechTicks")) {
            data.putInt("progress", done);
            return;
        }
        for (int i = 0; i < recipe.outputs.size(); i++) {
            Part part = recipe.outputs.get(i);
            stock.add(6+i, part.key, part.amount, part.capacity);
        }
        if (give != null) fill("Out", give.key, give.amount, 16000, false);
        data.putInt("progress", 0);
        data.putLong("batches", Math.incrementExact(data.getLong("batches")));
        int limit = data.getInt("TechLimit");
        if (limit > 0) {
            data.putInt("TechLimit", limit - 1);
            if (limit == 1) data.putBoolean("paused", true);
        }
        for (String field : List.of("TechJob","TechTicks","TechWatts","TechStep","TechModule",
                                    "TechBatchImprove","TechBatchTier","TechConsumed","TechBatchFixed","TechHeld"))
            data.remove(field);
    }
}
