package kv;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;

/**
 * A Bloom filter. It answers "is this key in the table?" with "no" or "maybe", so most tables that don't hold a key are
 * skipped without reading the disk. With 10 bits per key, about 1 answer in 100 is a "maybe" that turns out to be no.
 */
final class Bloom {
    private static final int BITS_PER_KEY = 10;
    private static final int PROBES = 7; // BITS_PER_KEY * ln 2, which gives the fewest wrong answers.

    private final long[] words;

    private Bloom(long[] words) {
        this.words = words;
    }

    static Bloom of(long[] hashes, int count) {
        var bloom = new Bloom(new long[Math.max(1, (int) (((long) count * BITS_PER_KEY + 63) / 64))]);
        for (int i = 0; i < count; i++) {
            for (int probe = 0; probe < PROBES; probe++) {
                long bit = bloom.bit(hashes[i], probe);
                bloom.words[(int) (bit / 64)] |= 1L << (bit % 64);
            }
        }
        return bloom;
    }

    boolean mayContain(long hash) {
        for (int probe = 0; probe < PROBES; probe++) {
            long bit = bit(hash, probe);
            if ((words[(int) (bit / 64)] & 1L << (bit % 64)) == 0) {
                return false;
            }
        }
        return true;
    }

    /** Two halves of one hash stand in for seven separate hash functions. */
    private long bit(long hash, int probe) {
        int first = (int) hash;
        int second = (int) (hash >>> 32) | 1;
        return Integer.toUnsignedLong(first + probe * second) % (words.length * 64L);
    }

    /** FNV-1a, then a final mix so that similar keys land far apart. Not {@code hashCode}, which has only 32 bits. */
    static long hash(String key) {
        long hash = 0xcbf29ce484222325L;
        for (byte b : key.getBytes(StandardCharsets.UTF_8)) {
            hash = (hash ^ (b & 0xff)) * 0x100000001b3L;
        }
        hash = (hash ^ hash >>> 33) * 0xff51afd7ed558ccdL;
        return hash ^ hash >>> 33;
    }

    long[] words() {
        return words;
    }

    static Bloom read(ByteBuffer in, int wordCount) {
        long[] words = new long[wordCount];
        for (int i = 0; i < wordCount; i++) {
            words[i] = in.getLong();
        }
        return new Bloom(words);
    }
}
