package dev.frontier.bridge;

import dev.frontier.core.IndustryLedger;
import dev.frontier.grid.ClaimAccess;
import dev.frontier.vault.Vault;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.util.FakePlayer;

/** One construction action. A line is one action, a blueprint is one per new block or machine. */
public final class BuildSupply {
    private BuildSupply() {}

    private static boolean matches(ItemStack stack, Item item) {
        return !stack.isEmpty() && stack.is(item) && stack.getComponentsPatch().isEmpty();
    }

    public static int available(Player player, Item item) {
        if (player.hasInfiniteMaterials()) return Integer.MAX_VALUE;
        if (Vault.source(player) != 0) return Vault.buildAvailable(player, item);
        ItemStack hand = player.getOffhandItem();
        int count = matches(hand, item) ? hand.getCount() : 0;
        for (ItemStack stack : player.getInventory().items)
            if (matches(stack, item)) count += stack.getCount();
        return count;
    }

    public static Hold reserve(ServerPlayer player, Item item, int count, Iterable<BlockPos> footprint) {
        return reserve(player, item, count, footprint, player.hasInfiniteMaterials() ? 0 : Vault.source(player));
    }

    static Hold reserve(ServerPlayer player, Item item, int count, Iterable<BlockPos> footprint, int source) {
        if (count < 1 || count > 96 || !player.serverLevel().getServer().isSameThread()
                || player instanceof FakePlayer || player.isSpectator() || !player.isAlive()) return null;
        var positions = new ArrayList<BlockPos>();
        for (BlockPos pos : footprint) positions.add(pos.immutable());
        if (positions.size() < count) return null;
        if (source < 0 || source > 2 || (source != 0 && player.hasInfiniteMaterials())) return null;
        UUID team = source == 0 ? null : IndustryLedger.team(player);
        Hold hold = new Hold(player, item, count, positions, source, team);
        if (!hold.allowed()) return null;
        if (source == 0) return available(player, item) >= count ? hold : null;
        if (source == 2) {
            hold.claims = hold.publicClaims();
            if (hold.claims == null) return null;
        }
        hold.reserved = Vault.reserve(player, source, item, count, "build");
        return hold.reserved == null ? null : hold;
    }

    public static final class Hold implements AutoCloseable {
        private record Claim(UUID owner, long epoch) {}

        private final ServerPlayer player;
        private final ServerLevel level;
        private final long tick;
        private final Item item;
        private final int count, source;
        private final List<BlockPos> footprint;
        private final UUID team;
        private final long generation;
        private final boolean creative;
        private final ItemStack tool, sample;
        private Map<Long, Claim> claims;
        private Vault.Hold reserved;
        private boolean closed;

        private Hold(ServerPlayer player, Item item, int count, List<BlockPos> footprint, int source, UUID team) {
            this.player = player;
            this.level = player.serverLevel();
            this.tick = level.getGameTime();
            this.item = item;
            this.count = count;
            this.footprint = footprint;
            this.source = source;
            this.team = team;
            this.generation = team == null ? 0 : IndustryLedger.epoch(level.getServer(),team);
            this.creative = player.hasInfiniteMaterials();
            this.tool = player.getMainHandItem().copy();
            this.sample = player.getOffhandItem().copy();
        }

        private boolean allowed() {
            if (player.level() != level || level.getGameTime() != tick || !player.isAlive()
                    || player.isSpectator() || player.hasInfiniteMaterials() != creative
                    || !ItemStack.isSameItemSameComponents(tool, player.getMainHandItem())
                    || (!creative && source != Vault.source(player))) return false;
            if (source != 0 && (team == null || !IndustryLedger.member(player, team)
                    || generation != IndustryLedger.epoch(level.getServer(),team)
                    || !ItemStack.matches(sample,player.getOffhandItem()))) return false;
            if (source == 2 && level.dimension() != Level.OVERWORLD) return false;
            for (BlockPos pos : footprint) {
                if (source == 2 && !loaded(pos)) return false;
                if (!ClaimAccess.canEdit(player, pos)) return false;
                if (source != 0 && !level.shouldTickBlocksAt(pos)) return false;
                if (source == 1 && IndustryLedger.UNKNOWN_CLAIM.equals(IndustryLedger.claim(level, pos))) return false;
            }
            return true;
        }

        // A ticket alone does not mean the full chunk is available for inspection.
        private boolean loaded(BlockPos pos) {
            return level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
        }

        // The owner can leave and return during a single placement event. Bind the
        // whole footprint, including already-matched cells, to its claim epochs.
        private Map<Long, Claim> publicClaims() {
            var snapshot = new HashMap<Long, Claim>();
            for (BlockPos pos : footprint) {
                long key = ChunkPos.asLong(pos);
                if (snapshot.containsKey(key)) continue;
                if (!loaded(pos)) return null;
                UUID owner = IndustryLedger.claim(level, pos);
                if (!team.equals(owner) || IndustryLedger.UNKNOWN_CLAIM.equals(owner)) return null;
                long epoch = IndustryLedger.claimEpoch(level, pos);
                if (epoch <= 0) return null;
                snapshot.put(key, new Claim(owner, epoch));
            }
            return snapshot;
        }

        /** Called after the placement event, while all world changes are still reversible. */
        public boolean commit() {
            if (closed || !level.getServer().isSameThread() || !allowed()) return false;
            if (source == 0) {
                if (!creative && !payInventory()) return false;
            } else {
                // Vault.source in allowed() rechecks the live session, team revision,
                // ACL and CONSTRUCT permission. Keep the original lock throughout.
                if (reserved == null || !reserved.owner().equals(source == 1 ? player.getUUID() : team)) return false;
                if (source == 2 && !claims.equals(publicClaims())) return false;
                reserved.commit();
            }
            closed = true;
            return true;
        }

        private boolean payInventory() {
            // Collect after events, then shrink with no calls into the world in between.
            var stacks = new ArrayList<ItemStack>();
            int left = count;
            for (ItemStack stack : player.getInventory().items) {
                if (!matches(stack, item)) continue;
                stacks.add(stack);
                if ((left -= stack.getCount()) <= 0) break;
            }
            if (left > 0) {
                ItemStack hand = player.getOffhandItem();
                if (!matches(hand, item) || hand.getCount() < left) return false;
                stacks.add(hand);
            }
            left = count;
            for (ItemStack stack : stacks) {
                int use = Math.min(left, stack.getCount());
                stack.shrink(use);
                left -= use;
            }
            return true;
        }

        /** A failed world rollback must never release the corresponding warehouse stock. */
        public void freeze() {
            if (!closed && reserved != null) reserved.freeze();
            closed = true;
        }

        @Override public void close() {
            if (!closed && reserved != null) reserved.cancel();
            closed = true;
        }
    }
}
