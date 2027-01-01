package dev.frontier.grid;

import com.mojang.logging.LogUtils;
import dev.frontier.core.IndustryLedger;
import dev.frontier.vault.Vault;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.jetbrains.annotations.Nullable;

/** One receipt per undirected span. Only this book can create a refund.
 * The two block entities carry mirror IDs, never the payer or a spendable balance. */
final class WireBook {
    static final int FREE = -1, BAG = 0, PRIVATE = 1, TEAM = 2;
    private static final String RECEIPT = "frontier:wire_receipt";
    private final MinecraftServer server;
    private final CompoundTag active, owed, heads, closed;
    private final Map<End, Map<BlockPos, UUID>> index = new HashMap<>();
    private record Account(UUID owner, int source) {}
    private final Map<Account, Set<UUID>> waiting = new HashMap<>();
    private final Set<End> disputed = new LinkedHashSet<>();
    private WireJournal journal;
    private boolean busy;
    private long topology;

    private record End(String dimension, BlockPos pos) {}
    private static End end(WireNode node) {
        return new End(node.getLevel().dimension().location().toString(), node.getBlockPos());
    }

    WireBook(MinecraftServer server, CompoundTag root) {
        this.server = server;
        active = Wiring.section(root, "Active");
        owed = Wiring.section(root, "Pending");
        heads = Wiring.section(root, "Receipts");
        closed = Wiring.section(root, "Closed");
        try {
            journal = new WireJournal(server.getWorldPath(LevelResource.ROOT).resolve("data/frontier_wire.receipts"));
        } catch (IOException error) {
            LogUtils.getLogger().error("Cannot verify wiring receipts, disabling inventory handoff", error);
        }
        for (String id : active.getAllKeys()) {
            CompoundTag span = active.getCompound(id);
            try {
                if (closed.contains(id) || owed.contains(id) || !validPayment(span)
                        || journal != null && journal.issued(UUID.fromString(id)))
                    throw new IllegalArgumentException("Contradictory wire receipt");
                index(UUID.fromString(id), span);
            } catch (IllegalArgumentException | IllegalStateException error) {
                disputed.add(new End(span.getString("Dimension"), BlockPos.of(span.getLong("A"))));
                disputed.add(new End(span.getString("Dimension"), BlockPos.of(span.getLong("B"))));
                LogUtils.getLogger().error("Sealed inconsistent wire record {}", id, error);
            }
        }
        for (String id : owed.getAllKeys()) {
            CompoundTag span = owed.getCompound(id);
            try {
                if (active.contains(id) || !closed.contains(id) || !validPayment(span)
                        || span.getInt("Source") == FREE || span.getInt("Source") != closed.getInt(id))
                    throw new IllegalArgumentException("Contradictory wire refund");
                Account owner = new Account(span.getUUID("Owner"), span.getInt("Source"));
                waiting.computeIfAbsent(owner, k -> new LinkedHashSet<>()).add(UUID.fromString(id));
            } catch (IllegalArgumentException error) {
                LogUtils.getLogger().error("Sealed inconsistent wire refund {}", id, error);
            }
        }
    }

    static Item wire() {
        return BuiltInRegistries.ITEM.get(Grid.id("wire"));
    }

    private static boolean validPayment(CompoundTag span) {
        if (!span.contains("Source", net.minecraft.nbt.Tag.TAG_INT)) return false;
        return switch (span.getInt("Source")) {
            case FREE -> !span.contains("Owner") && !span.contains("Account");
            case BAG -> span.hasUUID("Owner") && !span.contains("Account");
            case PRIVATE, TEAM -> span.hasUUID("Owner") && span.hasUUID("Account");
            default -> false;
        };
    }

    static int source(Player player) {
        return player.isCreative() ? FREE : Vault.source(player);
    }

    static int available(Player player, int source) {
        if (source == FREE) return 0;
        if (source != BAG) return Vault.buildAvailable(player, wire());
        int count = 0;
        for (ItemStack stack : player.getInventory().items) if (plain(stack)) count += stack.getCount();
        return count;
    }

    static Component cost(Player player) {
        int source = source(player);
        return source == FREE ? Wiring.text("creative") :
            Wiring.text("cost", Wiring.text("source." + source), available(player, source));
    }

    private static boolean plain(ItemStack stack) {
        return stack.is(wire()) && stack.getComponentsPatch().isEmpty() && !stack.isEmpty();
    }

    private static int slot(ServerPlayer player, boolean receive) {
        var items = player.getInventory().items;
        int empty = -1;
        for (int i = 0; i < items.size(); i++) {
            ItemStack stack = items.get(i);
            if (plain(stack) && (!receive || stack.getCount() < stack.getMaxStackSize())) return i;
            if (receive && empty < 0 && stack.isEmpty()) empty = i;
        }
        return empty;
    }

    private static UUID receipt(CompoundTag tag, String key) {
        return tag.hasUUID(key) ? tag.getUUID(key) : null;
    }

    /** Direct main-inventory slot only. No cursor, equipment, creative voiding, dropping or pickup hooks. */
    private boolean moveBag(ServerPlayer player, UUID span, int slot, boolean release) {
        UUID id = player.getUUID();
        var data = player.getPersistentData();
        CompoundTag retained = data.getCompound(Player.PERSISTED_NBT_TAG);
        if (journal == null || !journal.matches(id, receipt(retained, RECEIPT), receipt(heads, id.toString()))) {
            player.sendSystemMessage(Wiring.text("audit"));
            return false;
        }
        UUID mark;
        try {
            mark = journal.fence(id, span, release);
        } catch (IOException error) {
            LogUtils.getLogger().error("Could not seal wire receipt {}", span, error);
            return false;
        }
        var inventory = player.getInventory();
        ItemStack current = inventory.items.get(slot);
        if (release && current.isEmpty()) inventory.items.set(slot, new ItemStack(wire()));
        else if (release) current.grow(1);
        else current.shrink(1);
        inventory.setChanged();
        retained.putUUID(RECEIPT, mark);
        data.put(Player.PERSISTED_NBT_TAG, retained);
        heads.putUUID(id.toString(), mark);
        IndustryLedger.dirty(server);
        return true;
    }

    private static CompoundTag span(WireNode a, WireNode b, int source) {
        CompoundTag tag = new CompoundTag();
        tag.putString("Dimension", end(a).dimension);
        tag.putLong("A", a.getBlockPos().asLong());
        tag.putLong("B", b.getBlockPos().asLong());
        tag.putUUID("BaseA", a.placement);
        tag.putUUID("BaseB", b.placement);
        tag.putInt("Source", source);
        return tag;
    }

    private void index(UUID id, CompoundTag tag) {
        String dimension = tag.getString("Dimension");
        BlockPos a = BlockPos.of(tag.getLong("A")), b = BlockPos.of(tag.getLong("B"));
        if (dimension.isBlank() || !tag.contains("A") || !tag.contains("B") || a.equals(b) || a.distSqr(b) > 4096
                || !tag.hasUUID("BaseA") || !tag.hasUUID("BaseB")
                || index.computeIfAbsent(new End(dimension, a), k -> new HashMap<>()).putIfAbsent(b, id) != null
                || index.computeIfAbsent(new End(dimension, b), k -> new HashMap<>()).putIfAbsent(a, id) != null) {
            throw new IllegalStateException("Conflicting wire span " + id);
        }
    }

    @Nullable UUID id(WireNode a, BlockPos b) {
        Map<BlockPos, UUID> spans = index.get(end(a));
        return spans == null ? null : spans.get(b);
    }

    long topology() { return topology; }

    /** The authoritative paid (or verified legacy) edges. The caller only iterates this view. */
    Map<BlockPos, UUID> leads(String dimension, BlockPos pos) {
        return index.getOrDefault(new End(dimension, pos), Map.of());
    }

    /** Before placement stamps, a wild span's payment may be its only surviving ownership evidence. */
    @Nullable UUID payer(WireNode node) {
        for (var edge : node.serials.entrySet()) {
            if (!matches(edge.getValue(), node, edge.getKey())) continue;
            CompoundTag span = active.getCompound(edge.getValue().toString());
            if (span.hasUUID("Owner")) return span.getUUID("Owner");
        }
        return null;
    }

    boolean matches(UUID id, String dimension, BlockPos a, UUID placement, BlockPos b) {
        if (id == null || disputed.contains(new End(dimension, a))) return false;
        CompoundTag tag = active.getCompound(id.toString());
        if (!dimension.equals(tag.getString("Dimension"))) return false;
        boolean first = tag.getLong("A") == a.asLong();
        return tag.getLong(first ? "A" : "B") == a.asLong() && tag.getLong(first ? "B" : "A") == b.asLong()
            && placement.equals(receipt(tag, first ? "BaseA" : "BaseB"));
    }

    boolean matches(UUID id, WireNode a, BlockPos b) {
        return matches(id, end(a).dimension, a.getBlockPos(), a.placement, b);
    }

    boolean connected(WireNode a, WireNode b) {
        if (!disputed.isEmpty() && (disputed.contains(end(a)) || disputed.contains(end(b)))) return false;
        BlockPos pa = a.getBlockPos(), pb = b.getBlockPos();
        if (!a.links.contains(pb) || !b.links.contains(pa) || !WireNode.within(a, b)) return false;
        UUID id = id(a, pb);
        if (!Objects.equals(id, a.serials.get(pb)) || !Objects.equals(id, b.serials.get(pa))) return false;
        return id == null || matches(id, a, pb) && matches(id, b, pa);
    }

    /** Only restore a missing mirror when both placements and the surviving serial agree. */
    boolean repair(WireNode a, WireNode b) {
        BlockPos pa = a.getBlockPos(), pb = b.getBlockPos();
        UUID id = id(a, pb);
        if (!matches(id, a, pb) || !matches(id, b, pa) || !WireNode.within(a, b)) return false;
        boolean left = a.links.contains(pb), right = b.links.contains(pa);
        if (left == right || left && !id.equals(a.serials.get(pb)) || right && !id.equals(b.serials.get(pa))) return false;
        WireNode missing = left ? b : a;
        if (missing.links.size() >= missing.kind.maxLinks()) return false;
        missing.attach(left ? pa : pb, id);
        missing.changed();
        topology++;
        return true;
    }

    /** A closed ID cannot be revived by a late chunk save, nor may it erase a replacement. */
    void reconcile(WireNode node) {
        if (node.serials.isEmpty()) return;
        for (var entry : new ArrayList<>(node.serials.entrySet())) {
            // A missing account is not proof of a cut. Keep unproven
            // mirrors inert until the original book can be reconciled.
            if (closed.contains(entry.getValue().toString()) && !active.contains(entry.getValue().toString())) {
                node.detach(entry.getKey(), entry.getValue());
                node.changed();
            }
        }
    }

    /** Upgrade an already reciprocal legacy pair. No materials or refund rights. */
    UUID identify(WireNode a, WireNode b) {
        UUID id = id(a, b.getBlockPos());
        if (id != null) return id;
        if (!connected(a, b)) throw new IllegalStateException("Unconfirmed legacy span");
        id = UUID.randomUUID();
        commit(a, b, id, span(a, b, FREE));
        return id;
    }

    private void commit(WireNode a, WireNode b, UUID id, CompoundTag tag) {
        active.put(id.toString(), tag);
        index(id, tag);
        topology++;
        a.attach(b.getBlockPos(), id);
        b.attach(a.getBlockPos(), id);
        IndustryLedger.dirty(server);
        a.changed();
        b.changed();
    }

    /** No client quantities. Reservations and mirror writes run in the same serialized server action. */
    @Nullable Component join(ServerPlayer player, WireNode a, WireNode b, int source) {
        ServerLevel level = player.serverLevel();
        if (busy || a == b || a.getLevel() != level || b.getLevel() != level
                || a.isRemoved() || b.isRemoved() || !WireNode.within(a, b)
                || a.links.size() >= a.kind.maxLinks() || b.links.size() >= b.kind.maxLinks()
                || disputed.contains(end(a)) || disputed.contains(end(b))
                || id(a, b.getBlockPos()) != null || a.links.contains(b.getBlockPos()) || b.links.contains(a.getBlockPos()))
            return Wiring.text("conflict");
        if (source != source(player) || source < FREE || source > TEAM) return Wiring.text("changed");
        if (!a.canModify(player) || !b.canModify(player)) return Wiring.text("team_land");
        if (level.dimension() == Level.OVERWORLD) {
            TowerNetwork network = Wiring.get(level).network;
            if (!network.mayJoin(level, a) || !network.mayJoin(level, b)) return Wiring.text("conflict");
        }
        busy = true;
        try {
            UUID id = UUID.randomUUID();
            CompoundTag payment = span(a, b, source);
            if (source == BAG) {
                int from = slot(player, false);
                if (from < 0) return Wiring.text("short", cost(player));
                payment.putUUID("Owner", player.getUUID());
                if (!moveBag(player, id, from, false)) return Wiring.text("audit");
            } else if (source != FREE) {
                try (Vault.Hold hold = Vault.reserve(player, source, wire(), 1, "build")) {
                    if (hold == null) return Wiring.text("short", cost(player));
                    payment.putUUID("Owner", hold.owner());
                    payment.putUUID("Account", hold.accountId());
                    hold.commit();
                }
            }
            commit(a, b, id, payment);
            if (level.dimension() == Level.OVERWORLD)
                Wiring.get(level).network.linked(level, a, b, player.getUUID());
            return null;
        } finally {
            busy = false;
        }
    }

    private void unindex(End key, BlockPos b) {
        var map = index.get(key);
        map.remove(b);
        if (map.isEmpty()) index.remove(key);
    }

    /** Remove the active right first. Re-entry and the second tower half see no payable line. */
    private void retire(UUID id) {
        String key = id.toString();
        if (!active.contains(key)) return;
        CompoundTag tag = active.getCompound(key);
        String dim = tag.getString("Dimension");
        BlockPos a = BlockPos.of(tag.getLong("A")), b = BlockPos.of(tag.getLong("B"));
        unindex(new End(dim, a), b);
        unindex(new End(dim, b), a);
        active.remove(key);
        topology++;
        // A stale peer or an older copy of its chunk may reappear years
        // later. This tombstone never carries a second issuance right.
        closed.putInt(key, tag.getInt("Source"));
        IndustryLedger.dirty(server);
        if (tag.getInt("Source") == FREE) return;
        UUID owner = tag.getUUID("Owner");
        owed.put(key, tag);
        waiting.computeIfAbsent(new Account(owner, tag.getInt("Source")), k -> new LinkedHashSet<>()).add(id);
        if (!refund(id, tag)) {
            if (tag.getInt("Source") == TEAM) {
                for (ServerPlayer member : server.getPlayerList().getPlayers())
                    if (IndustryLedger.manager(member, owner)) member.sendSystemMessage(Wiring.text("pending"));
            } else {
                var payer = server.getPlayerList().getPlayer(owner);
                if (payer != null) payer.sendSystemMessage(Wiring.text("pending"));
            }
        }
    }

    private boolean refund(UUID id, CompoundTag tag) {
        if (busy || tag.getBoolean("Review")) return false;
        int source = tag.getInt("Source");
        UUID owner = tag.getUUID("Owner");
        busy = true;
        try {
            if (source == BAG) {
                if (journal == null || journal.issued(id)) return false;
                var player = server.getPlayerList().getPlayer(owner);
                if (player == null || !player.isAlive() || player.hasDisconnected() || player.isCreative()
                        || player.isSpectator()) return false;
                int to = slot(player, true);
                if (to < 0 || !moveBag(player, id, to, true)) return false;
            } else if ((source != PRIVATE && source != TEAM) || !tag.hasUUID("Account")
                    || !Vault.refund(server, source, owner, tag.getUUID("Account"), wire(), 1)) return false;
            owed.remove(id.toString());
            Account account = new Account(owner, source);
            Set<UUID> remaining = waiting.get(account);
            remaining.remove(id);
            if (remaining.isEmpty()) waiting.remove(account);
            IndustryLedger.dirty(server);
            return true;
        } catch (RuntimeException error) {
            tag.putBoolean("Review", true);
            IndustryLedger.dirty(server);
            LogUtils.getLogger().error("Quarantined uncertain wire refund {}", id, error);
            return false;
        } finally {
            busy = false;
        }
    }

    Component collect(ServerPlayer player) {
        int paid = 0, pending = 0;
        UUID team = IndustryLedger.team(player);
        for (int source = BAG; source <= TEAM; source++) {
            // Wire bought by an earlier team of the same people is owed to the team they form now.
            for (Account owner : List.copyOf(waiting.keySet())) {
                if (owner.source() != source || (source == TEAM ? !IndustryLedger.same(owner.owner(), team)
                        : !owner.owner().equals(player.getUUID()))) continue;
                Set<UUID> ids = waiting.get(owner);
                for (UUID id : ids.stream().limit(64).toList()) {
                    CompoundTag tag = owed.getCompound(id.toString());
                    if (refund(id, tag)) paid++;
                }
                pending += ids.size();
            }
        }
        return Wiring.text("collected", paid, pending);
    }

    void cut(WireNode a, WireNode b) {
        UUID id = id(a, b.getBlockPos());
        a.detach(b.getBlockPos(), id);
        b.detach(a.getBlockPos(), id);
        if (id != null) retire(id);
        a.changed();
        b.changed();
    }

    void dismantle(ServerLevel level, WireNode node) {
        if (disputed.contains(end(node))) return;
        BlockPos pos = node.getBlockPos();
        Set<BlockPos> destinations = new LinkedHashSet<>(node.links);
        var recorded = index.get(end(node));
        if (recorded != null) destinations.addAll(recorded.keySet());
        for (BlockPos dest : destinations) {
            UUID id = id(node, dest);
            if (id != null && !matches(id, node, dest)) continue;
            WireNode other = WireNode.nodeAt(level, dest);
            if (!Objects.equals(node.serials.get(dest), id)) {
                if (id == null || node.links.contains(dest) || other == null
                        || !id.equals(other.serials.get(pos)) || !matches(id, other, pos)) continue;
            }
            if (other != null && other.detach(pos, id)) other.changed();
            if (id != null) retire(id);
        }
        node.links.clear();
        node.serials.clear();
    }
}
