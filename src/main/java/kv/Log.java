package kv;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * Changes in the order they were made. A change is safe once it is here, before it reaches a sorted table.
 *
 * <p>Each record is a checksum, a length, and the entries of one write. The checksum covers the rest of the record, so
 * a record cut short by a crash is ignored as a whole, and a write of several keys happens completely or not at all.
 */
final class Log implements Closeable {
    static final int MAX_RECORD = 64 * 1024 * 1024;
    private static final int HEADER = 8;

    private final Disk.Output file;
    private long size;

    Log(Disk disk, String name) throws IOException {
        file = disk.create(name);
    }

    /** Returns only once the change would survive a power cut. */
    void append(ByteBuffer record) throws IOException {
        size += record.remaining();
        file.append(record);
        file.sync();
    }

    long size() {
        return size;
    }

    /** One write as a record, ready to append. */
    static ByteBuffer encode(List<Entry> entries) throws IOException {
        var bytes = new ByteArrayOutputStream();
        var out = new DataOutputStream(bytes);
        out.writeInt(0); // The checksum goes here.
        out.writeInt(0); // And the length here.
        for (Entry entry : entries) {
            entry.write(out);
        }
        if (bytes.size() - HEADER > MAX_RECORD) {
            throw new IllegalArgumentException("One write can hold up to 64 MB");
        }
        var record = ByteBuffer.wrap(bytes.toByteArray());
        record.putInt(4, record.capacity() - HEADER);
        record.putInt(0, Checksum.of(record.slice(4, record.capacity() - 4)));
        return record;
    }

    /** Every complete write, oldest first. Stops at the first record that is cut short or damaged. */
    static List<Entry> replay(Disk disk, String name) throws IOException {
        var entries = new ArrayList<Entry>();
        try (var file = disk.open(name)) {
            long offset = 0;
            while (offset + HEADER <= file.size()) {
                int length = file.read(offset + 4, 4).getInt();
                if (length < 0 || length > MAX_RECORD || offset + HEADER + length > file.size()) {
                    break;
                }
                int expected = file.read(offset, 4).getInt();
                ByteBuffer rest = file.read(offset + 4, 4 + length);
                if (Checksum.of(rest) != expected) {
                    break;
                }
                rest.position(4);
                while (rest.hasRemaining()) {
                    entries.add(Entry.read(rest));
                }
                offset += HEADER + length;
            }
        }
        return entries;
    }

    @Override
    public void close() throws IOException {
        file.close();
    }
}
