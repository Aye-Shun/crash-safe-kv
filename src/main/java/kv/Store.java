package kv;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A sorted key-value store in one folder. When a write returns, it has survived: a crash or power cut can't undo it.
 *
 * <p>A write goes to the end of the log and into a sorted map in memory. When the log is big enough, the map becomes a
 * sorted table on disk and a new log begins. A read looks in memory, then in each table from newest to oldest.
 */
public final class Store implements Closeable {
    private static final long LOG_LIMIT = 4 * 1024 * 1024;

    private final Disk disk;
    private final long logLimit;
    private final TreeMap<String, Entry> memory = new TreeMap<>();
    private final List<Table> tables = new ArrayList<>(); // Oldest first.
    private String logName;
    private Log log; // Null until the first write, so that only reading a store never changes it.
    private int nextNumber = 1;
    private Exception failure;
    private boolean closed;

    public static Store open(Path folder) throws IOException {
        return new Store(new RealDisk(folder), LOG_LIMIT);
    }

    Store(Disk disk, long logLimit) throws IOException {
        this.disk = disk;
        this.logLimit = logLimit;
        try {
            List<String> files = disk.list();
            if (files.contains(Manifest.NAME)) {
                Manifest manifest = Manifest.load(disk);
                for (String name : manifest.tables()) {
                    requireFile(files, name);
                    tables.add(new Table(disk, name));
                }
                requireFile(files, manifest.log());
                logName = manifest.log();
                nextNumber = manifest.nextNumber();
                for (Entry entry : Log.replay(disk, logName)) {
                    memory.put(entry.key(), entry);
                }
            } else if (files.stream().anyMatch(name -> name.endsWith(".table"))) {
                // Starting fresh would delete them as leftovers.
                throw new CorruptDataException("The manifest is missing, but there are tables");
            }
        } catch (IOException | RuntimeException problem) {
            close();
            throw problem;
        }
    }

    private static void requireFile(List<String> files, String name) throws CorruptDataException {
        if (!files.contains(name)) {
            throw new CorruptDataException(name + " is missing");
        }
    }

    /** The value for a key, or null. */
    public synchronized String get(String key) throws IOException {
        checkOpen();
        Entry entry = memory.get(key);
        long hash = Bloom.hash(key);
        for (int i = tables.size() - 1; entry == null && i >= 0; i--) {
            entry = tables.get(i).find(key, hash);
        }
        return entry == null ? null : entry.value();
    }

    /** Up to {@code limit} entries in key order, starting at {@code from} and stopping before {@code to}, or at the end if that is null. */
    public synchronized List<Entry> scan(String from, String to, int limit) throws IOException {
        checkOpen();
        Source all = merge(tables, from, true);
        var found = new ArrayList<Entry>();
        while (found.size() < limit) {
            Entry entry = all.next();
            if (entry == null || to != null && entry.key().compareTo(to) >= 0) {
                break;
            }
            found.add(entry);
        }
        return found;
    }

    public void put(String key, String value) throws IOException {
        write(List.of(new Entry(key, requireText(value))));
    }

    public void delete(String key) throws IOException {
        write(List.of(new Entry(key, null)));
    }

    /** Saves all of these or, if there is a crash, none of them. */
    public void putAll(Map<String, String> values) throws IOException {
        var entries = new ArrayList<Entry>();
        values.forEach((key, value) -> entries.add(new Entry(key, requireText(value))));
        if (!entries.isEmpty()) {
            write(entries);
        }
    }

    private synchronized void write(List<Entry> entries) throws IOException {
        entries.forEach(entry -> requireText(entry.key()));
        ByteBuffer record = Log.encode(entries); // Refuses a write that is too big, before it can touch anything.
        checkWritable();
        try {
            if (log == null || log.size() >= logLimit) {
                startNewLog(tablesToMerge());
            }
            log.append(record);
        } catch (IOException | RuntimeException problem) {
            // The log may now end in half a record. Anything added after that would be lost, so stop here.
            failure = problem;
            throw problem;
        }
        entries.forEach(entry -> memory.put(entry.key(), entry));
    }

    /** Merges everything into one table, which drops old values and deleted keys. */
    public synchronized void compact() throws IOException {
        checkWritable();
        try {
            startNewLog(tables.size());
        } catch (IOException | RuntimeException problem) {
            failure = problem;
            throw problem;
        }
    }

    /**
     * How many of the newest tables to merge with memory. A table joins in unless it is more than twice the size of
     * everything newer. So each table left alone is over twice the next, and there can only be a few of them.
     */
    private int tablesToMerge() {
        long size = log == null ? 0 : log.size();
        int count = 0;
        while (count < tables.size() && tables.get(tables.size() - 1 - count).size() <= 2 * size) {
            size += tables.get(tables.size() - 1 - count).size();
            count++;
        }
        return count;
    }

    /** Moves memory and the newest tables into one new table, and begins an empty log. A crash at any line is fine. */
    private void startNewLog(int merging) throws IOException {
        int keeping = tables.size() - merging;
        List<Table> merged = List.copyOf(tables.subList(keeping, tables.size()));
        // A deletion can be forgotten only when no older table could still hold the key.
        Source entries = merge(merged, "", keeping == 0);
        Entry first = entries.next();

        var names = new ArrayList<>(tables.subList(0, keeping).stream().map(Table::name).toList());
        String tableName = null;
        if (first != null) {
            tableName = fileName("table");
            var rest = new Object() { Entry entry = first; };
            Table.write(disk, tableName, () -> {
                Entry entry = rest.entry;
                rest.entry = entry == null ? null : entries.next();
                return entry;
            });
            names.add(tableName);
        }
        String newLogName = fileName("log");
        var newLog = new Log(disk, newLogName);
        Table newTable = null;
        try {
            new Manifest(names, newLogName, nextNumber).save(disk);
            newTable = tableName == null ? null : new Table(disk, tableName);
        } catch (IOException | RuntimeException problem) {
            newLog.close();
            throw problem;
        }

        // From here the new files are the store.
        if (log != null) {
            log.close();
        }
        log = newLog;
        logName = newLogName;
        memory.clear();
        tables.subList(keeping, tables.size()).clear();
        if (newTable != null) {
            tables.add(newTable);
        }
        for (Table table : merged) {
            table.close();
        }
        deleteLeftovers(names);
    }

    private Source merge(List<Table> from, String key, boolean dropDeleted) throws IOException {
        var newestFirst = new ArrayList<Source>();
        newestFirst.add(Source.of(memory.tailMap(key).values().iterator()));
        for (Table table : from.reversed()) {
            newestFirst.add(table.from(key));
        }
        return Source.merge(newestFirst, dropDeleted);
    }

    /** Removes replaced files, and any that a crash left half written. */
    private void deleteLeftovers(List<String> tableNames) throws IOException {
        for (String name : disk.list()) {
            if (name.matches("\\d+\\.(table|log)") && !name.equals(logName) && !tableNames.contains(name)) {
                disk.delete(name);
            }
        }
    }

    private String fileName(String kind) {
        return "%06d.%s".formatted(nextNumber++, kind);
    }

    private static String requireText(String text) {
        // Half of a surrogate pair has no UTF-8 form, and would come back as a question mark.
        if (!StandardCharsets.UTF_8.newEncoder().canEncode(text)) {
            throw new IllegalArgumentException("Not valid Unicode text");
        }
        return text;
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("The store is closed");
        }
    }

    private void checkWritable() throws IOException {
        checkOpen();
        if (failure != null) {
            throw new IOException("An earlier write failed. Open the store again to go on.", failure);
        }
    }

    public synchronized Stats stats() {
        return new Stats(tables.size(), tables.stream().mapToLong(Table::size).sum(), memory.size(),
                tables.stream().mapToLong(Table::blocksRead).sum());
    }

    /** What the store is made of right now. {@code blocksRead} counts reads of the current tables since it was opened. */
    public record Stats(int tables, long tableBytes, int keysInMemory, long blocksRead) {}

    @Override
    public synchronized void close() throws IOException {
        if (closed) {
            return;
        }
        closed = true;
        for (Table table : tables) {
            table.close();
        }
        if (log != null) {
            log.close();
        }
        disk.close();
    }
}
