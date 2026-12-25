# Crash-safe KV

A small key-value database in Java with no dependencies. Once a write returns, a crash or power cut can't undo it. The tests check that by cutting the power at every step.

<picture><source media="(prefers-color-scheme: dark)" srcset="docs/crashes-dark.png"><img src="docs/crashes-light.png" alt="Six maps of 37,236 simulated crashes each. With nothing skipped, no crash loses data. Skipping any one of the five syncs loses data, from 1,223 crashes to 36,977. The numbers are in the table below."></picture>

Each dot is one simulated power cut. Each row is one run, from its first step to its last. Orange dots lost or damaged data. The first map is the real store, and each of the others leaves out one safety step.

```java
try (var store = Store.open(Path.of("data"))) {
    store.put("user:1", "Ada");
    store.putAll(Map.of("user:2", "Grace", "user:3", "Alan")); // both or neither
    store.get("user:1");                                       // "Ada"
    store.scan("user:", null, 10);                             // the first 10, in key order
}
```

## Cutting the power

Writing to a file doesn't put it on the disk. The operating system holds on to it until the program asks for a sync, and a power cut before then can leave all of it, some of it or garbage. New files and renames work the same way, and can survive in a different order than they happened.

The tests run the store on [a fake disk](src/test/java/kv/FakeDisk.java) that behaves this badly on purpose. They make 200 random runs of writes, deletes and merges, and cut the power at every step of each one. Then they open what's left, check it, carry on, and cut the power again. Every finished write has to be there, and an unfinished one has to be all there or not there at all.

The store syncs in five places. Skipping any one of them loses data:

| Skipped sync | Crashes that lost or damaged data |
|---|--:|
| None | 0 of 37,236 |
| The log, after each write | 31,151 of 37,236 |
| A new table | 34,872 of 37,236 |
| The new manifest | 36,977 of 37,236 |
| The folder, before the manifest is renamed | 1,223 of 37,236 |
| The folder, after the manifest is renamed | 20,915 of 37,236 |

The picture at the top shows the same crashes. [`CrashPicture.java`](src/test/java/kv/CrashPicture.java) draws it.

The fourth one is easy to miss. Without it the manifest can point to a table whose name never reached the disk, and that shows up in only 3% of crashes.

Other tests kill a real process while it writes, fail single disk operations as a full disk would, and flip a bit in every byte of a table to check that it's noticed.

## How it works

It's a log-structured merge tree, the design behind LevelDB and RocksDB, cut down to the parts that matter.

1. **A write** goes to the end of a log file, which is synced, and into a sorted map in memory. Each record has a checksum, so one that was cut short is ignored.
2. **When the log reaches 4 MB**, the map is written out as a sorted table that never changes again, and a new log begins.
3. **The manifest** lists the files that count. It's replaced with a rename, so a crash leaves the old list or the new one. Files that aren't listed are deleted later.
4. **Merging** keeps the number of tables small. A new table absorbs the ones before it until it meets one more than twice its size. Merging uses a heap of the next key from each table, so it never loads a whole table.
5. **A read** looks in memory, then in each table from newest to oldest. A Bloom filter skips about 99% of the tables that don't have the key. For the rest, a binary search of the index finds the one 4 KB block to read.

A deleted key is a record too. It can only be dropped when the oldest table is part of the merge. Any earlier and an old value underneath would come back.

If a write fails, the store refuses more until it's reopened. The log may end in half a record, and anything added after that would be lost on the next start.

## Speed

A million keys with 100-byte values, on an M4 Mac:

| | Per second |
|---|--:|
| Put, one at a time | 228 |
| Put, 1,000 in one `putAll` | 130,000 |
| Get, key exists | 290,000 |
| Get, key doesn't exist | 2,600,000 |

Single writes are slow because each one waits for the disk. Batching shares that wait. Most of the reads came from the operating system's memory, not the disk.

## Limits

- Merging happens during a write, so now and then one takes much longer than the rest.
- One program at a time, and its threads take turns, even to read.
- Damage at the end of the log looks the same as a write that was cut short. Damage in the middle hides the writes after it. Damaged tables are reported.
- A fake disk only shows the problems it was built to have. A drive that lies about syncing would still lose data.
- Linux and macOS only, because Java can't sync a folder on Windows.

## Run it

It needs Java 21 or newer, and Maven to build.

```sh
mvn package
java -jar target/kv.jar data put greeting hello
java -jar target/kv.jar data get greeting
java -jar target/kv.jar data list
```

Start reading at [`Store.java`](src/main/java/kv/Store.java), then [`CrashTest.java`](src/test/java/kv/CrashTest.java).

[MIT](LICENSE)
