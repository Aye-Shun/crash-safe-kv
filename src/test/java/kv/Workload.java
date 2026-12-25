package kv;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;

/** Random writes, next to a plain map that says what the store should hold. */
final class Workload {
    static final int LOG_LIMIT = 150; // Tiny, so that a few writes are enough to start new tables and merges.
    private static final int KEYS = 12;

    private final Random random;
    private TreeMap<String, String> saved = new TreeMap<>();
    private TreeMap<String, String> attempted = saved;

    Workload(Random random) {
        this.random = random;
    }

    void run(Store store, int writes) throws IOException {
        for (int i = 0; i < writes; i++) {
            attempted = new TreeMap<>(saved);
            int kind = random.nextInt(100);
            if (kind < 65) {
                String key = key(), value = value();
                attempted.put(key, value);
                store.put(key, value);
            } else if (kind < 85) {
                String key = key();
                attempted.remove(key);
                store.delete(key);
            } else if (kind < 97) {
                var values = Map.of("key-a", value(), "key-b", value(), "key-c", value());
                attempted.putAll(values);
                store.putAll(values);
            } else {
                store.compact();
            }
            saved = attempted; // The store said it was done.
        }
    }

    /** Null if the store holds every finished write, and all or none of an unfinished one. Otherwise, what's wrong. */
    String check(Store store) throws IOException {
        var found = new TreeMap<String, String>();
        for (Entry entry : store.scan("", null, Integer.MAX_VALUE)) {
            found.put(entry.key(), entry.value());
        }
        if (!found.equals(saved) && !found.equals(attempted)) {
            return "expected " + saved + " or " + attempted + " but found " + found;
        }
        for (String key : keys()) {
            if (!Objects.equals(store.get(key), found.get(key))) {
                return "get and scan disagree about " + key;
            }
        }
        saved = attempted = found;
        return null;
    }

    private static List<String> keys() {
        var keys = new ArrayList<>(List.of("key-a", "key-b", "key-c"));
        for (int i = 0; i < KEYS; i++) {
            keys.add("key-" + i);
        }
        return keys;
    }

    private String key() {
        return "key-" + random.nextInt(KEYS);
    }

    private String value() {
        return Integer.toString(random.nextInt(100_000)).repeat(random.nextInt(4));
    }
}
