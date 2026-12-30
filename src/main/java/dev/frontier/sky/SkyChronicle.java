package dev.frontier.sky;

import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.saveddata.SavedData;

/** The first commissioning remains in the team's world history after dismantling. */
final class SkyChronicle extends SavedData {
    private static final Factory<SkyChronicle> TYPE =
        new Factory<>(() -> new SkyChronicle(new CompoundTag()), (n,r) -> new SkyChronicle(n), null);
    private final CompoundTag entries;
    private SkyChronicle(CompoundTag data) { entries = data; }
    static SkyChronicle get(ServerLevel w) {
        return w.getServer().overworld().getDataStorage().computeIfAbsent(TYPE,"frontier_zenith");
    }
    boolean won(UUID team) { return entries.contains(team.toString()); }
    void finish(UUID team, UUID project, UUID flight, BlockPos base, int onTime, long day) {
        if (won(team)) return;
        CompoundTag n = new CompoundTag();
        n.putUUID("Project",project);
        n.putUUID("Flight",flight);
        n.putLong("Center",base.asLong());
        n.putInt("OnTime",onTime);
        n.putLong("Day",day);
        entries.put(team.toString(),n);
        setDirty();
    }
    @Override public CompoundTag save(CompoundTag tag,HolderLookup.Provider provider) {
        return tag.merge(entries);
    }
}
