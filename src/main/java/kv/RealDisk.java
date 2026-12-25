package kv;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;

/** One folder on a real disk, locked so that only one store can use it at a time. */
final class RealDisk implements Disk {
    private final Path folder;
    private final FileChannel lockFile;

    RealDisk(Path folder) throws IOException {
        this.folder = Files.createDirectories(folder);
        lockFile = FileChannel.open(folder.resolve("lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock lock;
        try {
            lock = lockFile.tryLock();
        } catch (OverlappingFileLockException alreadyOpenInThisProgram) {
            lock = null;
        }
        if (lock == null) {
            lockFile.close();
            throw new IOException(folder + " is already open");
        }
    }

    @Override
    public List<String> list() throws IOException {
        try (var files = Files.list(folder)) {
            return files.map(file -> file.getFileName().toString()).toList();
        }
    }

    @Override
    public Output create(String name) throws IOException {
        var file = FileChannel.open(folder.resolve(name), StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        return new Output() {
            @Override
            public void append(ByteBuffer data) throws IOException {
                while (data.hasRemaining()) {
                    file.write(data);
                }
            }

            @Override
            public void sync() throws IOException {
                file.force(true);
            }

            @Override
            public void close() throws IOException {
                file.close();
            }
        };
    }

    @Override
    public Input open(String name) throws IOException {
        var file = FileChannel.open(folder.resolve(name), StandardOpenOption.READ);
        return new Input() {
            @Override
            public long size() throws IOException {
                return file.size();
            }

            @Override
            public ByteBuffer read(long offset, int length) throws IOException {
                var data = ByteBuffer.allocate(length);
                while (data.hasRemaining()) {
                    if (file.read(data, offset + data.position()) < 0) {
                        throw new CorruptDataException(name + " is shorter than it should be");
                    }
                }
                return data.flip();
            }

            @Override
            public void close() throws IOException {
                file.close();
            }
        };
    }

    @Override
    public void rename(String from, String to) throws IOException {
        Files.move(folder.resolve(from), folder.resolve(to), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    @Override
    public void delete(String name) throws IOException {
        Files.deleteIfExists(folder.resolve(name));
    }

    @Override
    public void syncFolder() throws IOException {
        // Works on Linux and macOS. Windows doesn't let Java open a folder.
        try (var channel = FileChannel.open(folder, StandardOpenOption.READ)) {
            channel.force(true);
        }
    }

    @Override
    public void close() throws IOException {
        lockFile.close();
    }
}
