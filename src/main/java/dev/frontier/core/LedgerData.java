package dev.frontier.core;

import com.mojang.logging.LogUtils;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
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
    private Object teamManager;
    private Object chunkManager;
    private Object checkingManager;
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
            // Last process did not reach the final world save. Never resume an unverified delegation.
            invalidateBindings();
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

    long claimEpoch(String dimension, long position, UUID owner, long time) {
        var record = section(section(section(root, "Claims"), dimension), Long.toString(position));
        if (!record.hasUUID("Owner") || !record.getUUID("Owner").equals(owner) || record.getLong("Since") != time) {
            record.putLong("Epoch", Math.incrementExact(record.getLong("Epoch")));
            record.putUUID("Owner", owner);
            record.putLong("Since", time);
            setDirty();
        }
        return record.getLong("Epoch");
    }

    /** Only bindings which have been issued can need revocation. Unbound terrain costs nothing. */
    void changeClaim(String dimension, long position) {
        var claims = root.getCompound("Claims").getCompound(dimension);
        String key = Long.toString(position);
        if (claims.contains(key)) invalidateClaim(section(claims, key));
    }

    private void invalidateClaim(CompoundTag record) {
        record.putLong("Epoch", Math.incrementExact(record.getLong("Epoch")));
        setDirty();
    }

    void observeManagers(Object teams, Object chunks) {
        if ((teamManager != null && teamManager != teams) ||
                (chunks != null && chunkManager != null && chunkManager != chunks)) {
            // A manager replaced in a running world can have missed writes, even with unchanged IDs.
            invalidateBindings();
        }
        teamManager = teams;
        if (chunks != null) chunkManager = chunks;
    }

    boolean verifyManager(Object manager, UUID id, java.util.function.BooleanSupplier persisted) {
        if (!writable() || checkingManager != null) return false;
        if (root.contains("Manager") && (!root.hasUUID("Manager") || !id.equals(root.getUUID("Manager")))) return false;
        if (teamManager == manager) return true;
        checkingManager = manager;
        try {
            if (!persisted.getAsBoolean() || !accepts(id)) return false;
            observeManagers(manager, null);
            return true;
        } finally {
            checkingManager = null;
        }
    }

    private void invalidateBindings() {
        var claims = root.getCompound("Claims");
        for (String dimension : claims.getAllKeys()) {
            var positions = section(claims, dimension);
            for (String key : positions.getAllKeys()) invalidateClaim(section(positions, key));
        }
        for (String id : root.getCompound("Teams").getAllKeys()) revise(UUID.fromString(id));
    }

    void revise(UUID id) {
        if (!root.getCompound("Teams").contains(id.toString())) return;
        var entry = team(id);
        entry.putLong("Revision", Math.incrementExact(entry.getLong("Revision")));
        setDirty();
    }

    void close(UUID id) {
        if (!root.getCompound("Teams").contains(id.toString())) return;
        var entry = team(id);
        if (entry.contains("Closed")) return;
        revise(id);
        entry.putUUID("Closed", UUID.randomUUID());
    }

    void found(UUID id, UUID founder) {
        var entry = team(id);
        if (entry.contains("Founder") || entry.contains("Closed")) return;
        entry.putUUID("Founder", founder);
        entry.putLong("FounderGeneration", team(founder).getLong("Generation"));
        setDirty();
    }

    void ownership(UUID id, UUID owner) {
        if (!root.getCompound("Teams").contains(id.toString())) return;
        var entry = team(id);
        entry.putUUID("Owner", owner);
        entry.remove("Founder");
        revise(id);
    }

    Set<String> teams() {
        return Set.copyOf(root.getCompound("Teams").getAllKeys());
    }

    long interruptions() { return root.getLong("Interruptions"); }

    boolean sourceFor(UUID actor, UUID from, UUID to) {
        if (from.equals(to) || !root.getCompound("Teams").contains(from.toString())) return false;
        var source = team(from);
        var target = team(to);
        if (!source.hasUUID("Owner") || !actor.equals(source.getUUID("Owner")) ||
                !target.hasUUID("Owner") || !actor.equals(target.getUUID("Owner")) ||
                target.contains("Closed") || target.contains("Received")) return false;
        if (source.hasUUID("Closed")) return !source.contains("Successor");
        return actor.equals(from) && target.hasUUID("Founder") && actor.equals(target.getUUID("Founder"))
                && source.getLong("Generation") == target.getLong("FounderGeneration");
    }

    /** Portable pages will be replaced. Keep all other live page references intact. */
    private static CompoundTag moveView(CompoundTag entry) {
        var view = new CompoundTag();
        for (String key : entry.getAllKeys()) view.put(key, entry.get(key));
        var original = entry.getCompound("Sections");
        var sections = new CompoundTag();
        for (String key : original.getAllKeys()) sections.put(key, original.get(key));
        view.put("Sections", sections);
        return view;
    }

    boolean transferAndSave(UUID actor, UUID from, UUID to, Path path) {
        if (!sourceFor(actor, from, to)) return false;
        var previousSource = team(from);
        var previousTarget = team(to);
        if (!transfer(actor, from, to)) return false;
        boolean durable = false;
        try {
            durable = flush(path);
            return durable;
        } finally {
            if (!durable) {
                root.getCompound("Transfers").remove(team(to).getUUID("Received").toString());
                root.getCompound("Teams").put(from.toString(), previousSource);
                root.getCompound("Teams").put(to.toString(), previousTarget);
                setDirty();
            }
        }
    }

    /** Move only a detached account. A chunk, wire refund, reservation or machine may still name its old owner. */
    boolean transfer(UUID actor, UUID from, UUID to) {
        if (!writable() || !sourceFor(actor, from, to)) return false;
        var source = moveView(team(from));
        var target = moveView(team(to));
        var global = root.getCompound("Global");
        if (!TransferRules.detached(source, global, from) || !TransferRules.detached(target, global, to)
                || !TransferRules.empty(target)) return false;
        long oldGeneration = source.getLong("Generation");
        long nextGeneration = Math.incrementExact(oldGeneration);
        long destinationGeneration = Math.incrementExact(target.getLong("Generation"));
        long nextRevision = Math.incrementExact(Math.max(source.getLong("Revision"), target.getLong("Revision")));
        var receipt = new CompoundTag();
        receipt.putUUID("From", from);
        receipt.putLong("FromGeneration", oldGeneration);
        receipt.putUUID("To", to);
        receipt.putLong("ToGeneration", destinationGeneration);
        receipt.putUUID("Actor", actor);
        if (source.hasUUID("Received")) receipt.putUUID("Previous", source.getUUID("Received"));
        receipt.putLong("At", checkpoint() + 1);
        UUID ticket = source.hasUUID("Closed") ? source.getUUID("Closed") : UUID.randomUUID();
        var history = section(root, "Transfers");
        if (history.contains(ticket.toString())) return false;

        // Local machinery may be the only asset. Empty runtime indexes must keep their live references.
        // Move only portable pages. A copied research seal still resolves to the original global flight.
        var pages = source.getCompound("Sections");
        var destination = target.getCompound("Sections");
        for (String key : List.of("research", "vault")) {
            var page = pages.getCompound(key).copy();
            if (key.equals("vault")) page.remove("grants");
            destination.put(key, page);
            pages.remove(key);
        }
        target.put("Permits", source.getCompound("Permits").copy());
        target.putLong("Generation", destinationGeneration);
        target.putLong("Revision", nextRevision);
        target.putUUID("Received", ticket);
        target.remove("Founder");
        source.put("Permits", new CompoundTag());
        source.putLong("Generation", nextGeneration);
        source.putLong("Revision", nextRevision);
        source.remove("Received");
        if (source.hasUUID("Closed")) source.putUUID("Successor", to);
        root.getCompound("Teams").put(from.toString(), source);
        root.getCompound("Teams").put(to.toString(), target);
        history.put(ticket.toString(), receipt);
        setDirty();
        return true;
    }

    /** Walk only the destination's actual receipt chain, never a name or a bare UUID. */
    boolean successor(UUID oldTeam, long oldEpoch, UUID current) {
        if (!writable() || oldTeam == null || oldEpoch <= 0 || current == null) return false;
        var history = root.getCompound("Transfers");
        var entry = team(current);
        if (!entry.hasUUID("Received") || entry.contains("Closed")) return false;
        long epoch = entry.getLong("Generation");
        UUID ticket = entry.getUUID("Received");
        for (int left = history.size(); left > 0; left--) {
            var receipt = history.getCompound(ticket.toString());
            if (!receipt.hasUUID("From") || !receipt.hasUUID("To") || !receipt.getUUID("To").equals(current)
                    || receipt.getLong("ToGeneration") != epoch || receipt.getLong("At") <= 0
                    || receipt.getLong("At") > checkpoint()) return false;
            current = receipt.getUUID("From");
            epoch = receipt.getLong("FromGeneration");
            if (oldTeam.equals(current) && oldEpoch == epoch) return true;
            if (!receipt.hasUUID("Previous")) return false;
            ticket = receipt.getUUID("Previous");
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

    boolean accepts(UUID manager) {
        if (!writable()) return false;
        if (!root.contains("Manager")) {
            root.putUUID("Manager", manager);
            setDirty();
        }
        return root.hasUUID("Manager") && manager.equals(root.getUUID("Manager"));
    }

    boolean bind(UUID manager, UUID id, UUID owner) {
        if (!accepts(manager)) return false;
        var entry = team(id);
        if (entry.contains("Closed")) return false;
        if (!entry.hasUUID("Owner") || !owner.equals(entry.getUUID("Owner"))) {
            entry.putUUID("Owner", owner);
            revise(id);
        }
        return true;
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
