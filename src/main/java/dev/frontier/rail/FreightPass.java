package dev.frontier.rail;

import dev.frontier.core.IndustryLedger;
import com.mojang.logging.LogUtils;
import dev.ftb.mods.ftbchunks.api.FTBChunksAPI;
import dev.ftb.mods.ftblibrary.math.ChunkDimPos;
import dev.frontier.grid.ClaimAccess;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.vehicle.MinecartChest;
import net.neoforged.fml.ModList;
import org.jetbrains.annotations.Nullable;

/**
 * A cart must be commissioned empty by an authorised player. Record the original
 * claim too: changing owners at both ends must not transfer a moving shipment.
 * Looking up FTB ownership at the origin requires no world or chunk load.
 */
final class FreightPass {
    private static final String KEY = "frontier:rail_pass";
    private static final boolean HAS_CHUNKS = ModList.get().isLoaded("ftbchunks");
    private static final UUID WILD = new UUID(0, 0);
    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private FreightPass() {}

    private static final class Claims {
        @Nullable static UUID owner(ServerLevel world, BlockPos pos) {
            var api = FTBChunksAPI.api();
            if (!api.isManagerLoaded()) return null;
            var claim = api.getManager().getChunk(new ChunkDimPos(world, pos));
            return claim == null ? WILD : claim.getTeamData().getTeam().getId();
        }
    }

    @Nullable private static UUID owner(ServerLevel world, BlockPos pos) {
        if (!HAS_CHUNKS) return WILD;
        try {
            return Claims.owner(world, pos);
        } catch (LinkageError | RuntimeException failure) {
            if (WARNED.compareAndSet(false, true))
                LogUtils.getLogger().error("Unable to verify rail freight owner. Leaving carts alone.", failure);
            return null;
        }
    }

    static boolean registered(MinecartChest cart) {
        return cart.getPersistentData().contains(KEY);
    }

    static boolean register(ServerLevel world, BlockPos dock, MinecartChest cart) {
        if (registered(cart) || !cart.isEmpty() || !cart.blockPosition().equals(dock.above())) return false;
        var id = owner(world, dock);
        if (id == null) return false;
        CompoundTag pass = new CompoundTag();
        pass.putUUID("Team", id);
        pass.putString("Dimension", world.dimension().location().toString());
        pass.putLong("Origin", dock.asLong());
        cart.getPersistentData().put(KEY, pass);
        return true;
    }

    static boolean accepts(ServerLevel world, BlockPos dock, MinecartChest cart) {
        var data = cart.getPersistentData();
        if (!data.contains(KEY)) return false;
        var pass = data.getCompound(KEY);
        var here = owner(world, dock);
        return pass.hasUUID("Team") && pass.contains("Origin")
            && world.dimension().location().toString().equals(pass.getString("Dimension"))
            && (pass.getUUID("Team").equals(here) || IndustryLedger.same(pass.getUUID("Team"), here))
            && ClaimAccess.sameClaim(world, dock, BlockPos.of(pass.getLong("Origin")));
    }

    // A 0.38 block/t launch takes two ticks to clear the station. This small
    // guard survives a save during departure and applies to this dock only.
    static boolean leaving(MinecartChest cart, BlockPos dock, long time) {
        var pass = cart.getPersistentData().getCompound(KEY);
        long remaining = pass.getLong("ClearBy") - time;
        return remaining > 0 && remaining <= 8 && pass.getLong("From") == dock.asLong();
    }

    static void depart(MinecartChest cart, BlockPos dock, long time) {
        var pass = cart.getPersistentData().getCompound(KEY);
        pass.putLong("From", dock.asLong());
        pass.putLong("ClearBy", time + 8);
    }
}
