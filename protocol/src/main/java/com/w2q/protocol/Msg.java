package com.w2q.protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;

/** Payload encoders/decoders for each frame type. Kept tiny and allocation-light. */
final class Msg {
    private Msg() {}

    interface Body {
        void write(DataOutputStream out) throws IOException;
    }

    static Frame frame(int type, Body body) {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(64);
        DataOutputStream out = new DataOutputStream(bos);
        try {
            if (body != null) body.write(out);
            out.flush();
        } catch (IOException impossible) {
            throw new IllegalStateException(impossible);
        }
        return new Frame(type, bos.toByteArray());
    }

    static DataInputStream in(Frame f) {
        return new DataInputStream(new ByteArrayInputStream(f.payload));
    }

    static Frame hello(final int version, final String name, final int chunk) {
        return frame(Frame.T_HELLO, new Body() {
            @Override public void write(DataOutputStream o) throws IOException {
                o.writeInt(version);
                o.writeUTF(name == null ? "" : name);
                o.writeInt(chunk);
            }
        });
    }

    static Frame offer(final FileOffer f) {
        return frame(Frame.T_OFFER, new Body() {
            @Override public void write(DataOutputStream o) throws IOException {
                o.writeInt(f.id);
                o.writeUTF(f.name);
                o.writeLong(f.size);
                o.writeUTF(f.mime);
                o.writeLong(f.crc32);
                o.writeLong(f.modifiedMillis);
            }
        });
    }

    static FileOffer parseOffer(Frame f) throws IOException {
        DataInputStream i = in(f);
        int id = i.readInt();
        String name = i.readUTF();
        long size = i.readLong();
        String mime = i.readUTF();
        long crc = i.readLong();
        long mtime = i.readLong();
        return new FileOffer(id, name, size, mime, crc, mtime);
    }

    static Frame accept(final int id, final long offset) {
        return frame(Frame.T_ACCEPT, new Body() {
            @Override public void write(DataOutputStream o) throws IOException {
                o.writeInt(id);
                o.writeLong(offset);
            }
        });
    }

    static Frame idAndText(int type, final int id, final String text) {
        return frame(type, new Body() {
            @Override public void write(DataOutputStream o) throws IOException {
                o.writeInt(id);
                o.writeUTF(text == null ? "" : text);
            }
        });
    }

    static Frame result(final int id, final boolean ok, final String text) {
        return frame(Frame.T_RESULT, new Body() {
            @Override public void write(DataOutputStream o) throws IOException {
                o.writeInt(id);
                o.writeBoolean(ok);
                o.writeUTF(text == null ? "" : text);
            }
        });
    }

    static Frame cancel(final int id, final boolean fromSender, final String reason) {
        return frame(Frame.T_CANCEL, new Body() {
            @Override public void write(DataOutputStream o) throws IOException {
                o.writeInt(id);
                o.writeBoolean(fromSender);
                o.writeUTF(reason == null ? "" : reason);
            }
        });
    }

    static Frame text(int type, final String text) {
        return frame(type, new Body() {
            @Override public void write(DataOutputStream o) throws IOException {
                o.writeUTF(text == null ? "" : text);
            }
        });
    }

    static Frame done(final int id) {
        return frame(Frame.T_DONE, new Body() {
            @Override public void write(DataOutputStream o) throws IOException {
                o.writeInt(id);
            }
        });
    }

    /** DATA header: id(4) + offset(8), followed by raw bytes. Built manually to avoid copies. */
    static final int DATA_HEADER = 12;

    static Frame data(int id, long offset, byte[] buf, int len) {
        byte[] p = new byte[DATA_HEADER + len];
        p[0] = (byte) (id >>> 24);
        p[1] = (byte) (id >>> 16);
        p[2] = (byte) (id >>> 8);
        p[3] = (byte) id;
        for (int k = 0; k < 8; k++) {
            p[4 + k] = (byte) (offset >>> (56 - 8 * k));
        }
        System.arraycopy(buf, 0, p, DATA_HEADER, len);
        return new Frame(Frame.T_DATA, p);
    }

    static int dataId(byte[] p) {
        return ((p[0] & 0xFF) << 24) | ((p[1] & 0xFF) << 16) | ((p[2] & 0xFF) << 8) | (p[3] & 0xFF);
    }

    static long dataOffset(byte[] p) {
        long v = 0;
        for (int k = 0; k < 8; k++) {
            v = (v << 8) | (p[4 + k] & 0xFF);
        }
        return v;
    }
}
