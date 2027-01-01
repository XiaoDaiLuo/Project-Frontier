package dev.frontier.field;

import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/** 64×64-chunk suggested work areas, separated by a 32-chunk public corridor.
 * The origin is reserved for shared spawn. This never creates a protection claim. */
public final class SiteGrid {
    private SiteGrid() {}
    static final int STEP = 1536, HALF = 512, RINGS = 32;
    static int district(int coordinate) {
        return STEP * Math.floorDiv(coordinate + STEP / 2, STEP);
    }
    public record Plot(int x, int z) {
        public boolean contains(int px, int pz) {
            return Math.abs((long)px * 2 + 1 - 2L * x) < HALF * 2
                && Math.abs((long)pz * 2 + 1 - 2L * z) < HALF * 2;
        }
    }

    /** Return the affected planning cell for a claimed chunk, or null in a corridor. */
    public static Plot covers(int originX, int originZ, int chunkX, int chunkZ) {
        int x = chunkX * 16, z = chunkZ * 16;
        Plot nearest = new Plot(originX + STEP * Math.floorDiv(x - originX + STEP/2, STEP),
            originZ + STEP * Math.floorDiv(z - originZ + STEP/2, STEP));
        return nearest.contains(x, z) ? nearest : null;
    }

    /** Seeded spiral. Exhaust every position on a ring once before moving further out. */
    public static Plot first(long seed, UUID owner, int originX, int originZ,
                             Set<Plot> occupied, Predicate<Plot> allowed) {
        long key = SeamLayout.mix(seed ^ owner.getMostSignificantBits() ^ Long.rotateLeft(owner.getLeastSignificantBits(), 23));
        int step = (key & 1) == 0 ? 1 : -1;
        for (int r = 1; r <= RINGS; ++r) {
            int start = Math.floorMod(SeamLayout.mix(key + r), 8 * r);
            for (int n = 0; n < 8 * r; ++n) {
                int index = Math.floorMod(start + step * n, 8 * r);
                int offset = index % (2 * r) - r;
                int dx, dz;
                switch (index / (2 * r)) {
                    case 0 -> { dx = offset; dz = -r; }
                    case 1 -> { dx = r; dz = offset; }
                    case 2 -> { dx = -offset; dz = r; }
                    default -> { dx = -r; dz = -offset; }
                }
                Plot candidate = new Plot(originX + dx * STEP, originZ + dz * STEP);
                if (!occupied.contains(candidate) && allowed.test(candidate)) return candidate;
            }
        }
        return null;
    }
}
