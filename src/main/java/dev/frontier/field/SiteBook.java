package dev.frontier.field;

import dev.frontier.core.IndustryLedger;
import dev.ftb.mods.ftbchunks.api.FTBChunksAPI;
import dev.ftb.mods.ftblibrary.math.ChunkDimPos;
import dev.ftb.mods.ftbteams.api.FTBTeamsAPI;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.QuartPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BiomeTags;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.fml.ModList;

final class SiteBook extends SavedData {
    private static final boolean TEAMS = ModList.get().isLoaded("ftbteams");
    private static final boolean CLAIMS = ModList.get().isLoaded("ftbchunks");
    final Map<UUID, SiteGrid.Plot> sites = new HashMap<>();
    final Set<UUID> travelled = new HashSet<>();
    private final int originX, originZ;

    private SiteBook(int x, int z) { originX = x & ~15; originZ = z & ~15; }

    static SiteBook get(ServerLevel overworld) {
        return overworld.getDataStorage().computeIfAbsent(new Factory<>(() -> {
            BlockPos spawn = overworld.getSharedSpawnPos();
            // New plots share a centre with their starter supply. The load path
            // below deliberately retains the old grid and every issued plot.
            return new SiteBook(SiteGrid.district(spawn.getX()), SiteGrid.district(spawn.getZ()));
        }, SiteBook::load), "frontier_sites");
    }

    static boolean available() {
        return (!TEAMS || Teams.loaded()) && (!CLAIMS || Claims.loaded());
    }

    static UUID owner(ServerPlayer player, boolean personal) {
        if (personal || !TEAMS) return player.getUUID();
        return Teams.owner(player);
    }

    static boolean landingAllowed(ServerPlayer player, BlockPos pos) {
        return !CLAIMS || Claims.permits(player, pos);
    }

    private static class Teams {
        static boolean loaded() { return FTBTeamsAPI.api().isManagerLoaded(); }
        static UUID owner(ServerPlayer player) {
            var team = FTBTeamsAPI.api().getManager().getTeamForPlayer(player);
            return IndustryLedger.holder(team.map(t -> t.getId()).orElse(player.getUUID()));
        }
    }

    private static class Claims {
        static boolean loaded() { return FTBChunksAPI.api().isManagerLoaded(); }
        static boolean permits(ServerPlayer player, BlockPos pos) {
            if (!loaded()) return false;
            var claim = FTBChunksAPI.api().getManager().getChunk(new ChunkDimPos(player.level(), pos));
            return claim == null || IndustryLedger.same(claim.getTeamData().getTeam().getId(), owner(player, false));
        }
        static void mark(SiteBook data, Set<SiteGrid.Plot> occupied) {
            for (var claim : FTBChunksAPI.api().getManager().getAllClaimedChunks()) {
                ChunkDimPos pos = claim.getPos();
                if (pos.dimension() != Level.OVERWORLD) continue;
                SiteGrid.Plot cell = SiteGrid.covers(data.originX, data.originZ, pos.x(), pos.z());
                if (cell != null) occupied.add(cell);
            }
        }
    }

    SiteGrid.Plot assign(ServerLevel world, UUID owner) {
        SiteGrid.Plot existing = sites.get(owner);
        if (existing != null) return existing;
        // A plot found under an earlier team is still this team's plot.
        for (var entry : sites.entrySet()) if (IndustryLedger.same(entry.getKey(), owner)) return entry.getValue();
        Set<SiteGrid.Plot> occupied = new HashSet<>(sites.values());
        if (CLAIMS) Claims.mark(this, occupied);
        // Query only the generator's climate sampler. Do not request a single chunk here.
        var source = world.getChunkSource();
        var biomes = source.getGenerator().getBiomeSource();
        var climate = source.randomState().sampler();
        var border = world.getWorldBorder();
        int[] budget = {64};
        SiteGrid.Plot site = SiteGrid.first(world.getSeed(), owner, originX, originZ, occupied, p -> {
            int x = p.x(), z = p.z();
            if (budget[0] <= 0 || !border.isWithinBounds(x - SiteGrid.HALF, z - SiteGrid.HALF)
                || !border.isWithinBounds(x + SiteGrid.HALF - 1, z + SiteGrid.HALF - 1)) return false;
            --budget[0];
            // Check all four starter pads, not just the arrival corner of a coast.
            for (int dx = -8; dx <= 8; dx += 16) for (int dz = -8; dz <= 8; dz += 16) {
                var biome = biomes.getNoiseBiome(QuartPos.fromBlock(x + dx), QuartPos.fromBlock(world.getSeaLevel() + 4),
                    QuartPos.fromBlock(z + dz), climate);
                if (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_RIVER)) return false;
            }
            return true;
        });
        if (site != null) {
            sites.put(owner, site);
            setDirty();
        }
        return site;
    }

    @Override
    public CompoundTag save(CompoundTag data, HolderLookup.Provider registries) {
        data.putInt("originX", originX);
        data.putInt("originZ", originZ);
        ListTag plots = new ListTag();
        sites.forEach((id, p) -> {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("owner", id);
            tag.putInt("x", p.x());
            tag.putInt("z", p.z());
            plots.add(tag);
        });
        data.put("sites", plots);
        ListTag people = new ListTag();
        for (UUID id : travelled) {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("player", id);
            people.add(tag);
        }
        data.put("travellers", people);
        return data;
    }

    private static SiteBook load(CompoundTag tag, HolderLookup.Provider registries) {
        SiteBook data = new SiteBook(tag.getInt("originX"), tag.getInt("originZ"));
        ListTag plots = tag.getList("sites", Tag.TAG_COMPOUND);
        for (int i = 0; i < plots.size(); ++i) {
            CompoundTag entry = plots.getCompound(i);
            if (entry.hasUUID("owner")) data.sites.put(entry.getUUID("owner"), new SiteGrid.Plot(entry.getInt("x"), entry.getInt("z")));
        }
        ListTag people = tag.getList("travellers", Tag.TAG_COMPOUND);
        for (int i = 0; i < people.size(); ++i) {
            CompoundTag entry = people.getCompound(i);
            if (entry.hasUUID("player")) data.travelled.add(entry.getUUID("player"));
        }
        return data;
    }
}
