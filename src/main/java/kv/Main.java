package kv;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** The command line. */
public final class Main {
    private static final String USAGE = """
            Usage: kv <folder> <command>
              put <key> <value>
              get <key>
              delete <key>
              list [from] [to]    keys in order, stopping before [to]
              compact             merge everything into one file
              stats""";

    private Main() {}

    public static void main(String[] args) {
        System.exit(run(args));
    }

    static int run(String[] args) {
        String command = args.length < 2 ? "" : args[1];
        int extra = args.length - 2;
        boolean valid = switch (command) {
            case "put" -> extra == 2;
            case "get", "delete" -> extra == 1;
            case "list" -> extra <= 2;
            case "compact", "stats" -> extra == 0;
            default -> false;
        };
        if (!valid) {
            System.err.println(USAGE);
            return 2;
        }
        Path folder = Path.of(args[0]);
        if (!command.equals("put") && !Files.isDirectory(folder)) {
            System.err.println("There is no store at " + folder);
            return 1;
        }
        try (var store = Store.open(folder)) {
            switch (command) {
                case "put" -> store.put(args[2], args[3]);
                case "delete" -> store.delete(args[2]);
                case "compact" -> store.compact();
                case "stats" -> {
                    var stats = store.stats();
                    System.out.printf("%d tables, %,d bytes, %d keys in memory%n", stats.tables(), stats.tableBytes(), stats.keysInMemory());
                }
                case "list" -> {
                    for (Entry entry : store.scan(extra > 0 ? args[2] : "", extra > 1 ? args[3] : null, Integer.MAX_VALUE)) {
                        System.out.println(entry.key() + "\t" + entry.value());
                    }
                }
                default -> {
                    String value = store.get(args[2]);
                    if (value == null) {
                        System.err.println("Not found");
                        return 1;
                    }
                    System.out.println(value);
                }
            }
            return 0;
        } catch (IOException | IllegalArgumentException problem) {
            System.err.println(problem.getMessage());
            return 1;
        }
    }
}
