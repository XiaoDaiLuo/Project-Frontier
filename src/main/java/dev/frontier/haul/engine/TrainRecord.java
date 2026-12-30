package dev.frontier.haul.engine;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.zip.CRC32C;

/**
 * Length-bounded, canonical snapshots. The CRC detects damage only. A valid CRC
 * does not establish ownership, uniqueness or permission to import a line.
 */
final class TrainRecord {
    private static final int MAGIC = 0x4841554C; // HAUL
    private static final int VERSION = 1;
    private static final int LIMIT = 32_768;

    private TrainRecord() {}

    private static final class Payload extends ByteArrayOutputStream {
        Payload() { super(1024); }

        int checksum() {
            var crc = new CRC32C();
            crc.update(buf, 0, count);
            return (int) crc.getValue();
        }
    }

    static byte[] save(Train train) {
        try {
            var bytes = new Payload();
            var out = new DataOutputStream(bytes);
            out.writeInt(MAGIC);
            out.writeShort(VERSION);
            train.writeTo(out);
            out.writeInt(bytes.checksum());
            if (bytes.size() > LIMIT) throw new IllegalStateException("oversized train record");
            return bytes.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException("train record", e);
        }
    }

    static Train load(byte[] bytes) {
        Train.require(bytes != null && bytes.length > 10 && bytes.length <= LIMIT, "invalid train record length");
        int size = bytes.length - 4;
        var crc = new CRC32C();
        crc.update(bytes, 0, size);
        Train.require((int) crc.getValue() == ByteBuffer.wrap(bytes, size, 4).getInt(), "damaged train record");
        try {
            var in = new DataInputStream(new ByteArrayInputStream(bytes, 0, size));
            Train.require(in.readInt() == MAGIC && in.readUnsignedShort() == VERSION, "unknown train format");
            Train restored = Train.readFrom(in);
            Train.require(in.available() == 0, "trailing train data");
            return restored;
        } catch (IOException | ArithmeticException e) {
            throw new IllegalArgumentException("invalid train record", e);
        }
    }
}
