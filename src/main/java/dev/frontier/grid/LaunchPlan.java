package dev.frontier.grid;

import dev.frontier.sky.ClientChunks;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jetbrains.annotations.Nullable;

/** Single definition shared by the local blueprint and the authoritative launch check.
 * The free flight column is 3x3. The four beacons lie outside it at (+/-2,+/-2). */
final class LaunchPlan {
    private LaunchPlan() {}
    private static final ResourceLocation DECK = Grid.id("steel_deck"), BASE = Grid.id("foundation"),
        GIRDER = Grid.id("girder"), LAMP = Grid.id("factory_lamp");

    enum Part { DECK, GIRDER, LAMP }
    record Cell(int x, int y, int z, Part type) {
        BlockPos at(BlockPos center) { return center.offset(x, y, z); }
        boolean fits(BlockState state) {
            ResourceLocation id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
            return switch (type) {
                case DECK -> DECK.equals(id) || BASE.equals(id);
                case GIRDER -> GIRDER.equals(id) && state.hasProperty(BlockStateProperties.AXIS)
                    && state.getValue(BlockStateProperties.AXIS) == Direction.Axis.Y;
                case LAMP -> LAMP.equals(id);
            };
        }
    }

    static final List<Cell> STRUCTURE;
    static {
        ArrayList<Cell> parts = new ArrayList<>(36);
        for (int z = -2; z <= 2; z++) for (int x = -2; x <= 2; x++) {
            if (x != 0 || z != 0) parts.add(new Cell(x, 0, z, Part.DECK));
        }
        for (int x : new int[]{-2, 2}) for (int z : new int[]{-2, 2}) {
            parts.add(new Cell(x, 1, z, Part.GIRDER));
            parts.add(new Cell(x, 2, z, Part.GIRDER));
            parts.add(new Cell(x, 3, z, Part.LAMP));
        }
        STRUCTURE = List.copyOf(parts);
    }

    record Check(String status, @Nullable BlockPos where, int correct) {
        boolean ready() { return status.equals("ready"); }
        Component describe() {
            return where == null ? say(status) : say(status, correct, where.getX(), where.getY(), where.getZ());
        }
    }

    static MutableComponent say(String key, Object... args) {
        return Component.translatable("grid.frontier.pad." + key, args);
    }

    static Check inspect(Level world, BlockPos center, @Nullable Player player) {
        if (!world.dimension().equals(Level.OVERWORLD)) return new Check("overworld", null, 0);
        if (world.isOutsideBuildHeight(center.above(7))) return new Check("height", null, 0);
        if (!ClientChunks.loaded(world,center)) return new Check("offline", center, 0);
        if (player != null && !ClaimAccess.canEdit(player, center)) return new Check("claim", center, 0);
        int correct = 0;
        String error = "ready";
        BlockPos first = null;
        for (Cell cell : STRUCTURE) {
            BlockPos pos = cell.at(center);
            if (!ClientChunks.loaded(world,pos)) return new Check("offline", pos, correct);
            if (player != null && !ClaimAccess.canEdit(player, pos)) return new Check("claim", pos, correct);
            if (cell.fits(world.getBlockState(pos))) correct++;
            else if (first == null) {
                first = pos;
                error = switch (cell.type()) {
                    case DECK -> "deck";
                    case GIRDER -> "girder";
                    case LAMP -> "lamp";
                };
            }
        }
        if (first != null) return new Check(error, first, correct);
        // A height map lookup handles open sky without walking hundreds of air blocks.
        // For a blocked column report the lowest actual obstruction, including glass.
        for (int dz = -1; dz <= 1; dz++) for (int dx = -1; dx <= 1; dx++) {
            int x = center.getX() + dx, z = center.getZ() + dz;
            int ceiling = world.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            if (ceiling <= center.getY() + 1) continue;
            BlockPos.MutableBlockPos scan = new BlockPos.MutableBlockPos();
            for (int y = center.getY() + 1; y < ceiling; y++) {
                scan.set(x, y, z);
                if (!world.getBlockState(scan).isAir()) return new Check("blocked", scan.immutable(), correct);
            }
        }
        return new Check("ready", null, correct);
    }
}
