package kv;

import java.io.Closeable;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.List;

/**
 * The few things the store needs from a file system. The tests swap in a disk that loses power.
 *
 * <p>Nothing written is safe until it is synced. A file's contents need {@link Output#sync}. Its name, and any rename
 * or delete, need {@link #syncFolder}.
 */
interface Disk extends Closeable {
    List<String> list() throws IOException;

    Output create(String name) throws IOException;

    Input open(String name) throws IOException;

    /** Replaces {@code to} if it exists. After a crash there is either the old file or the new one. */
    void rename(String from, String to) throws IOException;

    void delete(String name) throws IOException;

    void syncFolder() throws IOException;

    interface Output extends Closeable {
        void append(ByteBuffer data) throws IOException;

        void sync() throws IOException;
    }

    interface Input extends Closeable {
        long size() throws IOException;

        /** Reads exactly {@code length} bytes, or throws {@link CorruptDataException} if the file is too short. */
        ByteBuffer read(long offset, int length) throws IOException;
    }
}
