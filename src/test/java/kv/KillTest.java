package kv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Kills a real program in the middle of writing to a real disk. This checks the parts that the fake disk replaces. It
 * can't check syncing, because the operating system still has the data after a program dies.
 */
class KillTest {
    private static final int KEYS = 200;

    /** Writes 1, 2, 3... to a small set of keys, and prints each number once it is saved. */
    static final class Writer {
        public static void main(String[] args) throws IOException {
            try (var store = new Store(new RealDisk(Path.of(args[0])), 2000)) {
                for (int i = Integer.parseInt(args[1]); ; i++) {
                    store.put("key-" + i % KEYS, Integer.toString(i));
                    System.out.println(i);
                }
            }
        }
    }

    @Test
    void survivesBeingKilled(@TempDir Path folder) throws Exception {
        var random = new Random();
        int saved = 0;
        for (int round = 0; round < 6; round++) {
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                    location(Store.class) + File.pathSeparator + location(KillTest.class), Writer.class.getName(),
                    folder.toString(), Integer.toString(saved + 1)).redirectError(ProcessBuilder.Redirect.INHERIT).start();
            int before = saved;
            try (var output = process.inputReader()) {
                int stopAfter = 50 + random.nextInt(150);
                for (String line = output.readLine(); line != null; line = output.readLine()) {
                    saved = Integer.parseInt(line);
                    if (saved == before + stopAfter) {
                        process.toHandle().destroyForcibly(); // Process.destroyForcibly would close its output too.
                    }
                }
            }
            process.waitFor();
            assertTrue(saved > before, "the writer never got going");

            try (var store = Store.open(folder)) {
                // It may have saved one more than it had time to report.
                String next = store.get("key-" + (saved + 1) % KEYS);
                if (Integer.toString(saved + 1).equals(next)) {
                    saved++;
                }
                for (int i = Math.max(1, saved - KEYS + 1); i <= saved; i++) {
                    assertEquals(Integer.toString(i), store.get("key-" + i % KEYS));
                }
            }
        }
    }

    private static String location(Class<?> type) throws URISyntaxException {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }
}
