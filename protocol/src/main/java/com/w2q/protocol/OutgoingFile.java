package com.w2q.protocol;

import java.io.IOException;
import java.io.InputStream;

/** A file this side wants to send. Implementations wrap a File or a content:// Uri. */
public interface OutgoingFile {
    String name();

    long size();

    String mime();

    long modifiedMillis();

    /**
     * CRC32 of the full content. Called once on the sender thread before the offer is sent,
     * so it may read the whole file.
     */
    long crc32() throws IOException;

    /** Opens the content positioned at {@code offset} (used for resume). */
    InputStream open(long offset) throws IOException;
}
