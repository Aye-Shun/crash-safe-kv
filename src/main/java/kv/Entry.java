package kv;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/** A key and its value. A null value records that the key was deleted. */
public record Entry(String key, String value) {
    private static final int DELETED = -1;

    boolean deleted() {
        return value == null;
    }

    void write(DataOutputStream out) throws IOException {
        byte[] keyBytes = key.getBytes(StandardCharsets.UTF_8);
        out.writeInt(keyBytes.length);
        if (deleted()) {
            out.writeInt(DELETED);
            out.write(keyBytes);
        } else {
            byte[] valueBytes = value.getBytes(StandardCharsets.UTF_8);
            out.writeInt(valueBytes.length);
            out.write(keyBytes);
            out.write(valueBytes);
        }
    }

    /** Only call this on bytes whose checksum has been checked. */
    static Entry read(ByteBuffer in) {
        int keyLength = in.getInt();
        int valueLength = in.getInt();
        String key = readString(in, keyLength);
        return new Entry(key, valueLength == DELETED ? null : readString(in, valueLength));
    }

    static String readString(ByteBuffer in, int length) {
        byte[] bytes = new byte[length];
        in.get(bytes);
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
