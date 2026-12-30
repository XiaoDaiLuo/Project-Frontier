package dev.frontier.haul.visual;

import dev.frontier.haul.HaulView.Body;
import dev.frontier.haul.engine.Track;
import dev.frontier.sky.ClientChunks;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;

/** Reads only client-visible cells. Never looks up a station entity or inventory. */
final class VehicleScene {
    private static final ResourceKey<Block> BEAM = block("haul_beam");
    private static final ResourceKey<Block> BAY = block("haul_bay");
    private static final ResourceKey<Block> HEAD = block("haul_head");
    private static final Track.Heading[] HEADINGS = Track.Heading.values();
    private static final int[] HEIGHTS = {0,1,-1};
    private static final double[] PROBES = {0,RunningGear.AXLE,-RunningGear.AXLE};

    record Key(UUID line, int car) {}
    final Map<Key,Car> cars = new HashMap<>();
    private long frame;

    static final class Car {
        Body body;
        RunningGear.Chassis chassis;
        long frame;
        float angle;
        int dock;

        void sample(Level level, Body sample, long frame) {
            if (body != null && this.frame == frame-1) {
                // The wheel phase changes only when this car actually moves.
                double dx = sample.x()-body.x(), dz = sample.z()-body.z();
                double yaw = Math.toRadians(sample.yaw());
                double travel = dz*Math.cos(yaw)-dx*Math.sin(yaw);
                if (Math.abs(travel)<2) angle = (float)((angle + travel*16/4) % (2*Math.PI));
            }
            this.frame = frame;
            body = sample;
            chassis = fit(level,body);
            dock = body.open()>0 ? platform(level,body) : 0;
        }
    }

    void begin() {
        frame++;
    }

    Car sample(Level level, Body body) {
        var car = cars.computeIfAbsent(new Key(body.line(),body.index()), key -> new Car());
        car.sample(level,body,frame);
        return car;
    }

    void finish() {
        cars.values().removeIf(car -> car.frame != frame);
    }

    private static ResourceKey<Block> block(String name) {
        return ResourceKey.create(Registries.BLOCK,ResourceLocation.fromNamespaceAndPath("frontier",name));
    }

    private static Comparable<?> property(BlockState state, String name) {
        Property<?> key = state.getBlock().getStateDefinition().getProperty(name);
        return key == null ? null : state.getValue(key);
    }

    private static String variant(BlockState state, String name) {
        return property(state,name) instanceof StringRepresentable r ? r.getSerializedName() : "";
    }

    private static RunningGear.Chassis fit(Level level, Body car) {
        var pose = new Track.Pose(car.x(),car.y(),car.z(),car.yaw(),car.pitch());
        for (double distance : PROBES) {
            var pin = RunningGear.offset(pose,distance,0);
            BlockPos cell = BlockPos.containing(pin.x(),pin.y()+.5,pin.z());
            if (!ClientChunks.loaded(level,cell)) continue;
            for (int dy : HEIGHTS) {
                BlockPos at = cell.above(dy);
                BlockState state = level.getBlockState(at);
                if (!state.is(BEAM)) continue;
                Track.Shape shape = switch (variant(state,"shape")) {
                    case "up" -> Track.Shape.UP;
                    case "down" -> Track.Shape.DOWN;
                    case "left" -> Track.Shape.LEFT;
                    case "right" -> Track.Shape.RIGHT;
                    default -> Track.Shape.STRAIGHT;
                };
                if (shape == Track.Shape.STRAIGHT) break;
                var facing = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
                if (property(state,"part") instanceof Integer part) {
                    var span = RunningGear.span(at.getX(),at.getY(),at.getZ(),
                            HEADINGS[(facing.get2DDataValue()+2)&3],shape,part);
                    if (span != null) {
                        var result = span.fit(pose);
                        if (result != null) return result;
                    }
                }
            }
        }
        // Missing neighbouring geometry must not hide an otherwise visible tail.
        return RunningGear.straight(pose);
    }

    private static int platform(Level level, Body car) {
        BlockPos center = BlockPos.containing(car.x(),car.y()+.5,car.z());
        if (Math.abs(car.x()-center.getX()-.5)>.025 || Math.abs(car.z()-center.getZ()-.5)>.025
                || Math.abs(car.y()-center.getY())>.025 || Math.abs(car.pitch())>.01) return 0;
        var heading = Direction.fromYRot(car.yaw());
        int side = 0;
        for (int sign = -1; sign<=1; sign+=2) {
            // In the model, +X is east when travelling south.
            var direction = sign>0 ? heading.getCounterClockWise() : heading.getClockWise();
            BlockPos pos = center.relative(direction,2);
            if (!ClientChunks.loaded(level,pos)) continue;
            var state = level.getBlockState(pos);
            if (!state.is(car.index()==0 ? HEAD : BAY)) continue;
            var face = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
            if (car.index()==0 ? face!=heading : face!=direction.getOpposite() || !variant(state,"port").equals(car.kind()))
                continue;
            // Ambiguous local snapshot: never extend an arm through both sides.
            if (side!=0) return 0;
            side = sign;
        }
        return side;
    }
}
