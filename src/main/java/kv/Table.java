package kv;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * A sorted file that never changes once written.
 *
 * <pre>
 * blocks    entries in key order, about 4 KB each, and a checksum per block
 * index     where each block starts and its first key, then the Bloom filter
 * footer    where the index is, and checksums of the index and of the footer itself
 * </pre>
 *
 * The index and filter stay in memory. Finding a key is a binary search of the index, then one block read.
 */
final class Table implements Closeable {
    private static final int BLOCK = 4096;
    private static final int FOOTER = 8 + 4 + 4 + 4;

    private final String name;
    private final Disk.Input file;
    private final long size;
    private final List<String> firstKeys = new ArrayList<>();
    private final List<Long> offsets = new ArrayList<>(); // One more than there are blocks: the end of the last.
    private final Bloom bloom;
    private long blocksRead;

    Table(Disk disk, String name) throws IOException {
        this.name = name;
        file = disk.open(name);
        try {
            size = file.size();
            if (size < FOOTER) {
                throw new CorruptDataException(name + " is shorter than it should be");
            }
            ByteBuffer footer = file.read(size - FOOTER, FOOTER);
            if (Checksum.of(footer.slice(0, FOOTER - 4)) != footer.getInt(FOOTER - 4)) {
                throw new CorruptDataException(name + " has a damaged footer");
            }
            long indexOffset = footer.getLong();
            ByteBuffer index = file.read(indexOffset, footer.getInt());
            if (Checksum.of(index) != footer.getInt()) {
                throw new CorruptDataException(name + " has a damaged index");
            }
            int blocks = index.getInt();
            for (int i = 0; i < blocks; i++) {
                offsets.add(index.getLong());
                firstKeys.add(Entry.readString(index, index.getInt()));
            }
            offsets.add(indexOffset);
            bloom = Bloom.read(index, index.getInt());
        } catch (IOException | RuntimeException problem) {
            file.close();
            throw problem;
        }
    }

    /** Writes entries, which must be in key order, and syncs them. The file's name still needs a folder sync. */
    static void write(Disk disk, String name, Source entries) throws IOException {
        try (var file = disk.create(name)) {
            var index = new ByteArrayOutputStream();
            var indexOut = new DataOutputStream(index);
            var block = new ByteArrayOutputStream();
            var blockOut = new DataOutputStream(block);
            long offset = 0;
            int blocks = 0;
            long[] hashes = new long[1024];
            int count = 0;

            Entry entry = entries.next();
            while (entry != null) {
                if (block.size() == 0) {
                    byte[] key = entry.key().getBytes(StandardCharsets.UTF_8);
                    indexOut.writeLong(offset);
                    indexOut.writeInt(key.length);
                    indexOut.write(key);
                    blocks++;
                }
                entry.write(blockOut);
                if (count == hashes.length) {
                    hashes = Arrays.copyOf(hashes, count * 2);
                }
                hashes[count++] = Bloom.hash(entry.key());

                entry = entries.next();
                if (block.size() >= BLOCK || entry == null) {
                    blockOut.writeInt(Checksum.of(block.toByteArray()));
                    file.append(ByteBuffer.wrap(block.toByteArray()));
                    offset += block.size();
                    block.reset();
                }
            }

            long[] words = Bloom.of(hashes, count).words();
            indexOut.writeInt(words.length);
            for (long word : words) {
                indexOut.writeLong(word);
            }
            var indexBytes = ByteBuffer.allocate(4 + index.size()).putInt(blocks).put(index.toByteArray()).flip();
            var footer = ByteBuffer.allocate(FOOTER).putLong(offset).putInt(indexBytes.remaining()).putInt(Checksum.of(indexBytes));
            footer.putInt(Checksum.of(footer.slice(0, FOOTER - 4))).flip();
            file.append(indexBytes);
            file.append(footer);
            file.sync();
        }
    }

    /** The entry for a key, which may say it was deleted, or null if this table has never heard of it. */
    Entry find(String key, long hash) throws IOException {
        if (!bloom.mayContain(hash)) {
            return null;
        }
        int block = blockFor(key);
        if (block < 0) {
            return null;
        }
        ByteBuffer entries = readBlock(block);
        while (entries.hasRemaining()) {
            Entry entry = Entry.read(entries);
            int order = entry.key().compareTo(key);
            if (order == 0) {
                return entry;
            }
            if (order > 0) {
                return null;
            }
        }
        return null;
    }

    /** The last block whose first key isn't after this one, or -1. */
    private int blockFor(String key) {
        int found = Collections.binarySearch(firstKeys, key);
        return found >= 0 ? found : -found - 2;
    }

    private ByteBuffer readBlock(int block) throws IOException {
        blocksRead++;
        long start = offsets.get(block);
        ByteBuffer data = file.read(start, (int) (offsets.get(block + 1) - start));
        int end = data.limit() - 4;
        if (Checksum.of(data.slice(0, end)) != data.getInt(end)) {
            throw new CorruptDataException(name + " has a damaged block at byte " + start);
        }
        return data.limit(end);
    }

    /** Every entry from a key onward, in order, holding one block in memory at a time. */
    Source from(String key) {
        return new Source() {
            private int block = Math.max(0, blockFor(key));
            private ByteBuffer entries = ByteBuffer.allocate(0);

            @Override
            public Entry next() throws IOException {
                while (true) {
                    while (entries.hasRemaining()) {
                        Entry entry = Entry.read(entries);
                        if (entry.key().compareTo(key) >= 0) {
                            return entry;
                        }
                    }
                    if (block == firstKeys.size()) {
                        return null;
                    }
                    entries = readBlock(block++);
                }
            }
        };
    }

    long size() {
        return size;
    }

    long blocksRead() {
        return blocksRead;
    }

    String name() {
        return name;
    }

    @Override
    public void close() throws IOException {
        file.close();
    }
}
