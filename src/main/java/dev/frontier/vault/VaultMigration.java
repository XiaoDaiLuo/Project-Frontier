package dev.frontier.vault;

import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

/** NBT only. Account handover must not initialize menu registrations or game registries. */
public final class VaultMigration {
    private static final String VERSION = "limitsVersion";
    private VaultMigration() {}

    public static boolean migrateTeam(CompoundTag page) {
        return migrate(page, true);
    }

    public static boolean migratePersonal(CompoundTag page) {
        return migrate(page, false);
    }

    /** Saving a positive floor used to persist the displayed per-item default with it.
     * Group limits were written only on explicit request. Keep those and standalone caps. */
    private static boolean migrate(CompoundTag page, boolean team) {
        if (page.contains(VERSION)) return false;
        if (page.contains("cap", Tag.TAG_COMPOUND)) {
            CompoundTag caps = page.getCompound("cap");
            CompoundTag floors = page.getCompound("keep");
            for (String item : List.copyOf(caps.getAllKeys())) {
                if (!caps.contains(item, Tag.TAG_INT) || !floors.contains(item, Tag.TAG_INT) || floors.getInt(item) <= 0)
                    continue;
                int n = caps.getInt(item);
                if (n == 256 || n == 512 || n == 1024 || team && n == 2048) caps.remove(item);
            }
        }
        page.putInt(VERSION, 1);
        return true;
    }
}
