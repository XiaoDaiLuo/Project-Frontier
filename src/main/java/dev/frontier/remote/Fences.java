package dev.frontier.remote;

import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.attachment.AttachmentType;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.neoforged.neoforge.registries.NeoForgeRegistries;

/**
 * Non-spendable, durable ownership fences for the native <-> ledger boundary.
 * One last exchange per root. These files are never used to generate a refund
 * or to repopulate a BE. A disagreement with either side locks the address.
 */
final class Fences {
    private static final DeferredRegister<AttachmentType<?>> TYPES =
            DeferredRegister.create(NeoForgeRegistries.ATTACHMENT_TYPES,"frontier");
    private static final java.util.function.Supplier<AttachmentType<CompoundTag>> MARKS =
            TYPES.register("remote_returns",() -> AttachmentType.builder(() -> new CompoundTag())
                    .serialize(CompoundTag.CODEC).build());
    static void register(IEventBus bus) { TYPES.register(bus); }

    private final Path directory;
    private final UUID world;
    final Set<BlockPos> sealed = new HashSet<>();
    private final Map<BlockPos,UUID> current = new HashMap<>();
    private final Map<BlockPos,UUID> retired = new HashMap<>();

    Fences(Book book) {
        directory = book.server.getWorldPath(LevelResource.ROOT).resolve("data/frontier_remote");
        world = book.worldId;
        if (Files.notExists(directory)) return;
        try (var files = Files.newDirectoryStream(directory,"*.nbt")) {
            for (Path file : files) {
                var fence = NbtIo.readCompressed(file,NbtAccounter.create(16L << 20));
                var pos = BlockPos.of(fence.getLong("Base"));
                var id = fence.getUUID("Id");
                var u = book.index.get(pos);
                boolean released = fence.getBoolean("Released");
                boolean matches = released ? u == null || !u.pos.equals(pos) || u.external() :
                        u != null && u.pos.equals(pos) && u.id.equals(id);
                if (!file.equals(path(pos)) || !world.equals(fence.getUUID("World")) || !matches) {
                    sealed.add(pos);
                    for (long at : fence.getLongArray("Cells")) sealed.add(BlockPos.of(at));
                    if (u != null) book.freeze(u,"交接记录和存档对不上");
                } else if (!released) current.put(pos,id);
                else retired.put(pos,id);
            }
        } catch (IOException e) {
            throw new IllegalStateException("读不到托管的交接记录，请恢复同一时间点的备份",e);
        }
    }

    boolean confirms(Unit u) { return u.external() || u.id.equals(current.get(u.pos)); }
    // Persist the issue number in the same chunk image as the returned
    // inventory. It survives demolition/rebuild, unlike a token on the BE.
    void mark(LevelChunk chunk, Unit u) {
        chunk.getData(MARKS.get()).putUUID(Long.toString(u.pos.asLong()),u.id);
        chunk.setUnsaved(true);
    }
    boolean stale(LevelChunk chunk, BlockPos pos) {
        UUID expected = retired.get(pos);
        if (expected == null) return false;
        CompoundTag marks = chunk.getExistingDataOrNull(MARKS.get());
        String key = Long.toString(pos.asLong());
        if (marks != null && marks.hasUUID(key) && expected.equals(marks.getUUID(key))) return false;
        if (sealed.add(pos.immutable())) com.mojang.logging.LogUtils.getLogger().error(
                "Missing M4 return receipt {} at {}. Native access suspended.",expected,pos);
        return true;
    }
    private Path path(BlockPos pos) { return directory.resolve(pos.asLong()+".nbt"); }

    void write(Unit u, boolean released) {
        var fence = new CompoundTag();
        fence.putUUID("World",world);
        fence.putUUID("Team",u.team);
        fence.putUUID("Id",u.id);
        fence.putLong("Base",u.pos.asLong());
        fence.putLongArray("Cells",u.cells.keySet().stream().mapToLong(BlockPos::asLong).toArray());
        fence.putBoolean("Released",released);
        fence.put("Evidence",u.page.copy());
        Path dst = path(u.pos);
        Path pending = dst.resolveSibling(dst.getFileName()+".tmp");
        try {
            Files.createDirectories(directory);
            NbtIo.writeCompressed(fence,pending);
            try (FileChannel channel = FileChannel.open(pending,StandardOpenOption.WRITE)) { channel.force(true); }
            Files.move(pending,dst,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            if (released) {
                current.remove(u.pos);
                retired.put(u.pos,u.id);
            } else {
                retired.remove(u.pos);
                current.put(u.pos,u.id);
            }
        } catch (IOException e) {
            throw new IllegalStateException("交接记录保存失败，已停止 " + u.pos.toShortString(),e);
        }
    }
}
