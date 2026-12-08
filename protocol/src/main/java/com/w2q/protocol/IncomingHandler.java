package com.w2q.protocol;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Receives files offered by the peer. */
public interface IncomingHandler {

    /**
     * Decide whether to accept the offer. Return a target to accept, or throw
     * {@link Rejected} with a human readable reason (e.g. "not enough storage").
     * Runs on the session reader thread: keep it fast (no UI prompts).
     */
    Target prepare(FileOffer offer) throws IOException, Rejected;

    /** Where the bytes of one incoming file are written. */
    interface Target {
        /** Bytes already present from an earlier interrupted transfer (0 for new files). */
        long resumeOffset();

        /** Output stream that appends after {@link #resumeOffset()}. */
        OutputStream openOutput() throws IOException;

        /** Re-reads the complete received data so the session can verify the CRC32. */
        InputStream openForVerify() throws IOException;

        /** Publish the verified file; returns a user-facing location description. */
        String commit() throws IOException;

        /** Transfer failed. Keep the partial data only if it can be resumed later. */
        void abort(boolean keepPartial);
    }

    final class Rejected extends Exception {
        public Rejected(String reason) {
            super(reason);
        }
    }
}
