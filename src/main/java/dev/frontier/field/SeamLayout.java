package dev.frontier.field;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * A survey plot and its public corridor span 24 x 24 pockets (64 blocks each).
 * The four cells touching the centre of a pocket form one working area.
 * Generation and the scanner use this same pure function in any chunk order.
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

    /** Pre-1.2.6 positions, only for verifying real deposits in already loaded chunks. */
    static Site legacyAt(long seed, int cx, int cz) {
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

    private static final Seam[] START = {Seam.IRON, Seam.COPPER, Seam.COAL};
    private static final Seam[] METALS = {Seam.REDSTONE, Seam.QUARTZ, Seam.GOLD, Seam.LAPIS};
    private static final Seam[] REFINERY = {Seam.SULFUR, Seam.BAUXITE, Seam.CRUDE_OIL};
    private static final Seam[] CRYSTALS = {Seam.DIAMOND, Seam.DIAMOND, Seam.DIAMOND, null};
    private static final Seam[] STAR = {Seam.PRISM, Seam.DIAMOND, null, null};
    private static final int SPAN = SiteGrid.STEP / 64;

    private static int squared(int x, int z) { return x * x + z * z; }

    /** Independent seeded offsets for the four rail destinations on each plot. */
    private static int diamond(int along, int across, long bits) {
        return squared(along - 5 - slot(bits, 3), across + 1 - slot(bits >>> 8, 3));
    }

    private static Seam[] pocket(long seed, int px, int pz) {
        int plotX = Math.floorDiv(px + SPAN / 2, SPAN);
        int plotZ = Math.floorDiv(pz + SPAN / 2, SPAN);
        int x = px - plotX * SPAN, z = pz - plotZ * SPAN;
        long key = mix(seed + X * plotX + Z * plotZ);
        // At least one 7,7 destination lies entirely inside the team's 1024² plot.
        // The others may border the public corridor. The four-pocket exclusion never
        // extends into an adjacent plot, even at negative world coordinates.
        int quadrant = (x < 0 ? 1 : 0) | (z < 0 ? 2 : 0);
        int offset = quadrant == (key & 3) ? 0 : (int)(key >>> (2 + 2 * quadrant)) & 3;
        int star = squared(Math.abs(x) - 7 - (offset & 1), Math.abs(z) - 7 - (offset >> 1));
        if (star == 0) return STAR;
        int gem = Math.min(Math.min(diamond(x, z, key >>> 10), diamond(-x, z, key >>> 21)),
                           Math.min(diamond(z, x, key >>> 32), diamond(-z, x, key >>> 43)));
        if (gem == 0) return CRYSTALS;
        // Industry has its own satellite camps, 128-181 blocks from a rare vein.
        if (gem == 4 || star == 8) return REFINERY;
        if (gem < 9 || star < 16) return null;
        // Every second pocket alternates between a starter and a metals cluster.
        // The plot centre is always a starter, including the shared origin.
        if (((x ^ z) & 1) != 0) return null;
        return (x & 1) == 0 ? START : METALS;
    }

    private static Site candidate(long seed, int px, int pz, int corner, Seam[] pool) {
        long key = mix((seed ^ 0x10AE76BB16EAD4DBL) + X * px + Z * pz);
        // A rotation/reflection places each required seam exactly once. The fourth
        // corner may carry an extra supply, without making any material a lottery.
        int index = (corner ^ (int)key) & 3;
        if ((key & 4) != 0) index = ((index & 1) << 1) | (index >> 1);
        Seam seam = pool[index < pool.length ? index : slot(key >>> 8, pool.length)];
        if (seam == null) return null;
        long random = mix(key + X * (corner + 1));
        // 3 blocks of terrain search plus a 2 block drill footprint, all in one chunk.
        int x = px * 64 + ((corner & 1) - 1) * 16 + 5 + slot(random >>> 8, 6);
        int z = pz * 64 + ((corner >> 1) - 1) * 16 + 5 + slot(random >>> 23, 6);
        int grade = switch (slot(random >>> 42, 5)) {
            case 0 -> 0;
            case 4 -> 2;
            default -> 1;
        };
        return new Site(seam, x, z, grade);
    }

    /** Input is a 32x32 cell index, not a chunk or world coordinate. */
    public static Site at(long seed, int cx, int cz) {
        int px = (cx + 1) >> 1, pz = (cz + 1) >> 1;
        Seam[] pool = pocket(seed, px, pz);
        return pool == null ? null : candidate(seed, px, pz, ((cx + 1) & 1) | (((cz + 1) & 1) << 1), pool);
    }

    /** No Level, RNG, disk access or chunk requests. Bounds independent of client data. */
    public static List<Site> near(long seed, int x, int z, Seam filter) {
        int radius = filter == Seam.PRISM ? 25 : filter == Seam.DIAMOND ? 16 : filter == null ? 6 : 10;
        int px = (x + 32) >> 6, pz = (z + 32) >> 6;
        List<Site> list = new ArrayList<>();
        for (int dz = -radius; dz <= radius; dz++) {
            for (int dx = -radius; dx <= radius; dx++) {
                Seam[] pool = pocket(seed, px + dx, pz + dz);
                if (pool == null) continue;
                if (filter != null && pool[0] != filter && pool[1] != filter && pool[2] != filter
                        && (pool.length < 4 || pool[3] != filter)) continue;
                for (int corner = 0; corner < 4; corner++) {
                    Site site = candidate(seed, px + dx, pz + dz, corner, pool);
                    if (site != null && (filter == null || site.seam() == filter)) list.add(site);
                }
            }
        }
        list.sort(Comparator.comparingLong(s -> s.distance2(x, z)));
        return list;
    }
}
