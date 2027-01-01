package dev.frontier.field;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;

/** One bounded, same-chunk probe at the terrain surface. No per-node BlockEntities. */
final class SeamFeature extends Feature<NoneFeatureConfiguration> {
    SeamFeature() { super(NoneFeatureConfiguration.CODEC); }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> c) {
        WorldGenLevel level = c.level();
        if (level.getLevel().dimension() != Level.OVERWORLD) return false;
        SeamLayout.Site site = SeamLayout.at(level.getSeed(), c.origin().getX() >> 5, c.origin().getZ() >> 5);
        if (site == null || (site.x() >> 4) != (c.origin().getX() >> 4) || (site.z() >> 4) != (c.origin().getZ() >> 4)) return false;
        BlockState node = Field.DEPOSITS.get(site.seam()).get().defaultBlockState().setValue(DepositBlock.GRADE, site.grade());
        SeamLanding landing = new SeamLanding();
        var structures = GroundFeature.structures(level);
        for (int dz = -SeamLanding.EDGE; dz <= SeamLanding.EDGE; dz++)
            for (int dx = -SeamLanding.EDGE; dx <= SeamLanding.EDGE; dx++) {
                int x = site.x() + dx, z = site.z() + dz;
                int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
                int floor = Math.max(level.getMinBuildHeight() + 4, y - 32);
                boolean occupied = false;
                for (; y >= floor && y < level.getMaxBuildHeight() - 2; y--) {
                    BlockPos p = new BlockPos(x, y, z);
                    BlockState state = level.getBlockState(p);
                    if (state.isAir() || state.is(BlockTags.LEAVES) || state.is(Blocks.SNOW)) continue;
                    if (state.is(BlockTags.LOGS) || state.is(BlockTags.SLABS)) { occupied = true; continue; }
                    if ((!natural(state) && !volcanicRock(state)) || !state.getFluidState().isEmpty()
                            || GroundFeature.protectedAt(structures, p)) break;
                    if (!supported(level, p.below()) || !supported(level, p.below(2))) break;
                    BlockState above = level.getBlockState(p.above());
                    if (occupied) {
                        landing.set(dx, dz, y, SeamLanding.OCCUPIED);
                        break;
                    }
                    if (!open(above) || !open(level.getBlockState(p.above(2)))) break;
                    int type = !above.getFluidState().isEmpty() ? SeamLanding.SUBMERGED
                        : volcanicRock(state) ? SeamLanding.VOLCANIC : SeamLanding.LAND;
                    landing.set(dx, dz, y, type);
                    break;
                }
            }
        var best = landing.best(shelf(level, site));
        if (best == null) return false;
        BlockPos p = new BlockPos(site.x() + best.x(), best.y(), site.z() + best.z());
        return level.setBlock(p, node, Block.UPDATE_CLIENTS);
    }

    // The four corners read the same pre-decoration height at their shared centre.
    // Never ask the server for another chunk or prime a missing heightmap.
    private static int shelf(WorldGenLevel level, SeamLayout.Site site) {
        if (!(level instanceof WorldGenRegion region)) return GroundProfile.SKIP;
        int x = (site.x() + 32) & ~63, z = (site.z() + 32) & ~63;
        var chunk = region.getChunk(x >> 4, z >> 4);
        if (chunk instanceof ImposterProtoChunk || !chunk.hasPrimedHeightmap(Heightmap.Types.OCEAN_FLOOR_WG))
            return GroundProfile.SKIP;
        return chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, 0, 0);
    }

    static boolean volcanicRock(BlockState state) {
        return state.is(Blocks.BASALT) || state.is(Blocks.SMOOTH_BASALT);
    }

    private static boolean supported(WorldGenLevel level, BlockPos p) {
        BlockState state = level.getBlockState(p);
        return !state.hasBlockEntity() && state.getFluidState().isEmpty()
            && state.isFaceSturdy(level, p, Direction.UP);
    }

    static boolean natural(BlockState state) {
        return !state.hasBlockEntity() && (state.is(BlockTags.DIRT) || state.is(BlockTags.BASE_STONE_OVERWORLD)
            || state.is(BlockTags.SAND) || state.is(BlockTags.TERRACOTTA) || state.is(Blocks.GRAVEL)
            || state.is(Blocks.SNOW_BLOCK) || state.is(Blocks.CLAY) || state.is(Blocks.SANDSTONE)
            || state.is(Blocks.MOSS_BLOCK) || state.is(Blocks.DRIPSTONE_BLOCK) || state.is(Blocks.CALCITE)
            || state.is(Blocks.ICE) || state.is(Blocks.PACKED_ICE) || state.is(Blocks.RED_SANDSTONE));
    }

    private static boolean open(BlockState state) {
        return !state.hasBlockEntity() && (state.isAir() || state.is(Blocks.SNOW) || state.is(BlockTags.LEAVES)
            || state.getFluidState().is(FluidTags.WATER)
            || (state.getFluidState().isEmpty() && state.canBeReplaced()));
    }

    /** Merge predictions with verified legacy nodes nearby. No reads from disk. */
    static List<Reading> survey(ServerLevel level, int x, int z, Seam filter, int limit) {
        List<Reading> readings = new ArrayList<>();
        var found = new HashSet<BlockPos>();
        long seed = level.getSeed();
        for (SeamLayout.Site site : SeamLayout.near(seed, x, z, filter)) {
            if (!level.getWorldBorder().isWithinBounds(new BlockPos(site.x(), 0, site.z()))) continue;
            Reading reading = read(level, site);
            if (reading != null && found.add(reading.pos)) readings.add(reading);
            if (readings.size() == limit + 4) break;
        }
        for (int dz = -8; dz <= 8; dz++) for (int dx = -8; dx <= 8; dx++) {
            var site = SeamLayout.legacyAt(seed, (x >> 5) + dx, (z >> 5) + dz);
            if (site == null || (filter != null && site.seam() != filter)) continue;
            Reading old = read(level, site);
            if (old != null && old.confirmed && found.add(old.pos)
                    && level.getWorldBorder().isWithinBounds(old.pos)) readings.add(old);
        }
        readings.sort(Comparator.comparingLong(r -> {
            long dx = r.pos.getX() - (long)x, dz = r.pos.getZ() - (long)z;
            return dx * dx + dz * dz;
        }));
        return readings.subList(0, Math.min(readings.size(), limit));
    }

    /**
     * Resolve terrain offsets only in an already-loaded chunk. Absence of a chunk gives
     * an estimate, absence of a node in a loaded chunk rejects the site altogether.
     */
    static Reading read(ServerLevel level, SeamLayout.Site site) {
        LevelChunk chunk = level.getChunkSource().getChunkNow(site.x() >> 4, site.z() >> 4);
        if (chunk == null) return new Reading(site, new BlockPos(site.x(), 0, site.z()), false, false);
        DepositBlock expected = Field.DEPOSITS.get(site.seam()).get();
        LevelChunkSection[] sections = chunk.getSections();
        for (int i = sections.length - 1; i >= 0; i--) {
            LevelChunkSection section = sections[i];
            if (section.hasOnlyAir() || !section.maybeHas(s -> s.is(expected))) continue;
            for (int y = 15; y >= 0; --y) {
                for (int z = site.z() - 3; z <= site.z() + 3; ++z) for (int x = site.x() - 3; x <= site.x() + 3; ++x) {
                    BlockState state = section.getBlockState(x & 15, y, z & 15);
                    if (state.is(expected)) {
                        BlockPos p = new BlockPos(x, (chunk.getSectionYFromSectionIndex(i) << 4) + y, z);
                        SeamLayout.Site actual = new SeamLayout.Site(site.seam(), site.x(), site.z(), state.getValue(DepositBlock.GRADE));
                        return new Reading(actual, p, true, !chunk.getFluidState(p.above()).isEmpty());
                    }
                }
            }
        }
        return null;
    }

    record Reading(SeamLayout.Site site, BlockPos pos, boolean confirmed, boolean water) {}
}
