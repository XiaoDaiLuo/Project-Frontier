package dev.frontier.grid;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.zip.CRC32;

/**
 * One durable fence per real inventory change. The same random receipt must
 * be the last one in the player's saved inventory, the industrial ledger and
 * this append-only file. Never replay a release after an uncertain save.
 * The file holds no spendable balance, only evidence for recovery.
 */
final class WireJournal {
    private static final int BODY = 16 * 3 + 1, SIZE = BODY + Integer.BYTES;
    private final Path path;
    private final Map<UUID, UUID> last = new HashMap<>();
    private final Set<UUID> released = new HashSet<>();
    private boolean failed;

    WireJournal(Path path) throws IOException {
        this.path = path;
        if (!Files.exists(path)) return;
        try (var input = FileChannel.open(path, StandardOpenOption.READ)) {
            ByteBuffer entry = ByteBuffer.allocate(SIZE);
            while (input.position() < input.size()) {
                entry.clear();
                while (entry.hasRemaining()) {
                    if (input.read(entry) < 0) throw new IOException("Incomplete wiring receipt");
                }
                entry.flip();
                if (entry.getInt(BODY) != crc(entry)) throw new IOException("Damaged wiring receipt");
                last.put(new UUID(entry.getLong(), entry.getLong()), new UUID(entry.getLong(), entry.getLong()));
                UUID span = new UUID(entry.getLong(), entry.getLong());
                if (entry.get() != 0 && !released.add(span)) throw new IOException("Duplicate wiring release");
            }
        }
    }

    private static int crc(ByteBuffer entry) {
        CRC32 sum = new CRC32();
        sum.update(entry.array(), 0, BODY);
        return (int)sum.getValue();
    }

    boolean matches(UUID player, UUID inventory, UUID ledger) {
        return !failed && java.util.Objects.equals(last.get(player), ledger)
            && java.util.Objects.equals(inventory, ledger);
    }

    boolean issued(UUID span) { return released.contains(span); }

    UUID fence(UUID player, UUID span, boolean release) throws IOException {
        if (failed) throw new IOException("Wiring journal unavailable");
        if (issued(span)) throw new IOException("Wire already released");
        UUID receipt = UUID.randomUUID();
        ByteBuffer entry = ByteBuffer.allocate(SIZE);
        for (UUID id : new UUID[]{player, receipt, span}) {
            entry.putLong(id.getMostSignificantBits()).putLong(id.getLeastSignificantBits());
        }
        entry.put((byte)(release ? 1 : 0)).putInt(crc(entry)).flip();
        try (var out = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
            while (entry.hasRemaining()) out.write(entry);
            out.force(true);
        } catch (IOException error) {
            failed = true;
            throw error;
        }
        last.put(player, receipt);
        if (release) released.add(span);
        return receipt;
    }
}
