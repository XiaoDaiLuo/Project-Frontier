package dev.frontier.remote;

import net.minecraft.nbt.CompoundTag;

/** A sparse view of the actual team page. Slot keys are full-width, including 647.
 * No ItemStack or external capability ever escapes or lives in the account. */
final class Stock {
    private final CompoundTag slots;
    final int size;
    private int first;

    Stock(CompoundTag slots, int size) {
        this.slots = slots;
        this.size = size;
        this.first = size;
        for (var key : slots.getAllKeys()) first = Math.min(first,Integer.parseInt(key));
    }

    private String slot(int n) {
        if (n < 0 || n >= size) throw new IllegalArgumentException("槽位超出范围 " + n);
        return Integer.toString(n);
    }

    boolean empty() { return slots.isEmpty(); }
    int first() { return first; }
    String key(int i) { return slots.get(slot(i)) instanceof CompoundTag s ? s.getString("id") : ""; }
    int count(int i) { return slots.get(slot(i)) instanceof CompoundTag s ? s.getInt("n") : 0; }
    int total() {
        int sum = 0;
        for (String slot : slots.getAllKeys()) sum = Math.addExact(sum, slots.getCompound(slot).getInt("n"));
        return sum;
    }

    int room(int i, String id, int cap) {
        if (id.isEmpty() || cap < 1) return 0;
        if (!(slots.get(slot(i)) instanceof CompoundTag s)) return cap;
        return id.equals(s.getString("id")) ? Math.max(0, cap - s.getInt("n")) : 0;
    }

    void add(int i, String id, int n, int cap) {
        if (n <= 0 || room(i,id,cap) < n) throw new IllegalStateException("没有空槽位 " + i);
        var s = new CompoundTag();
        s.putString("id", id);
        s.putInt("n", count(i) + n);
        slots.put(slot(i), s);
        first = Math.min(i,first);
    }

    void take(int i, int n) {
        int left = count(i) - n;
        if (n <= 0 || left < 0) throw new IllegalStateException("数量不够 " + i);
        if (left == 0) {
            slots.remove(slot(i));
            if (empty()) first = size;
            else if (first == i) while (first < size && count(first) == 0) first++;
        } else slots.getCompound(slot(i)).putInt("n", left);
    }

    // Native automation fills matching stacks first. A mill may not fill a second
    // feed slot of the same kind merely because the first one is full.
    int insert(String id, int quantity, int cap, boolean mill, boolean simulate) {
        int end = mill ? 6 : size, left = quantity;
        boolean found = false;
        for (int pass = 0; pass < 2 && left > 0; pass++) {
            if (pass == 0 && empty()) continue;
            if (pass == 1 && mill && found) break;
            for (int i = pass == 0 ? first : 0; i < end && left > 0; i++) {
                if (pass == 0 ? !id.equals(key(i)) : count(i) != 0) continue;
                found = true;
                int n = Math.min(left, room(i, id, cap));
                if (n > 0 && !simulate) add(i, id, n, cap);
                left -= n;
                // A brand-new feed owns one slot. In particular, a packet of
                // six saplings must not put one retained seed in each slot.
                if (mill && pass == 1) break;
            }
        }
        return quantity - left;
    }

    boolean inputs(String id, int n, boolean commit) {
        int left = n;
        for (int i = 0; i < 6 && left > 0; i++) {
            if (!id.equals(key(i))) continue;
            int used = Math.min(count(i), left);
            if (commit) take(i, used);
            left -= used;
        }
        if (left != 0 && commit) throw new IllegalStateException("原料被占用");
        return left == 0;
    }
}
