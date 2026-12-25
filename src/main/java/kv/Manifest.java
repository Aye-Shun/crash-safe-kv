package kv;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Stream;

/**
 * The list of files that make up the store. Changing it is what makes a new table count, so it is replaced in one step:
 * write a new file next to it, then rename.
 */
record Manifest(List<String> tables, String log, int nextNumber) {
    static final String NAME = "manifest";
    private static final String DRAFT = "manifest.new";

    void save(Disk disk) throws IOException {
        String text = "tables " + String.join(" ", tables) + "\nlog " + log + "\nnext " + nextNumber + "\n";
        text += "checksum " + Integer.toHexString(Checksum.of(text.getBytes(StandardCharsets.UTF_8))) + "\n";
        try (var file = disk.create(DRAFT)) {
            file.append(ByteBuffer.wrap(text.getBytes(StandardCharsets.UTF_8)));
            file.sync();
        }
        // The new table and log must be findable before anything points to them.
        disk.syncFolder();
        disk.rename(DRAFT, NAME);
        // The old files are deleted next, so the rename has to be safe first.
        disk.syncFolder();
    }

    static Manifest load(Disk disk) throws IOException {
        String text;
        try (var file = disk.open(NAME)) {
            text = Entry.readString(file.read(0, (int) file.size()), (int) file.size());
        }
        int end = text.lastIndexOf("checksum ");
        if (end < 0 || !text.substring(end).equals(
                "checksum " + Integer.toHexString(Checksum.of(text.substring(0, end).getBytes(StandardCharsets.UTF_8))) + "\n")) {
            throw new CorruptDataException("The manifest is damaged");
        }
        String[] lines = text.split("\n");
        List<String> tables = Stream.of(lines[0].substring("tables ".length()).split(" ")).filter(name -> !name.isEmpty()).toList();
        return new Manifest(tables, lines[1].substring("log ".length()), Integer.parseInt(lines[2].substring("next ".length())));
    }
}
