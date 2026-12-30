package dev.frontier.field;

/** All rates use server ticks. Keep this type platform-independent for the distribution harness. */
public enum Seam {
    IRON     ("minecraft:raw_iron",   80, 1, Tool.STONE),
    COPPER   ("minecraft:raw_copper", 80, 1, Tool.STONE),
    COAL     ("minecraft:coal",      120, 1, Tool.STONE),
    REDSTONE ("minecraft:redstone",  120, 3, Tool.IRON),
    GOLD     ("minecraft:raw_gold",  240, 1, Tool.IRON),
    LAPIS    ("minecraft:lapis_lazuli",160,3,Tool.IRON),
    QUARTZ   ("minecraft:quartz",    120, 1, Tool.IRON),
    SULFUR   ("frontier:sulfur",     160, 1, Tool.IRON),
    BAUXITE  ("frontier:bauxite",    120, 1, Tool.DRILL),
    CRUDE_OIL("frontier:crude_oil",  160, 1, Tool.DRILL),
    DIAMOND  ("minecraft:diamond",  1500, 1, Tool.TURBO),
    PRISM    ("frontier:prism_shard",600, 1, Tool.TURBO);

    public enum Tool { STONE, IRON, DRILL, TURBO }

    public final String itemId;
    public final String id;
    public final int normalTicks;
    public final int count;
    public final Tool required;

    Seam(String itemId, int normalTicks, int count, Tool required) {
        this.itemId = itemId;
        this.id = name().toLowerCase(java.util.Locale.ROOT);
        this.normalTicks = normalTicks;
        this.count = count;
        this.required = required;
    }

    /** Return positive ticks rounded up, or zero if the head cannot cut this seam. */
    public int ticks(boolean turbo, int grade) {
        if (!turbo && required == Tool.TURBO) return 0;
        int speed = (turbo && required != Tool.TURBO ? 3 : 1) * (3 + Math.clamp(grade, 0, 2));
        return Math.ceilDiv(normalTicks * 4, speed);
    }
}
