package kv;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class StoreTest {
    @TempDir
    Path folder;

    @Test
    void remembersAfterReopening() throws IOException {
        try (var store = Store.open(folder)) {
            store.put("b", "2");
            store.put("a", "1");
            store.put("a", "one");
            store.put("gone", "x");
            store.delete("gone");
            store.put("empty", "");
            store.put("", "no key");
            store.put("café 🎮", "日本");
        }
        try (var store = Store.open(folder)) {
            assertEquals("one", store.get("a"));
            assertEquals("2", store.get("b"));
            assertNull(store.get("gone"));
            assertNull(store.get("never"));
            assertEquals("", store.get("empty"));
            assertEquals("no key", store.get(""));
            assertEquals("日本", store.get("café 🎮"));
        }
    }

    @Test
    void matchesAPlainMapOnARealDisk() throws IOException {
        var workload = new Workload(new Random(5));
        for (int round = 0; round < 5; round++) {
            try (var store = new Store(new RealDisk(folder), Workload.LOG_LIMIT)) {
                assertNull(workload.check(store));
                workload.run(store, 60);
                assertNull(workload.check(store));
            }
        }
    }

    @Test
    void scansARange() throws IOException {
        try (var store = new Store(new FakeDisk(), 100)) {
            for (int i = 0; i < 50; i++) {
                store.put("k%02d".formatted(i), "v" + i);
            }
            store.delete("k11");
            assertEquals(List.of(new Entry("k10", "v10"), new Entry("k12", "v12")), store.scan("k10", "k13", 100));
            assertEquals(List.of(new Entry("k48", "v48"), new Entry("k49", "v49")), store.scan("k48", null, 100));
            assertEquals(3, store.scan("", null, 3).size());
            assertEquals(List.of(), store.scan("x", null, 100));
        }
    }

    @Test
    void keepsFewTablesAndForgetsDeletedKeys() throws IOException {
        try (var store = new Store(new FakeDisk(), 1000)) {
            for (int i = 0; i < 20_000; i++) {
                store.put("key-" + i, "value");
                assertTrue(store.stats().tables() <= 11, "too many tables");
            }
            for (int i = 0; i < 20_000; i++) {
                store.delete("key-" + i);
            }
            store.compact();
            assertEquals(new Store.Stats(0, 0, 0, 0), store.stats());
        }
    }

    @Test
    void theFilterSkipsMostReadsForMissingKeys() throws IOException {
        try (var store = new Store(new FakeDisk(), Long.MAX_VALUE)) {
            for (int i = 0; i < 20_000; i++) {
                store.put("key-" + i, "value");
            }
            store.compact();
            for (int i = 0; i < 10_000; i++) {
                assertNull(store.get("key-" + i + "-missing"));
            }
            long wasted = store.stats().blocksRead();
            assertTrue(wasted < 150, wasted + " of 10,000 lookups read the disk for nothing");
            assertEquals("value", store.get("key-777"));
            assertEquals(wasted + 1, store.stats().blocksRead());
        }
    }

    @Test
    void noticesAnyDamagedByteInATable() throws IOException {
        var disk = new FakeDisk();
        try (var store = new Store(disk, Long.MAX_VALUE)) {
            for (int i = 0; i < 400; i++) {
                store.put("key-" + i, "value " + i);
            }
            store.compact();
        }
        String table = disk.list().stream().filter(name -> name.endsWith(".table")).findFirst().orElseThrow();
        byte[] bytes = disk.contents(table);
        for (int i = 0; i < bytes.length; i++) {
            bytes[i] ^= 4;
            assertThrows(CorruptDataException.class, () -> new Store(disk, 1000).scan("", null, 1000), "byte " + i);
            bytes[i] ^= 4;
        }
        assertEquals(400, new Store(disk, 1000).scan("", null, 1000).size());
    }

    @Test
    void refusesToStartOverWhenFilesAreMissing() throws IOException {
        var workload = new Workload(new Random(1));
        try (var store = new Store(new RealDisk(folder), Workload.LOG_LIMIT)) {
            workload.run(store, 60);
        }
        for (String missing : List.of("table", "log", "manifest")) {
            Path file;
            try (var files = Files.list(folder)) {
                file = files.filter(path -> path.toString().endsWith(missing)).findFirst().orElseThrow();
            }
            Path aside = folder.resolveSibling(folder.getFileName() + "-aside");
            Files.move(file, aside);
            assertThrows(CorruptDataException.class, () -> Store.open(folder), missing);
            Files.move(aside, file);
        }
        try (var store = Store.open(folder)) {
            assertNull(workload.check(store));
        }
    }

    @Test
    void readingChangesNothing() throws IOException {
        try (var store = Store.open(folder)) {
            store.put("a", "1");
        }
        var before = names();
        try (var store = Store.open(folder)) {
            assertEquals("1", store.get("a"));
        }
        assertEquals(before, names());
    }

    private List<Path> names() throws IOException {
        try (var files = Files.list(folder)) {
            return files.sorted().toList();
        }
    }

    @Test
    void onlyOneStoreAtATime() throws IOException {
        try (var store = Store.open(folder)) {
            assertThrows(IOException.class, () -> Store.open(folder));
            store.put("a", "1");
        }
        Store.open(folder).close();
    }

    @Test
    void refusesBadInputAndCarriesOn() throws IOException {
        var store = new Store(new FakeDisk(), 1000);
        assertThrows(IllegalArgumentException.class, () -> store.put("half a character \ud83c", "x"));
        assertThrows(IllegalArgumentException.class, () -> store.put("big", "x".repeat(Log.MAX_RECORD)));
        store.putAll(Map.of());
        store.put("a", "1");
        assertEquals(1, store.scan("", null, 10).size());
        store.close();
        assertThrows(IllegalStateException.class, () -> store.get("a"));
    }

    @Test
    void commandLine() {
        String store = folder.resolve("cli").toString();
        assertEquals(1, Main.run(new String[] {store, "get", "a"}));
        assertFalse(Files.exists(Path.of(store)));
        assertEquals(0, Main.run(new String[] {store, "put", "a", "1"}));
        assertEquals(0, Main.run(new String[] {store, "get", "a"}));
        assertEquals(0, Main.run(new String[] {store, "delete", "a"}));
        assertEquals(1, Main.run(new String[] {store, "get", "a"}));
        assertEquals(2, Main.run(new String[] {store, "put", "a"}));
        assertEquals(2, Main.run(new String[] {}));
    }
}
