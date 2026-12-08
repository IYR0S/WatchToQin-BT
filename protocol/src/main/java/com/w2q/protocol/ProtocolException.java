package com.w2q.protocol;

import java.io.IOException;

/** The byte stream is corrupt or the peer violated the protocol; the session must be closed. */
public class ProtocolException extends IOException {
    public ProtocolException(String message) {
        super(message);
    }
}
