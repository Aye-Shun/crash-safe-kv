package kv;

import java.io.IOException;

/** A file's contents don't match its checksum, or a file that should be there is gone. */
public class CorruptDataException extends IOException {
    private static final long serialVersionUID = 1;

    CorruptDataException(String message) {
        super(message);
    }
}
