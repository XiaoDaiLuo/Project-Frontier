package dev.frontier.field;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseBasedChunkGenerator;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.feature.FeaturePlaceContext;
import net.minecraft.world.level.levelgen.feature.configurations.NoneFeatureConfiguration;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/** RAW_GENERATION runs after carving, before vegetation and surface snow. */
final class GroundFeature extends Feature<NoneFeatureConfiguration> {
    GroundFeature() { super(NoneFeatureConfiguration.CODEC); }

    @Override
    public boolean place(FeaturePlaceContext<NoneFeatureConfiguration> context) {
        if (!(context.level() instanceof WorldGenRegion region)
                || !(context.chunkGenerator() instanceof NoiseBasedChunkGenerator)
                || region.getLevel().dimension() != Level.OVERWORLD) return false;
        ChunkPos center = region.getCenter();
        if (!center.equals(new ChunkPos(context.origin()))) return false;
        GroundProfile profile = new GroundProfile();
        // FEATURES already has a radius-one CARVERS dependency. At this point
        // _WG is an immutable surface snapshot (writes update the final maps).
        // Never prime a missing heightmap or read live player-built surfaces.
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            ChunkAccess chunk = region.getChunk(center.x + dx, center.z + dz);
            if (chunk instanceof ImposterProtoChunk || chunk.isUpgrading()
                    || !chunk.hasPrimedHeightmap(Heightmap.Types.WORLD_SURFACE_WG)
                    || !chunk.hasPrimedHeightmap(Heightmap.Types.OCEAN_FLOOR_WG)) continue;
            int margin = GroundProfile.MARGIN;
            int minX = Math.max(-margin, dx * 16), maxX = Math.min(16 + margin, dx * 16 + 16);
            int minZ = Math.max(-margin, dz * 16), maxZ = Math.min(16 + margin, dz * 16 + 16);
            for (int z = minZ; z < maxZ; z++) for (int x = minX; x < maxX; x++) {
                int y = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR_WG, x & 15, z & 15);
                if (y > region.getSeaLevel() + 1 && y < region.getMaxBuildHeight() - 3
                        && chunk.getHeight(Heightmap.Types.WORLD_SURFACE_WG, x & 15, z & 15) == y)
                    profile.set(x, z, y);
            }
        }
        List<BoundingBox> protectedAreas = structures(region);
        boolean changed = false;
        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
            int step = profile.adjustment(x, z);
            if (step == 0) continue;
            BlockPos p = new BlockPos(center.getMinBlockX() + x, profile.get(x, z), center.getMinBlockZ() + z);
            if (protectedAt(protectedAreas, p)) continue;
            BlockState cap = region.getBlockState(p);
            BlockState soil = region.getBlockState(p.below());
            // Skip overhangs, unusual geology and anything already decorated.
            // Move the actual top layer instead of painting a generic grass block.
            if (!solid(cap) || !solid(soil) || !solid(region.getBlockState(p.below(2)))
                    || !region.isEmptyBlock(p.above()) || !region.isEmptyBlock(p.above(2))) continue;
            if (step > 0) {
                region.setBlock(p, soil, Block.UPDATE_CLIENTS);
                region.setBlock(p.above(), cap, Block.UPDATE_CLIENTS);
            } else {
                region.setBlock(p, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                region.setBlock(p.below(), cap, Block.UPDATE_CLIENTS);
            }
            changed = true;
        }
        return changed;
    }

    private static boolean solid(BlockState state) {
        return state.getFluidState().isEmpty() && SeamFeature.natural(state)
            && !state.is(Blocks.ICE) && !state.is(Blocks.PACKED_ICE);
    }

    /** Use worldgen's own structure references, never a ServerLevel chunk request. */
    static List<BoundingBox> structures(WorldGenLevel level) {
        if (!(level instanceof WorldGenRegion region)
                || !region.getChunk(region.getCenter().x, region.getCenter().z).hasAnyStructureReferences())
            return List.of();
        List<BoundingBox> boxes = new ArrayList<>();
        var manager = region.getLevel().structureManager().forWorldGenRegion(region);
        for (var start : manager.startsForStructure(region.getCenter(), structure -> true)) {
            BoundingBox box = start.getBoundingBox();
            // Desert temples and similar surface pieces can shift vertically at placement.
            if (start.getStructure().step() == GenerationStep.Decoration.SURFACE_STRUCTURES)
                box = new BoundingBox(box.minX(), level.getMinBuildHeight(), box.minZ(),
                    box.maxX(), level.getMaxBuildHeight(), box.maxZ());
            boxes.add(box.inflatedBy(3));
        }
        return boxes;
    }

    static boolean protectedAt(List<BoundingBox> boxes, BlockPos p) {
        for (BoundingBox box : boxes) if (box.isInside(p)) return true;
        return false;
    }
}
