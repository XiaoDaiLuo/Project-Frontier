package dev.frontier.sky;

import dev.frontier.grid.ClaimAccess;
import dev.frontier.grid.TransferAccess;
import java.util.LinkedHashMap;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.neoforged.neoforge.energy.IEnergyStorage;
import org.jetbrains.annotations.Nullable;

final class ReceiverUnit extends BlockEntity {
    private UUID project, key;
    private int index = -1;
    private long inspected = Long.MIN_VALUE;
    private boolean complete;
    boolean removing;
    private final BlockPos[] cells = new BlockPos[27];
    private final BlockPos[] chunks;
    private final BlockPos south;

    ReceiverUnit(BlockPos pos, BlockState state) {
        super(SkyReceiver.TYPE.get(), pos, state);
        var regions = new LinkedHashMap<Long, BlockPos>();
        for (int part : ReceiverBlock.USED) {
            BlockPos target = ReceiverBlock.at(pos, part);
            cells[part] = target;
            regions.putIfAbsent(ChunkPos.asLong(target), target);
        }
        chunks = regions.values().toArray(BlockPos[]::new);
        south = worldPosition.south();
    }

    void install(ReceiverLedger.Seat seat) {
        project = seat.project;
        index = seat.index;
        key = seat.key();
        inspected = Long.MIN_VALUE;
        setChanged();
    }

    @Nullable ReceiverLedger.Seat binding(ServerLevel world) {
        if (isRemoved() || removing || world != level || project == null || key == null || !world.getServer().isSameThread()
                || !world.hasChunkAt(worldPosition) || world.getBlockEntity(worldPosition) != this) return null;
        var seat = ReceiverLedger.get(world).find(project, index);
        return seat != null && seat.matches(world, worldPosition, key) ? seat : null;
    }

    void invalidateBody() { inspected = Long.MIN_VALUE; }

    @Nullable private ReceiverLedger.Seat available() {
        if (!(level instanceof ServerLevel world)) return null;
        var seat = binding(world);
        if (seat == null || !SkySite.owns(world, worldPosition, seat.owner())) return null;
        for (BlockPos cell : chunks) {
            if (!world.shouldTickBlocksAt(cell) || !world.hasChunkAt(cell)
                    || !ClaimAccess.sameClaim(world, worldPosition, cell)) return null;
        }
        long now = world.getGameTime();
        if (inspected != now) {
            inspected = now;
            complete = true;
            for (int part : ReceiverBlock.USED) {
                if (!ReceiverBlock.isPiece(world.getBlockState(cells[part]), part)) {
                    complete = false;
                    break;
                }
            }
        }
        return complete ? seat : null;
    }

    static void tick(Level level, BlockPos pos, BlockState state, ReceiverUnit unit) {
        if (!(level instanceof ServerLevel world)) return;
        var seat = unit.available();
        boolean online = seat != null;
        if (state.getValue(BlockStateProperties.LIT) != online) {
            world.setBlock(pos, state.setValue(BlockStateProperties.LIT, online),
                Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE);
        }
        if (online) unit.push(world, seat, false);
    }

    void topUp(ServerLevel world) {
        var seat = available();
        if (seat != null) push(world, seat, true);
    }

    private void push(ServerLevel world, ReceiverLedger.Seat seat, boolean afterWires) {
        if (!world.shouldTickBlocksAt(south) || !world.hasChunkAt(south)
                || !ClaimAccess.sameClaim(world, worldPosition, south)) return;
        var target = SkyPort.sink(world, south, Direction.NORTH);
        if (target == null || !target.canReceive()) return;
        if (!afterWires && SkyReserve.defer(world, this, south)) return;
        int offered = seat.draw(world, SkyReceiver.OUTPUT, false);
        if (offered == 0) return;
        int accepted = 0;
        try {
            accepted = Math.clamp(target.receiveEnergy(offered, false), 0, offered);
        } finally {
            seat.refund(offered - accepted);
        }
    }

    @Nullable IEnergyStorage connection(@Nullable Direction side) {
        return side == Direction.SOUTH || side == Direction.DOWN ? TransferAccess.power(this, side, power) : null;
    }

    private final IEnergyStorage power = new IEnergyStorage() {
        @Override public int receiveEnergy(int amount, boolean simulate) { return 0; }
        @Override public boolean canReceive() { return false; }
        @Override public boolean canExtract() { return available() != null; }
        @Override public int extractEnergy(int amount, boolean simulate) {
            if (amount <= 0 || !(level instanceof ServerLevel world)) return 0;
            var seat = available();
            return seat == null ? 0 : seat.draw(world, amount, simulate);
        }
        @Override public int getEnergyStored() { return extractEnergy(SkyReceiver.OUTPUT, true); }
        @Override public int getMaxEnergyStored() { return available() == null ? 0 : SkyReceiver.OUTPUT; }
    };

    @Override public boolean onlyOpCanSetNbt() { return true; }

    @Override protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        if (project == null || key == null) return;
        tag.putUUID("Project", project);
        tag.putInt("Index", index);
        tag.putUUID("Key", key);
    }

    @Override protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        project = key = null;
        index = -1;
        invalidateBody();
        if (tag.hasUUID("Project") && tag.hasUUID("Key") && tag.contains("Index", Tag.TAG_INT)
                && ReceiverLedger.valid(tag.getInt("Index"))) {
            project = tag.getUUID("Project");
            key = tag.getUUID("Key");
            index = tag.getInt("Index");
        }
    }
}
