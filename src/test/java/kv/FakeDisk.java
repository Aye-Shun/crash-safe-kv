package kv;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

/**
 * A disk in memory that can lose power at any step, and is as unhelpful about it as the rules allow.
 *
 * <p>After a power cut, bytes that weren't synced may be there, partly there, or garbage. Folder changes that weren't
 * synced may each have happened or not, in any combination.
 */
final class FakeDisk implements Disk {
    /** The places the store syncs. */
    enum Sync { LOG, TABLE, MANIFEST, FOLDER_BEFORE_RENAME, FOLDER_AFTER_RENAME }

    static final class PowerCut extends RuntimeException {
        private static final long serialVersionUID = 1;
    }

    private static final class Contents {
        byte[] bytes = new byte[0];
        int synced;
    }

    private final Random random;
    private final Set<Sync> skipped;
    private final Map<String, Contents> files = new TreeMap<>();
    private final Map<String, Contents> safeFiles = new TreeMap<>();
    private final List<Map<String, Contents>> unsyncedChanges = new ArrayList<>(); // A null value means removed.
    private boolean renamed;
    private boolean off;
    private int steps;
    private int cutPowerAt = Integer.MAX_VALUE;
    private int failAt = Integer.MAX_VALUE;

    FakeDisk(Random random, Set<Sync> skipped) {
        this.random = random;
        this.skipped = skipped;
    }

    FakeDisk() {
        this(new Random(0), EnumSet.noneOf(Sync.class));
    }

    FakeDisk cutPowerAt(int step) {
        cutPowerAt = steps + step;
        return this;
    }

    /** Makes one step fail with an ordinary error, as a full disk would. */
    FakeDisk failAt(int step) {
        failAt = steps + step;
        return this;
    }

    int steps() {
        return steps;
    }

    byte[] contents(String name) {
        return files.get(name).bytes;
    }

    /** What is left when the power comes back. */
    FakeDisk afterPowerCut() {
        var after = new FakeDisk(random, skipped);
        var names = new TreeMap<>(safeFiles);
        for (var change : unsyncedChanges) {
            if (random.nextBoolean()) {
                apply(change, names);
            }
        }
        names.forEach((name, before) -> {
            var contents = new Contents();
            int kept = before.synced + random.nextInt(before.bytes.length - before.synced + 1);
            contents.bytes = Arrays.copyOf(before.bytes, kept);
            if (kept > before.synced && random.nextInt(3) == 0) {
                int from = before.synced + random.nextInt(kept - before.synced);
                Arrays.fill(contents.bytes, from, kept, (byte) (random.nextBoolean() ? 0 : random.nextInt()));
            }
            contents.synced = kept;
            after.files.put(name, contents);
        });
        after.safeFiles.putAll(after.files);
        return after;
    }

    private static void apply(Map<String, Contents> change, Map<String, Contents> names) {
        change.forEach((name, contents) -> {
            if (contents == null) {
                names.remove(name);
            } else {
                names.put(name, contents);
            }
        });
    }

    private void step(Runnable action) throws IOException {
        if (off) {
            throw new PowerCut();
        }
        steps++;
        if (steps == failAt) {
            if (random.nextBoolean()) {
                action.run();
            }
            throw new IOException("No space left on device");
        }
        if (steps == cutPowerAt) {
            off = true;
            if (random.nextBoolean()) {
                action.run();
            }
            throw new PowerCut();
        }
        action.run();
    }

    private void change(String[] names, Contents[] contents) {
        var change = new LinkedHashMap<String, Contents>();
        for (int i = 0; i < names.length; i++) {
            change.put(names[i], contents[i]);
        }
        apply(change, files);
        unsyncedChanges.add(change);
    }

    @Override
    public List<String> list() {
        return List.copyOf(files.keySet());
    }

    @Override
    public Output create(String name) throws IOException {
        var contents = new Contents();
        step(() -> change(new String[] {name}, new Contents[] {contents}));
        Sync kind = name.endsWith(".log") ? Sync.LOG : name.endsWith(".table") ? Sync.TABLE : Sync.MANIFEST;
        return new Output() {
            @Override
            public void append(ByteBuffer data) throws IOException {
                byte[] added = new byte[data.remaining()];
                data.get(added);
                int before = contents.bytes.length;
                boolean[] done = {false};
                try {
                    step(() -> {
                        contents.bytes = Arrays.copyOf(contents.bytes, before + added.length);
                        System.arraycopy(added, 0, contents.bytes, before, added.length);
                        done[0] = true;
                    });
                } catch (IOException full) {
                    if (done[0]) { // Only part of it fits.
                        contents.bytes = Arrays.copyOf(contents.bytes, before + random.nextInt(added.length));
                    }
                    throw full;
                }
            }

            @Override
            public void sync() throws IOException {
                step(() -> {
                    if (!skipped.contains(kind)) {
                        contents.synced = contents.bytes.length;
                    }
                });
            }

            @Override
            public void close() {}
        };
    }

    @Override
    public Input open(String name) throws IOException {
        Contents contents = files.get(name);
        if (contents == null) {
            throw new IOException("No such file: " + name);
        }
        return new Input() {
            @Override
            public long size() {
                return contents.bytes.length;
            }

            @Override
            public ByteBuffer read(long offset, int length) throws IOException {
                if (length < 0 || offset < 0 || offset + length > contents.bytes.length) {
                    throw new CorruptDataException(name + " is shorter than it should be");
                }
                return ByteBuffer.wrap(Arrays.copyOfRange(contents.bytes, (int) offset, (int) offset + length));
            }

            @Override
            public void close() {}
        };
    }

    @Override
    public void rename(String from, String to) throws IOException {
        step(() -> {
            change(new String[] {to, from}, new Contents[] {files.get(from), null});
            renamed = true;
        });
    }

    @Override
    public void delete(String name) throws IOException {
        step(() -> change(new String[] {name}, new Contents[] {null}));
    }

    @Override
    public void syncFolder() throws IOException {
        step(() -> {
            Sync kind = renamed ? Sync.FOLDER_AFTER_RENAME : Sync.FOLDER_BEFORE_RENAME;
            renamed = false;
            if (!skipped.contains(kind)) {
                safeFiles.clear();
                safeFiles.putAll(files);
                unsyncedChanges.clear();
            }
        });
    }

    @Override
    public void close() {}
}
