package com.w2q.protocol;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.util.zip.CRC32;

/**
 * Wire framing for the W2Q protocol.
 *
 * <pre>
 *  +--------+--------+------+-----------+-----------+-----------------------+
 *  | 0x57   | 0x51   | type | length u32 | payload   | crc32 u32 (type..pay) |
 *  +--------+--------+------+-----------+-----------+-----------------------+
 * </pre>
 *
 * RFCOMM already has link-level integrity, but Android 4.4 Bluedroid has known bugs where a
 * socket returns stale/garbled bytes after a reconnect, so every frame carries its own CRC32
 * and the magic bytes let us detect desynchronisation immediately instead of writing junk.
 */
public final class Frame {
    public static final int MAGIC_0 = 0x57; // 'W'
    public static final int MAGIC_1 = 0x51; // 'Q'

    /** Hard cap so a corrupted length field cannot make us allocate gigabytes. */
    public static final int MAX_PAYLOAD = 256 * 1024;

    public static final int T_HELLO = 1;
    public static final int T_OFFER = 2;
    public static final int T_ACCEPT = 3;
    public static final int T_REJECT = 4;
    public static final int T_DATA = 5;
    public static final int T_DONE = 6;
    public static final int T_RESULT = 7;
    public static final int T_CANCEL = 8;
    public static final int T_PING = 9;
    public static final int T_PONG = 10;
    public static final int T_BYE = 11;
    public static final int T_ERROR = 12;

    public final int type;
    public final byte[] payload;

    public Frame(int type, byte[] payload) {
        this.type = type;
        this.payload = payload == null ? new byte[0] : payload;
    }

    public byte[] encode() {
        if (payload.length > MAX_PAYLOAD) {
            throw new IllegalArgumentException("payload too large: " + payload.length);
        }
        ByteArrayOutputStream bos = new ByteArrayOutputStream(payload.length + 11);
        DataOutputStream out = new DataOutputStream(bos);
        try {
            out.writeByte(MAGIC_0);
            out.writeByte(MAGIC_1);
            out.writeByte(type);
            out.writeInt(payload.length);
            out.write(payload);
            out.writeInt((int) crc(type, payload));
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
        return bos.toByteArray();
    }

    /** Reads exactly one frame; throws {@link ProtocolException} on corruption, EOF on close. */
    public static Frame read(DataInputStream in) throws IOException {
        int m0 = in.read();
        if (m0 < 0) throw new EOFException("peer closed the connection");
        int m1 = in.readUnsignedByte();
        if (m0 != MAGIC_0 || m1 != MAGIC_1) {
            throw new ProtocolException("bad frame magic " + m0 + "," + m1
                    + " (stream out of sync or a different app is connected)");
        }
        int type = in.readUnsignedByte();
        int len = in.readInt();
        if (len < 0 || len > MAX_PAYLOAD) {
            throw new ProtocolException("bad frame length " + len);
        }
        byte[] payload = new byte[len];
        in.readFully(payload);
        long expected = in.readInt() & 0xFFFFFFFFL;
        long actual = crc(type, payload);
        if (expected != actual) {
            throw new ProtocolException("frame CRC mismatch (type " + type + ")");
        }
        return new Frame(type, payload);
    }

    static long crc(int type, byte[] payload) {
        CRC32 c = new CRC32();
        c.update(type);
        c.update((payload.length >>> 24) & 0xFF);
        c.update((payload.length >>> 16) & 0xFF);
        c.update((payload.length >>> 8) & 0xFF);
        c.update(payload.length & 0xFF);
        c.update(payload, 0, payload.length);
        return c.getValue();
    }
}
