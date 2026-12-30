package dev.frontier.field;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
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
        BlockPos submerged = null;
        BlockPos lavaRock = null;
        for (int r = 0; r <= 3; r++) {
            for (int dz = -r; dz <= r; dz++) for (int dx = -r; dx <= r; dx++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                int x = site.x() + dx, z = site.z() + dz;
                int y = level.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) - 1;
                int floor = Math.max(level.getMinBuildHeight() + 4, y - 32);
                for (; y >= floor && y < level.getMaxBuildHeight() - 2; y--) {
                    BlockPos p = new BlockPos(x, y, z);
                    BlockState state = level.getBlockState(p);
                    if (state.isAir() || state.is(BlockTags.LEAVES) || state.is(Blocks.SNOW) || !state.getFluidState().isEmpty()) continue;
                    // Structures, logs and protected terrain must not be replaced.
                    // A volcanic plain can be wider than the entire seven-block search.
                    // Keep ordinary deposits stable. Only use the alternate substrate if
                    // the original search fails to find an open, dry cell.
                    if (volcanicRock(state)) {
                        if (lavaRock == null && !state.hasBlockEntity() &&
                            dryOpening(level.getBlockState(p.above())) &&
                            dryOpening(level.getBlockState(p.above(2)))) {
                            lavaRock = p;
                        }
                        break;
                    }
                    if (!natural(state)) break;
                    // Powder snow does not contribute to OCEAN_FLOOR. Surface the vein
                    // at its upper edge so an alpine district is not left without ore.
                    int rise = 0;
                    while (rise < 12 && p.getY() < level.getMaxBuildHeight() - 3 && level.getBlockState(p.above()).is(Blocks.POWDER_SNOW)) {
                        p = p.above();
                        rise++;
                    }
                    if (!open(level.getBlockState(p.above())) || !open(level.getBlockState(p.above(2)))) break;
                    if (!level.getFluidState(p.above()).isEmpty()) {
                        if (submerged == null) submerged = p;
                        break; // A nearby bank is better than the seabed.
                    }
                    return level.setBlock(p, node, Block.UPDATE_CLIENTS);
                }
            }
        }
        BlockPos last = lavaRock != null ? lavaRock : submerged;
        return last != null && level.setBlock(last, node, Block.UPDATE_CLIENTS);
    }

    static boolean volcanicRock(BlockState state) {
        return state.is(Blocks.BASALT) || state.is(Blocks.SMOOTH_BASALT);
    }

    private static boolean dryOpening(BlockState state) {
        return state.getFluidState().isEmpty() && open(state);
    }

    private static boolean natural(BlockState state) {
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
