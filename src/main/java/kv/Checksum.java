package kv;

import java.nio.ByteBuffer;
import java.util.zip.CRC32;

final class Checksum {
    private Checksum() {}

    static int of(ByteBuffer data) {
        var crc = new CRC32();
        crc.update(data.duplicate());
        return (int) crc.getValue();
    }

    static int of(byte[] data) {
        return of(ByteBuffer.wrap(data));
    }
}
