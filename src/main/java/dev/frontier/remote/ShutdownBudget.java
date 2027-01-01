package dev.frontier.remote;

import java.util.function.BooleanSupplier;
import net.neoforged.fml.ModList;

/** One optional-work allowance per closing pass, never a timeout on saving.
 * Returning false leaves all outstanding work in vanilla's queues. */
public final class ShutdownBudget implements BooleanSupplier {
    private final BooleanSupplier original;
    private int remaining = 4096;

    private ShutdownBudget(BooleanSupplier original) { this.original = original; }

    public static BooleanSupplier closingPass(BooleanSupplier original) {
        var mods = ModList.get();
        if (mods == null) return original;
        var version = mods.getModContainerById("neoforge")
                .map(container -> container.getModInfo().getVersion().toString()).orElse("");
        return forVersion(original,version);
    }

    static BooleanSupplier forVersion(BooleanSupplier original, String version) {
        return "21.1.268".equals(version) ? new ShutdownBudget(original) : original;
    }

    @Override public boolean getAsBoolean() {
        if (!original.getAsBoolean() || remaining == 0) return false;
        remaining--;
        return true;
    }
}
