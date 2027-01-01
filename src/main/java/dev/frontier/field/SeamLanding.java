package dev.frontier.field;

/** Rank positions in a seven-block search, with a two-block margin for the drill. */
final class SeamLanding {
    static final int SEARCH = 3, EDGE = SEARCH + 2, WIDTH = EDGE * 2 + 1;
    static final int INVALID = 0, LAND = 1, VOLCANIC = 2, SUBMERGED = 3, OCCUPIED = 4;
    private final int[] heights = new int[WIDTH * WIDTH];
    private final int[] terrain = new int[WIDTH * WIDTH];

    private static int index(int x, int z) { return (z + EDGE) * WIDTH + x + EDGE; }
    void set(int x, int z, int height, int type) {
        int i = index(x, z);
        heights[i] = height;
        terrain[i] = type;
    }

    record Spot(int x, int y, int z) {}

    Spot best(int shelf) {
        int bestScore = Integer.MAX_VALUE;
        Spot best = null;
        for (int z = -SEARCH; z <= SEARCH; z++) for (int x = -SEARCH; x <= SEARCH; x++) {
            int i = index(x, z), kind = terrain[i], y = heights[i];
            if (kind == INVALID || kind == OCCUPIED) continue;
            int score = kind * 100_000 + x * x + z * z;
            if (shelf != GroundProfile.SKIP) score += 120 * Math.min(4, Math.abs(shelf - y));
            int gaps = 0, unsupported = 0;
            for (int row = -2; row <= 2; row++) for (int col = -2; col <= 2; col++) {
                int j = i + row * WIDTH + col;
                int r = Math.max(Math.abs(row), Math.abs(col));
                int d = heights[j] - y;
                if (terrain[j] == INVALID || Math.abs(d) > r) {
                    if (r == 1) unsupported++;
                    gaps++;
                } else {
                    // A neighbouring log can be cleared later. A ravine cannot.
                    if (terrain[j] == OCCUPIED) score += 150 * (3 - r);
                    if (d != 0) score += (d > 0 ? 24 : 12) * (3 - r);
                }
            }
            if (unsupported > 0 || gaps > 5) continue;
            score += gaps * 100;
            if (score < bestScore) {
                bestScore = score;
                best = new Spot(x, y, z);
            }
        }
        return best;
    }
}
