package kv;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Random;

/** Rough speeds on whatever disk the given empty folder is on. Not a test, so the build doesn't run it. */
final class Benchmark {
    private static final int KEYS = 1_000_000;
    private static final String VALUE = "x".repeat(100);

    private interface Work {
        void run(int i) throws IOException;
    }

    public static void main(String[] args) throws IOException {
        Path folder = Files.createTempDirectory(Path.of(args[0]), "benchmark");
        var random = new Random(1);
        try (var store = Store.open(folder)) {
            measure("put, one at a time", 1, i -> store.put(key(random.nextInt(KEYS)), VALUE));
            measure("put, 1,000 at a time", 1000, i -> {
                var values = new HashMap<String, String>();
                for (int j = 0; j < 1000; j++) {
                    values.put(key((i * 1000 + j) % KEYS), VALUE);
                }
                store.putAll(values);
            });
            for (int i = 0; i < KEYS; i += 1000) {
                var values = new HashMap<String, String>();
                for (int j = 0; j < 1000; j++) {
                    values.put(key(i + j), VALUE);
                }
                store.putAll(values);
            }
            System.out.println(store.stats());
            measure("get, key exists", 1, i -> store.get(key(random.nextInt(KEYS))));
            measure("get, key is missing", 1, i -> store.get(key(random.nextInt(KEYS)) + "?"));
            System.out.println(store.stats());
        }
    }

    private static String key(int i) {
        return "user:%07d".formatted(i);
    }

    /** Warms up for two seconds, then counts for five. */
    private static void measure(String name, int each, Work work) throws IOException {
        int i = 0;
        for (long end = System.nanoTime() + 2_000_000_000L; System.nanoTime() < end; ) {
            work.run(i++);
        }
        int first = i;
        long start = System.nanoTime();
        while (System.nanoTime() - start < 5_000_000_000L) {
            work.run(i++);
        }
        System.out.printf("%-22s %,12.0f a second%n", name, (i - first) * (double) each / ((System.nanoTime() - start) / 1e9));
    }
}
