package dev.frontier.core;

import com.mojang.logging.LogUtils;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.neoforge.common.IOUtilities;

/** One save boundary for stock, work in progress, permits and receipts in all dimensions. */
final class LedgerData extends SavedData {
    static final String NAME = "frontier_industry";
    private static final Factory<LedgerData> TYPE = new Factory<>(LedgerData::new, (n, r) -> new LedgerData(n), null);
    private final CompoundTag root;
    private boolean writeFailed;

    LedgerData() {
        root = new CompoundTag();
        root.putInt("Format", 1);
        root.putUUID("World", UUID.randomUUID());
        root.put("Teams", new CompoundTag());
        root.put("Players", new CompoundTag());
        setDirty();
    }

    LedgerData(CompoundTag root) {
        if (root.getInt("Format") != 1 || !root.hasUUID("World") ||
                !root.contains("Teams", Tag.TAG_COMPOUND) || !root.contains("Players", Tag.TAG_COMPOUND)) {
            throw new IllegalStateException("Unknown or incomplete Frontier industry save");
        }
        this.root = root;
    }

    static LedgerData get(MinecraftServer server) {
        if (!server.isSameThread()) throw new IllegalStateException("Industry access outside server thread");
        var storage = server.overworld().getDataStorage();
        var data = storage.get(TYPE, NAME);
        if (data != null) return data;
        // Vanilla returns null for a failed read too. Never replace a broken book with an empty one.
        if (!Files.notExists(path(server))) {
            throw new IllegalStateException("Cannot read " + NAME + ".dat. Restore a consistent save.");
        }
        data = new LedgerData();
        storage.set(NAME, data);
        return data;
    }

    static Path path(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data/" + NAME + ".dat");
    }

    void beginSession() {
        if (root.getBoolean("Running")) {
            root.putLong("Interruptions", Math.incrementExact(root.getLong("Interruptions")));
            LogUtils.getLogger().warn("Frontier ledger {} resumed after an interrupted save at checkpoint {}. " +
                    "Check registered sites and outstanding transfers before restarting automation.", world(), checkpoint());
        }
        root.putBoolean("Running", true);
        setDirty();
    }

    void stopping() {
        root.putBoolean("Running", false);
        setDirty();
    }

    long checkpoint() { return root.getLong("Checkpoint"); }
    boolean writable() { return !writeFailed; }

    // The stock asynchronous SavedData writer clears the dirty flag before a disk error is known.
    // Serialize this one joint page at explicit barriers and normal saves, never on every dirty().
    boolean flush(Path file) {
        if (!isDirty()) return !writeFailed;
        long next = Math.incrementExact(checkpoint());
        var wrapper = new CompoundTag();
        var snapshot = root.copy();
        snapshot.putLong("Checkpoint", next);
        wrapper.put("data", snapshot);
        NbtUtils.addCurrentDataVersion(wrapper);
        try {
            IOUtilities.writeNbtCompressed(wrapper, file);
            root.putLong("Checkpoint", next);
            setDirty(false);
            writeFailed = false;
            return true;
        } catch (IOException ex) {
            if (!writeFailed) LogUtils.getLogger().error("Industry checkpoint failed at {}", file, ex);
            writeFailed = true;
            return false;
        }
    }

    @Override public void save(File file, HolderLookup.Provider registries) {
        flush(file.toPath());
    }

    UUID world() {
        return root.getUUID("World");
    }

    CompoundTag section(CompoundTag parent, String key) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Missing industry section");
        if (!parent.contains(key)) {
            parent.put(key, new CompoundTag());
            setDirty();
        }
        if (!(parent.get(key) instanceof CompoundTag n)) throw new IllegalStateException("Bad industry section " + key);
        return n;
    }

    CompoundTag personal(UUID player, String key) {
        return section(section(root.getCompound("Players"), player.toString()), key);
    }

    CompoundTag global(String key) {
        return section(section(root, "Global"), key);
    }

    /** Counts real changes of hands. A party forming around the same people is not one. */
    long claimEpoch(String dimension, long position, UUID owner) {
        var record = section(section(section(root, "Claims"), dimension), Long.toString(position));
        if (!record.hasUUID("Owner") || record.getLong("Epoch") <= 0
                || !IndustryLedger.same(record.getUUID("Owner"), owner)) {
            record.putLong("Epoch", Math.incrementExact(Math.max(0, record.getLong("Epoch"))));
            record.putUUID("Owner", owner);
            record.remove("Since");
            setDirty();
        }
        return record.getLong("Epoch");
    }

    /** The player who last owned a party, kept after FTB has forgotten it. */
    UUID lastOwner(UUID id) {
        var entry = root.getCompound("Teams").getCompound(id.toString());
        return entry.hasUUID("Owner") ? entry.getUUID("Owner") : null;
    }

    void close(UUID id) {
        if (!root.getCompound("Teams").contains(id.toString())) return;
        var entry = team(id);
        if (entry.contains("Closed")) return;
        entry.putUUID("Closed", UUID.randomUUID());
        setDirty();
    }

    void ownership(UUID party, UUID owner) {
        if (owner.equals(lastOwner(party))) return;
        team(party).putUUID("Owner", owner);
        setDirty();
    }

    /** Permissions in the shared vault are the captain's to give. Pass them on with the office. */
    void handOver(UUID from, UUID to) {
        if (from.equals(to) || !writable()) return;
        AccountMerge.grants(account(from, "vault"), account(to, "vault"), team(to).getLong("Revision"));
        setDirty();
    }

    /** Somebody who left does not find old permissions waiting on return. */
    void prune(UUID id, java.util.function.Predicate<UUID> member) {
        var grants = team(id).getCompound("Sections").getCompound("vault").getCompound("grants");
        for (String who : java.util.List.copyOf(grants.getAllKeys())) if (!member.test(UUID.fromString(who))) {
            grants.remove(who);
            setDirty();
        }
    }

    Set<String> teams() {
        return Set.copyOf(root.getCompound("Teams").getAllKeys());
    }

    long interruptions() { return root.getLong("Interruptions"); }

    /** Progress and goods of an account whose owner now works from another one. Haul lines and
     * delegated machines keep their own pages. They follow their owner without moving. */
    boolean fold(UUID from, UUID to) {
        if (!writable() || from.equals(to)) return false;
        if (!AccountMerge.fold(team(from), team(to), to)) return false;
        setDirty();
        return true;
    }

    /** Find the saved row of one physical device, wherever its previous team left it. */
    boolean fetch(UUID to, String section, String table, String address, String seal, UUID serial) {
        return fetch(to,section,table,address,seal,serial,null);
    }
    boolean fetch(UUID to, String section, String table, String address, String seal, UUID serial,
                  java.util.function.BiPredicate<UUID,CompoundTag> beforeMove) {
        for (String key : teams()) {
            if (key.equals(to.toString())) continue;
            var page = team(UUID.fromString(key)).getCompound("Sections").getCompound(section).getCompound(table);
            if (!page.contains(address, Tag.TAG_COMPOUND)) continue;
            var row = page.getCompound(address);
            if (!row.hasUUID(seal) || !serial.equals(row.getUUID(seal))) continue;
            var target = section(account(to, section), table);
            if (target.contains(address)) return false;
            if (beforeMove != null && !beforeMove.test(UUID.fromString(key),row)) return false;
            page.remove(address);
            if (row.hasUUID("by")) row.putUUID("by", to);
            target.put(address, row);
            if (section.equals("research")) {
                AccountMerge.recount(team(UUID.fromString(key)).getCompound("Sections").getCompound(section));
                AccountMerge.recount(account(to, section));
            }
            setDirty();
            return true;
        }
        return false;
    }

    CompoundTag team(UUID id) {
        if (id == null || IndustryLedger.UNKNOWN_CLAIM.equals(id)) throw new IllegalArgumentException("Invalid team");
        var teams = root.getCompound("Teams");
        String key = id.toString();
        if (!teams.contains(key)) {
            var entry = section(teams, key);
            entry.putLong("Generation", 1);
            entry.putLong("Revision", 1);
            entry.put("Sections", new CompoundTag());
            entry.put("Permits", new CompoundTag());
        }
        var entry = section(teams, key);
        if (entry.getLong("Generation") <= 0 || entry.getLong("Revision") <= 0 ||
                !entry.contains("Sections", Tag.TAG_COMPOUND) || !entry.contains("Permits", Tag.TAG_COMPOUND)) {
            throw new IllegalStateException("Damaged industry team " + id);
        }
        return entry;
    }

    CompoundTag account(UUID id, String key) {
        return section(team(id).getCompound("Sections"), key);
    }

    boolean unlocked(UUID id, String key) {
        return team(id).getCompound("Permits").getBoolean(key);
    }

    void unlock(UUID id, String key) {
        if (!unlocked(id, key)) {
            team(id).getCompound("Permits").putBoolean(key, true);
            setDirty();
        }
    }

    @Override public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        return tag.merge(root);
    }
}
