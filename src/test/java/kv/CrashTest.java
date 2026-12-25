package kv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Random;
import java.util.Set;
import java.util.stream.IntStream;
import kv.FakeDisk.PowerCut;
import kv.FakeDisk.Sync;
import org.junit.jupiter.api.Test;

/** Cuts the power at every step of many runs, and checks what the store holds afterwards. */
class CrashTest {
    private static final int RUNS = 200;
    private static final int WRITES = 40;

    private record Result(long crashes, long failures, String firstFailure) {}

    @Test
    void noCrashLosesAFinishedWrite() {
        Result result = crashEverywhere(EnumSet.noneOf(Sync.class));
        assertNull(result.firstFailure());
        assertTrue(result.crashes() > 20_000, "only " + result.crashes() + " crashes");
    }

    /** If the store survived without one of its syncs, either the sync or this test would be pointless. */
    @Test
    void everySyncIsNeeded() throws IOException {
        var table = new StringBuilder("| Skipped sync | Crashes that lost or damaged data |\n|---|--:|\n");
        table.append(row("None", crashEverywhere(EnumSet.noneOf(Sync.class))));
        for (Sync sync : Sync.values()) {
            Result result = crashEverywhere(EnumSet.of(sync));
            assertTrue(result.failures() > 0, "nothing was lost without " + sync);
            table.append(row(switch (sync) {
                case LOG -> "The log, after each write";
                case TABLE -> "A new table";
                case MANIFEST -> "The new manifest";
                case FOLDER_BEFORE_RENAME -> "The folder, before the manifest is renamed";
                case FOLDER_AFTER_RENAME -> "The folder, after the manifest is renamed";
            }, result));
        }
        assertTrue(Files.readString(Path.of("README.md")).contains(table), "The README's table should be:\n" + table);
    }

    private static String row(String name, Result result) {
        return "| %s | %,d of %,d |%n".formatted(name, result.failures(), result.crashes());
    }

    @Test
    void anOrdinaryErrorStopsWritesUntilTheStoreIsOpenedAgain() throws IOException {
        for (int seed = 0; seed < 40; seed++) {
            for (int step = 1; step <= stepsWithoutACrash(seed); step++) {
                var random = new Random(seed);
                var disk = new FakeDisk(new Random(step), EnumSet.noneOf(Sync.class)).failAt(step);
                var workload = new Workload(random);
                var store = new Store(disk, Workload.LOG_LIMIT);
                try {
                    workload.run(store, WRITES);
                    throw new AssertionError("the error was swallowed");
                } catch (IOException full) {
                    assertEquals("No space left on device", full.getMessage());
                }
                var again = assertThrows(IOException.class, () -> store.put("key-1", "late"));
                assertTrue(again.getMessage().contains("Open the store again"));
                store.close();

                var reopened = new Store(disk, Workload.LOG_LIMIT);
                assertNull(workload.check(reopened));
                workload.run(reopened, 10);
                assertNull(workload.check(reopened));
            }
        }
    }

    private static Result crashEverywhere(Set<Sync> skipped) {
        var problems = IntStream.range(0, RUNS).parallel().boxed()
                .flatMap(seed -> IntStream.rangeClosed(1, stepsWithoutACrash(seed)).mapToObj(step -> crashAt(seed, step, skipped)))
                .toList();
        var failures = problems.stream().filter(problem -> !problem.isEmpty()).toList();
        return new Result(problems.size(), failures.size(), failures.isEmpty() ? null : failures.getFirst());
    }

    private static int stepsWithoutACrash(int seed) {
        try {
            var disk = new FakeDisk();
            new Workload(new Random(seed)).run(new Store(disk, Workload.LOG_LIMIT), WRITES);
            return disk.steps();
        } catch (IOException impossible) {
            throw new AssertionError(impossible);
        }
    }

    /** Crashes at one step, recovers, carries on, and soon crashes again. Returns what went wrong, or nothing. */
    private static String crashAt(int seed, int step, Set<Sync> skipped) {
        String where = "run " + seed + ", step " + step + ": ";
        var workload = new Workload(new Random(seed));
        var random = new Random(seed * 100_003L + step);
        var disk = new FakeDisk(random, skipped).cutPowerAt(step);
        try {
            for (int crash = 1; crash <= 2; crash++) {
                try {
                    workload.run(new Store(disk, Workload.LOG_LIMIT), WRITES);
                } catch (PowerCut expected) {
                    // The program is gone. Only the disk is left.
                }
                disk = disk.afterPowerCut().cutPowerAt(1 + random.nextInt(40));
                String problem = workload.check(new Store(disk, Workload.LOG_LIMIT));
                if (problem != null) {
                    return where + problem;
                }
            }
            return "";
        } catch (IOException | RuntimeException problem) {
            return where + problem;
        }
    }
}
