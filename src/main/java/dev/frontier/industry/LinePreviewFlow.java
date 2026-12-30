package dev.frontier.industry;

import net.minecraft.core.Direction;

/** Physical ports, independent of transient stock, redstone, filters and quotas.
 * The transport engine remains authoritative. Do not treat a passive inlet as
 * a face that can pull from a machine or a chest. */
enum LinePreviewFlow {
    SPLITTER("splitter"), MERGER("merger"), SORTER("sorter"), METER("meter"),
    PIPE("pipe"), MANIFOLD("manifold");

    final String key;

    LinePreviewFlow(String key) { this.key = key; }

    static LinePreviewFlow of(String key) {
        return switch (key) {
            case "splitter" -> SPLITTER;
            case "merger" -> MERGER;
            case "sorter" -> SORTER;
            case "meter" -> METER;
            case "pipe" -> PIPE;
            case "manifold" -> MANIFOLD;
            default -> null;
        };
    }

    enum Port {
        FRONT, BRANCH, FILTERED, PULL, PASSIVE, CLOSED;

        boolean sends() { return this == FRONT || this == BRANCH || this == FILTERED; }
        boolean accepts() { return this == PULL || this == PASSIVE; }
    }

    enum Conflict { NONE, MEDIUM, FACING, SOCKET }

    static Direction right(Direction front) {
        return front.getAxis().isHorizontal() ? front.getClockWise() : Direction.EAST;
    }

    Port port(Direction front, Direction side) {
        if (side == front) return Port.FRONT;
        if (side == front.getOpposite()) return Port.PULL;
        Direction right = right(front);
        if (side.getAxis() == right.getAxis()) {
            if (this == SPLITTER || this == MANIFOLD) return Port.BRANCH;
            if (this == MERGER) return Port.PULL;
            if (this == SORTER && side == right) return Port.FILTERED;
        }
        return this == METER || this == MANIFOLD ? Port.CLOSED : Port.PASSIVE;
    }

    boolean show(Port port, Direction side, int inputs) {
        if (port == Port.CLOSED) return false;
        boolean connected = (inputs & (1 << side.ordinal())) != 0;
        if (port == Port.PASSIVE) return connected;
        // PipeBlock displays a straight intake only in the absence of other sockets.
        return this != PIPE || port != Port.PULL || inputs == 0 || connected;
    }

    Conflict socket(Direction front, Direction toMachine, String role) {
        if (role == null) return Conflict.SOCKET;
        boolean wet = this == PIPE || this == MANIFOLD;
        if (!role.startsWith(wet ? "fluid_" : "item_")) return Conflict.MEDIUM;
        Port contact = port(front, toMachine);
        boolean connects = role.endsWith("_in") ? contact.sends() : contact == Port.PULL;
        return connects ? Conflict.NONE : Conflict.FACING;
    }

    /** A connection requires an actual output facing an inlet. */
    static boolean mates(Port here, Port there) {
        return here.sends() && there.accepts() || here.accepts() && there.sends();
    }
}
