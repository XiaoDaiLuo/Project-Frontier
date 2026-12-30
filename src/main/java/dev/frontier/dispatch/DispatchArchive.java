package dev.frontier.dispatch;

import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.saveddata.SavedData;
import org.jetbrains.annotations.Nullable;

/**
 * A packed item carries only an opaque one-use key. The world owns the payload.
 * Duplicate stacks, edited item tags and previews cannot reproduce a completed run.
 * Entries are removed on first successful restoration, not kept as tombstones.
 */
final class DispatchArchive extends SavedData {
    private static final String KEY = "frontier:dispatch_ticket";
    private static final Factory<DispatchArchive> FACTORY = new Factory<>(DispatchArchive::new,
        (tag, provider) -> new DispatchArchive(tag), null);
    private final CompoundTag packed;

    private DispatchArchive() { this(new CompoundTag()); }
    private DispatchArchive(CompoundTag tag) { packed = tag; }

    static DispatchArchive get(ServerLevel level) {
        return level.getServer().overworld().getDataStorage().computeIfAbsent(FACTORY, "frontier_dispatch");
    }

    static void mark(ItemStack item, UUID ticket) {
        CustomData.update(DataComponents.CUSTOM_DATA, item, root -> root.putUUID(KEY, ticket));
    }

    @Nullable static UUID ticket(ItemStack item) {
        var data = item.get(DataComponents.CUSTOM_DATA);
        if (data == null || !data.contains(KEY)) return null;
        var root = data.copyTag();
        return root.hasUUID(KEY) ? root.getUUID(KEY) : null;
    }

    UUID put(CompoundTag data) {
        UUID key;
        do { key = UUID.randomUUID(); } while (contains(key));
        packed.put(key.toString(), data);
        setDirty();
        return key;
    }

    boolean contains(UUID key) { return packed.contains(key.toString(), Tag.TAG_COMPOUND); }

    @Nullable CompoundTag take(UUID key) {
        if (!contains(key)) return null;
        var data = packed.getCompound(key.toString());
        packed.remove(key.toString());
        setDirty();
        return data;
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider provider) {
        return tag.merge(packed);
    }
}
