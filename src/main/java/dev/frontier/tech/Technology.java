package dev.frontier.tech;

import dev.frontier.core.IndustryLedger;
import dev.frontier.field.Seam;
import dev.frontier.industry.Catalog;
import dev.frontier.industry.Mill;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.BlockEvent;

/** Common, server-authoritative rules. No world, inventory or mutable team is cached here. */
public final class Technology {
    private Technology() {}
    public interface Device {
        Binding binding();
    }

    public static void init(IEventBus bus) {
        bus.addListener(Commissioning::network);
        NeoForge.EVENT_BUS.addListener(Technology::placed);
        NeoForge.EVENT_BUS.addListener(Technology::breaking);
    }

    // MillItem places a multi-block snapshot directly, bypassing Block.setPlacedBy.
    private static void placed(BlockEvent.EntityPlaceEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !(event.getLevel() instanceof ServerLevel level)) return;
        // A drag-built line raises one event for the entire route. Record every controller, not just the first cell.
        if (event instanceof BlockEvent.EntityMultiPlaceEvent batch) {
            for (var cell : batch.getReplacedBlockSnapshots()) stampCell(level, player, cell);
        } else stampCell(level, player, event.getBlockSnapshot());
    }

    private static void stampCell(ServerLevel level, ServerPlayer player, net.neoforged.neoforge.common.util.BlockSnapshot cell) {
        var at = cell.getPos();
        if (cell.getState().hasBlockEntity() || !level.hasChunkAt(at)) return;
        var state = level.getBlockState(at);
        if (!state.hasBlockEntity() || !net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock())
                .getNamespace().equals("frontier")) return;
        var be = level.getBlockEntity(at);
        if (be == null) return;
        IndustryLedger.stamp(be, player);
        if (be instanceof Device device && device.binding() != null && device.binding().team() == null)
            device.binding().contact(player);
    }

    private static void breaking(BlockEvent.BreakEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayer player) || !(event.getLevel() instanceof ServerLevel level)) return;
        var state = event.getState();
        if (!Mill.formed(state) && !dev.frontier.industry.BeltSlope.isCap(state)
                && !(state.getBlock() instanceof net.minecraft.world.level.block.EntityBlock)) return;
        if (!net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("frontier")) return;
        BlockPos anchor = Mill.anchor(event.getPos(), state);
        if (!dev.frontier.grid.ClaimAccess.canEdit(player,event.getPos()) ||
                level.hasChunkAt(anchor) && level.getBlockEntity(anchor) instanceof Device device &&
                device.binding() != null && !device.binding().canDismantle(player)) {
            event.setCanceled(true);
            player.displayClientMessage(reason("binding"), true);
        }
    }

    /** Keys contain the machine and four ordered material vectors. Rates are checked separately. */
    private record Rule(int ticks, int power, String gate, String node, int change, boolean fixed) {}
    private static final Map<String,String> FIXED_GATES = Map.of(
            "frontier:industry/load_frame", "D08", "frontier:industry/wound_bus", "D09",
            "frontier:industry/power_bay", "D11");
    private static final Map<String,Rule> RULES = loadRules();

    private static Map<String,Rule> loadRules() {
        Map<String,Rule> result = new HashMap<>();
        try (var in = new BufferedReader(new InputStreamReader(
                Objects.requireNonNull(Technology.class.getResourceAsStream("/frontier/tech.tsv")), StandardCharsets.UTF_8))) {
            String row;
            while ((row = in.readLine()) != null) {
                String[] v = row.split("\t", -1);
                if (v.length != 7 || result.putIfAbsent(v[0], new Rule(Integer.parseInt(v[1]),
                        Integer.parseInt(v[2]), v[3], v[4], Integer.parseInt(v[5]), v[6].equals("1"))) != null)
                    throw new IllegalStateException("Invalid technology rule " + row);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return Map.copyOf(result);
    }

    private static Rule rule(Catalog.Process job) {
        Rule r = RULES.get(job.presetKey());
        if (r != null && r.fixed && (job.id == null || !r.gate.equals(FIXED_GATES.get(job.id)))) return null;
        return r != null && job.ticks == r.ticks && job.basePower() == r.power ? r : null;
    }
    public static String machineRequired(String machine) {
        return switch (machine) {
            case "kiln" -> "D01";
            case "loom","greenhouse" -> "D03";
            case "turbo_drill" -> "D04";
            case "refinery" -> "D06";
            case "weaver" -> "D08";
            case "collider" -> "D11";
            case "uplink", "fusion_core" -> "D15";
            default -> "";
        };
    }
    public static String required(Catalog.Process job) {
        var r = rule(job);
        return r == null ? "version" : r.gate;
    }
    public static boolean fixedOnly(Catalog.Process job) {
        var r = rule(job);
        return r == null || r.fixed;
    }
    public static String improvement(Catalog.Process job) {
        var r = rule(job);
        return r == null ? "" : r.node;
    }
    public static String scale(String machine) {
        return switch (machine) {
            case "roller", "kiln" -> "KM";
            case "loom" -> "KA";
            case "refinery", "retort" -> "KC";
            case "weaver" -> "KP";
            case "collider" -> "KH";
            default -> "";
        };
    }
    public static boolean has(MinecraftServer server, UUID team, String code) {
        return code.isEmpty() || server != null && team != null && IndustryLedger.unlocked(server, team, code);
    }
    public static boolean allowed(MinecraftServer server, UUID team, Catalog.Process job, boolean fixed) {
        var r = rule(job);
        if (r == null || r.fixed && !fixed) return false;
        var machine = machineRequired(job.machine);
        return has(server, team, machine) && (machine.equals(r.gate) || has(server, team, r.gate));
    }
    public static String drillRequired(boolean turbo, Seam seam) {
        return !turbo ? "" : seam == Seam.PRISM ? "D11" : "D04";
    }
    public static boolean drillAllowed(MinecraftServer server, UUID team, boolean turbo, Seam seam) {
        return seam != null && seam.ticks(turbo, 1) > 0 && (!turbo ||
                has(server, team, "D04") && (seam != Seam.PRISM || has(server, team, "D11")));
    }
    public static Component reason(String key) {
        return switch (key) {
            case "binding", "version", "locked" -> Component.translatable("tech.frontier." + key);
            default -> Component.translatable("tech.frontier.gate", key);
        };
    }

    /** 'ticks' is the progress threshold. Overdrive advances by two steps per paid tick. */
    public record Rates(int ticks, int watts, int step) {
        public int duration() { return Math.ceilDiv(ticks, step); }
    }
    public static Rates rates(Catalog.Process job, int module, boolean improve, int tier) {
        if (module < 0 || module > 2 || tier < 0 || tier > 3) throw new IllegalArgumentException("Invalid machine mode");
        var r = rule(job);
        int change = module == 0 && improve && r != null ? r.change : 0;
        int watts = job.basePower() * (module == 1 ? 3 : 1);
        int best = module == 2 ? watts * 3 / 5 : change < 0 ? -change : watts;
        if (tier > 0 && !scale(job.machine).isEmpty())
            best = Math.min(best, Math.ceilDiv(watts * (10 - tier), 10));
        return new Rates(change > 0 ? change : job.ticks, best, module == 1 ? 2 : 1);
    }
}
