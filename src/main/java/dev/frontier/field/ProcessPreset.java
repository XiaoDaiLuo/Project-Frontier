package dev.frontier.field;

/**
 * Server-side contract for a locked process on a printable machine. The
 * identifier must be stable across recipe reordering and type-specific.
 * Implementations validate against their own live catalogue on restore.
 * No inventory, tank, progress or ownership data crosses this boundary.
 */
public interface ProcessPreset {
    /** Empty when the machine is selecting its process automatically. */
    String copyProcessKey();

    /** Return false without changing settings for unknown or incompatible keys. */
    boolean restoreProcessKey(String value);
}
