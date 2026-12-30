package dev.frontier.grid;

/** Fixed ten-second window owned only by the currently open client screen.
 * Filled from already synchronized channels, never from a new packet or a BE. */
final class MeterHistory {
    static final int PERIOD = 5, COLUMNS = 40;
    private final int[] rates = new int[COLUMNS];
    private int next, count, peak;
    private long total;

    void sample(int rate) {
        rate = Math.max(0, rate);
        int expired = rates[next];
        rates[next] = rate;
        total += (long)rate - expired;
        next = (next + 1) % COLUMNS;
        if (count < COLUMNS) count++;
        if (rate >= peak) peak = rate;
        else if (expired == peak) {
            peak = 0;
            for (int value : rates) peak = Math.max(peak, value);
        }
    }

    int peak() { return peak; }
    int count() { return count; }
    String average() {
        if (count == 0) return "0";
        long tenths = (10L * total + count / 2) / count;
        return tenths % 10 == 0 ? Long.toString(tenths / 10) : tenths / 10 + "." + tenths % 10;
    }

    /** Displayed bars are right-aligned so the newest is always at the edge. */
    int at(int column) {
        return column < COLUMNS - count || column >= COLUMNS ? -1 : rates[(next + column) % COLUMNS];
    }

    static int columnAt(int x, int y) {
        return x < 130 || x >= 210 || y < 73 || y >= 101 ? -1 : (x - 130) / 2;
    }

    static String seconds(int samples) {
        int whole = samples / 4;
        return switch (samples % 4) {
            case 1 -> whole + ".25";
            case 2 -> whole + ".5";
            case 3 -> whole + ".75";
            default -> Integer.toString(whole);
        };
    }
}
