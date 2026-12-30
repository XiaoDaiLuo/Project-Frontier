package dev.frontier.field;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Stateless world-seed layout. A 192x192 district contains 36 cells with one candidate
 * each. Shuffle a fixed allocation so every district contains starter materials.
 * Limiting a chunk to one centre makes a scanner query independent of chunk generation.
 */
public final class SeamLayout {
    private SeamLayout() {}
    private static final int[] COPRIME = {5, 7, 11, 13, 17, 19, 23, 25, 29, 31};
    private static final long X = 0x9E3779B97F4A7C15L;
    private static final long Z = 0xD1B54A32D192ED03L;

    public record Site(Seam seam, int x, int z, int grade) {
        long distance2(int x0, int z0) {
            long dx = x - (long) x0, dz = z - (long) z0;
            return dx * dx + dz * dz;
        }
    }

    static long mix(long v) {
        v = (v ^ (v >>> 30)) * 0xBF58476D1CE4E5B9L;
        v = (v ^ (v >>> 27)) * 0x94D049BB133111EBL;
        return v ^ (v >>> 31);
    }

    private static int slot(long key, int size) {
        return (int) ((key & Long.MAX_VALUE) % size);
    }

    /** Select exactly one district in a larger square for a scarce resource. */
    private static boolean chosen(int x, int z, long seed, int span) {
        long key = mix(seed + Math.floorDiv(x, span) * X + Math.floorDiv(z, span) * Z);
        return Math.floorMod(x, span) + Math.floorMod(z, span) * span == slot(key, span * span);
    }

    /** Input is a 32x32 cell index, not a chunk or world coordinate. */
    public static Site at(long seed, int cx, int cz) {
        int dx = Math.floorDiv(cx, 6), dz = Math.floorDiv(cz, 6);
        long district = mix(seed + X * dx + Z * dz);
        int index = Math.floorMod(cx, 6) + Math.floorMod(cz, 6) * 6;
        int cell = (index * COPRIME[slot(district, COPRIME.length)] + slot(district >>> 15, 36)) % 36;
        Seam seam = switch (cell) {
            case 0, 1, 2, 3, 4 -> Seam.IRON;
            case 5, 6, 7, 8 -> Seam.COPPER;
            case 9, 10, 11, 12 -> Seam.COAL;
            case 13, 14, 15 -> Seam.REDSTONE;
            case 16, 17 -> Seam.QUARTZ;
            case 18 -> Seam.GOLD;
            case 19 -> Seam.LAPIS;
            case 20, 21 -> Seam.SULFUR;
            case 22, 23 -> Seam.BAUXITE;
            case 24, 25 -> Seam.CRUDE_OIL;
            case 26 -> chosen(dx, dz, seed ^ 0x34D49270L, 2) ? Seam.DIAMOND : null;
            case 27 -> chosen(dx, dz, seed ^ 0x98DBBFE7L, 4) ? Seam.PRISM : null;
            default -> null; // open land between industrial opportunities
        };
        if (seam == null) return null;

        // Stay three blocks inside this chunk. Terrain probing never touches a neighbour.
        long random = mix((seed ^ 0x10AE76BB16EAD4DBL) + X * cx + Z * cz);
        int x = cx * 32 + (int)(random & 16) + 3 + slot(random >>> 8, 10);
        int z = cz * 32 + (int)((random >>> 1) & 16) + 3 + slot(random >>> 23, 10);
        int grade = switch (slot(random >>> 42, 5)) {
            case 0 -> 0;
            case 4 -> 2;
            default -> 1;
        };
        return new Site(seam, x, z, grade);
    }

    /** No Level, RNG, disk access or chunk requests. Bounds independent of client data. */
    public static List<Site> near(long seed, int x, int z, Seam filter) {
        int radius = filter == Seam.PRISM ? 42 : filter == Seam.DIAMOND ? 24 : filter == null ? 4 : 12;
        int cx = x >> 5, cz = z >> 5;
        List<Site> list = new ArrayList<>();
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                Site site = at(seed, cx + dx, cz + dz);
                if (site != null && (filter == null || site.seam() == filter)) list.add(site);
            }
        }
        list.sort(Comparator.comparingLong(s -> s.distance2(x, z)));
        return list;
    }
}
