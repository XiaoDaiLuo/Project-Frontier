package dev.frontier.field;

import java.util.Arrays;

/** Heights of a chunk and a four-block read-only margin, before decoration. */
final class GroundProfile {
    static final int MARGIN = 4, WIDTH = 16 + MARGIN * 2, SKIP = Integer.MIN_VALUE;
    private final int[] heights = new int[WIDTH * WIDTH];

    GroundProfile() { Arrays.fill(heights, SKIP); }

    private static int index(int x, int z) {
        return (z + MARGIN) * WIDTH + x + MARGIN;
    }

    void set(int x, int z, int height) { heights[index(x, z)] = height; }
    int get(int x, int z) { return heights[index(x, z)]; }

    /**
     * Only mend a one-block interruption in a broad, dry shelf. Require a 9x9
     * majority and at most three blocks of relief. Adjacent windows contain 90
     * distinct samples, so two different levels cannot both have 46 votes.
     */
    int adjustment(int x, int z) {
        int center = index(x, z), y = heights[center];
        if (y == SKIP) return 0;
        int low = y, high = y, up = 0, down = 0;
        for (int row = -MARGIN; row <= MARGIN; row++) {
            int base = center + row * WIDTH;
            for (int col = -MARGIN; col <= MARGIN; col++) {
                int h = heights[base + col];
                if (h == SKIP) return 0;
                low = Math.min(low, h);
                high = Math.max(high, h);
                if (high - low > 3) return 0;
                if (h == y + 1) up++;
                if (h == y - 1) down++;
            }
        }
        int step = up >= 46 ? 1 : down >= 46 ? -1 : 0;
        if (step == 0) return 0;
        for (int row = -1; row <= 1; row++) for (int col = -1; col <= 1; col++) {
            if (Math.abs(heights[center + row * WIDTH + col] - (y + step)) > 1) return 0;
        }
        return step;
    }
}
