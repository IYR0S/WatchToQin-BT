package com.w2q.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;

import org.junit.After;
import org.junit.Test;

public class SessionTest {

    private Socket a, b;
    private Session sa, sb;

    @After
    public void tearDown() throws IOException {
        if (sa != null) sa.close("test end");
        if (sb != null) sb.close("test end");
        if (a != null) a.close();
        if (b != null) b.close();
    }

    // ---------------------------------------------------------------- fixtures

    static final class MemFile implements OutgoingFile {
        final String name;
        final byte[] data;

        MemFile(String name, byte[] data) {
            this.name = name;
            this.data = data;
        }

        @Override public String name() { return name; }
        @Override public long size() { return data.length; }
        @Override public String mime() { return "image/jpeg"; }
        @Override public long modifiedMillis() { return 0; }
        @Override public long crc32() {
            CRC32 c = new CRC32();
            c.update(data, 0, data.length);
            return c.getValue();
        }
        @Override public InputStream open(long offset) {
            ByteArrayInputStream s = new ByteArrayInputStream(data);
            s.skip(offset);
            return s;
        }
    }

    /** Stores files in memory; can be pre-seeded with partial data to test resume. */
    static final class MemHandler implements IncomingHandler {
        final Map<String, ByteArrayOutputStream> partial = new ConcurrentHashMap<String, ByteArrayOutputStream>();
        final Map<String, byte[]> done = new ConcurrentHashMap<String, byte[]>();
        volatile String rejectReason;

        @Override
        public Target prepare(final FileOffer offer) throws Rejected {
            if (rejectReason != null) throw new Rejected(rejectReason);
            ByteArrayOutputStream existing = partial.get(offer.resumeKey());
            final ByteArrayOutputStream buf = existing != null ? existing : new ByteArrayOutputStream();
            partial.put(offer.resumeKey(), buf);
            return new Target() {
                @Override public long resumeOffset() { return buf.size(); }
                @Override public OutputStream openOutput() { return buf; }
                @Override public InputStream openForVerify() { return new ByteArrayInputStream(buf.toByteArray()); }
                @Override public String commit() {
                    done.put(offer.name, buf.toByteArray());
                    partial.remove(offer.resumeKey());
                    return "mem:" + offer.name;
                }
                @Override public void abort(boolean keepPartial) {
                    if (!keepPartial) partial.remove(offer.resumeKey());
                }
            };
        }
    }

    static class Recorder extends Session.Listener {
        final CountDownLatch connected = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);
        final Map<String, Boolean> outResults = new ConcurrentHashMap<String, Boolean>();
        final Map<String, String> outMessages = new ConcurrentHashMap<String, String>();
        final Map<String, Long> resumedAt = new ConcurrentHashMap<String, Long>();
        volatile CountDownLatch outLatch = new CountDownLatch(0);
        volatile CountDownLatch inLatch = new CountDownLatch(0);
        volatile String closeReason;

        @Override public void onConnected(String peerName) { connected.countDown(); }
        @Override public void onOutgoingStarted(int id, OutgoingFile f, long off) { resumedAt.put(f.name(), off); }
        @Override public void onOutgoingFinished(int id, OutgoingFile f, boolean ok, String msg) {
            outResults.put(f.name(), ok);
            outMessages.put(f.name(), msg);
            outLatch.countDown();
        }
        @Override public void onIncomingFinished(FileOffer o, boolean ok, String msg) { inLatch.countDown(); }
        @Override public void onClosed(String reason, Throwable error) {
            closeReason = reason;
            closed.countDown();
        }
    }

    private void connect(MemHandler ha, Recorder ra, MemHandler hb, Recorder rb, int chunk) throws Exception {
        connect(ha, ra, hb, rb, chunk, null);
    }

    private void connect(MemHandler ha, Recorder ra, MemHandler hb, Recorder rb, int chunk,
                         OutputStream wrapAOut) throws Exception {
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        a = new Socket(InetAddress.getLoopbackAddress(), ss.getLocalPort());
        b = ss.accept();
        ss.close();
        OutputStream aOut = wrapAOut != null ? wrapAOut : a.getOutputStream();
        sa = new Session(a.getInputStream(), aOut, a, "watch", ha, ra, chunk);
        sb = new Session(b.getInputStream(), b.getOutputStream(), b, "qin", hb, rb, chunk);
        sa.start();
        sb.start();
        assertTrue(ra.connected.await(5, TimeUnit.SECONDS));
        assertTrue(rb.connected.await(5, TimeUnit.SECONDS));
    }

    private static byte[] random(int n, long seed) {
        byte[] d = new byte[n];
        new Random(seed).nextBytes(d);
        return d;
    }

    // ---------------------------------------------------------------- tests

    @Test
    public void framesRoundTripAndDetectCorruption() throws Exception {
        byte[] enc = new Frame(Frame.T_PING, new byte[]{1, 2, 3}).encode();
        Frame f = Frame.read(new java.io.DataInputStream(new ByteArrayInputStream(enc)));
        assertEquals(Frame.T_PING, f.type);
        assertArrayEquals(new byte[]{1, 2, 3}, f.payload);

        enc[8] ^= 0x40; // flip a payload bit
        try {
            Frame.read(new java.io.DataInputStream(new ByteArrayInputStream(enc)));
            throw new AssertionError("expected CRC failure");
        } catch (ProtocolException expected) {
            assertTrue(expected.getMessage().contains("CRC"));
        }
    }

    @Test
    public void transfersBothDirectionsAtTheSameTime() throws Exception {
        MemHandler ha = new MemHandler(), hb = new MemHandler();
        Recorder ra = new Recorder(), rb = new Recorder();
        connect(ha, ra, hb, rb, 4096);

        byte[] photo = random(700_000, 1);
        byte[] voice = random(333_333, 2);
        byte[] empty = new byte[0];
        ra.outLatch = new CountDownLatch(2);
        rb.outLatch = new CountDownLatch(1);
        sa.send(new MemFile("תמונה 1.jpg", photo)); // Hebrew name must survive
        sa.send(new MemFile("empty.m4a", empty));
        sb.send(new MemFile("voice.m4a", voice));

        assertTrue(ra.outLatch.await(20, TimeUnit.SECONDS));
        assertTrue(rb.outLatch.await(20, TimeUnit.SECONDS));
        assertEquals(Boolean.TRUE, ra.outResults.get("תמונה 1.jpg"));
        assertEquals(Boolean.TRUE, ra.outResults.get("empty.m4a"));
        assertEquals(Boolean.TRUE, rb.outResults.get("voice.m4a"));
        assertArrayEquals(photo, hb.done.get("תמונה 1.jpg"));
        assertArrayEquals(empty, hb.done.get("empty.m4a"));
        assertArrayEquals(voice, ha.done.get("voice.m4a"));
    }

    @Test
    public void resumesFromPartialFile() throws Exception {
        MemHandler ha = new MemHandler(), hb = new MemHandler();
        Recorder ra = new Recorder(), rb = new Recorder();
        byte[] data = random(200_000, 3);
        MemFile f = new MemFile("rec.m4a", data);
        // Simulate an earlier interrupted transfer that stored the first 123 456 bytes.
        ByteArrayOutputStream part = new ByteArrayOutputStream();
        part.write(data, 0, 123_456);
        hb.partial.put(new FileOffer(0, f.name(), f.size(), f.mime(), f.crc32(), 0).resumeKey(), part);

        connect(ha, ra, hb, rb, 8192);
        ra.outLatch = new CountDownLatch(1);
        sa.send(f);
        assertTrue(ra.outLatch.await(10, TimeUnit.SECONDS));
        assertEquals(Boolean.TRUE, ra.outResults.get("rec.m4a"));
        assertEquals(Long.valueOf(123_456), ra.resumedAt.get("rec.m4a"));
        assertArrayEquals(data, hb.done.get("rec.m4a"));
    }

    @Test
    public void corruptPartialIsDetectedByWholeFileCrc() throws Exception {
        MemHandler ha = new MemHandler(), hb = new MemHandler();
        Recorder ra = new Recorder(), rb = new Recorder();
        byte[] data = random(50_000, 4);
        MemFile f = new MemFile("x.jpg", data);
        ByteArrayOutputStream part = new ByteArrayOutputStream();
        byte[] bad = random(10_000, 99); // wrong prefix on disk
        part.write(bad, 0, bad.length);
        hb.partial.put(new FileOffer(0, f.name(), f.size(), f.mime(), f.crc32(), 0).resumeKey(), part);

        connect(ha, ra, hb, rb, 8192);
        ra.outLatch = new CountDownLatch(1);
        sa.send(f);
        assertTrue(ra.outLatch.await(10, TimeUnit.SECONDS));
        assertEquals(Boolean.FALSE, ra.outResults.get("x.jpg"));
        assertTrue(ra.outMessages.get("x.jpg").contains("CRC"));
        assertFalse(hb.done.containsKey("x.jpg"));
        // Partial was discarded, so a resend starts from 0 and succeeds.
        ra.outLatch = new CountDownLatch(1);
        sa.send(f);
        assertTrue(ra.outLatch.await(10, TimeUnit.SECONDS));
        assertEquals(Boolean.TRUE, ra.outResults.get("x.jpg"));
        assertArrayEquals(data, hb.done.get("x.jpg"));
    }

    @Test
    public void rejectionIsReported() throws Exception {
        MemHandler ha = new MemHandler(), hb = new MemHandler();
        hb.rejectReason = "not enough storage";
        Recorder ra = new Recorder(), rb = new Recorder();
        connect(ha, ra, hb, rb, 8192);
        ra.outLatch = new CountDownLatch(1);
        sa.send(new MemFile("big.jpg", random(1000, 5)));
        assertTrue(ra.outLatch.await(5, TimeUnit.SECONDS));
        assertEquals(Boolean.FALSE, ra.outResults.get("big.jpg"));
        assertTrue(ra.outMessages.get("big.jpg").contains("not enough storage"));
    }

    @Test
    public void corruptedStreamClosesSessionInsteadOfWritingJunk() throws Exception {
        MemHandler ha = new MemHandler(), hb = new MemHandler();
        Recorder ra = new Recorder(), rb = new Recorder();
        final Socket[] holder = new Socket[1];
        // Flip one byte somewhere in the middle of the stream that 'a' sends.
        OutputStream flipping = new FilterOutputStream(null) {
            long count;
            @Override public void write(int x) throws IOException { write(new byte[]{(byte) x}, 0, 1); }
            @Override public void write(byte[] buf, int off, int len) throws IOException {
                byte[] copy = java.util.Arrays.copyOfRange(buf, off, off + len);
                for (int i = 0; i < len; i++) {
                    if (count++ == 30_000) copy[i] ^= 0x01;
                }
                holder[0].getOutputStream().write(copy);
            }
            @Override public void flush() throws IOException { holder[0].getOutputStream().flush(); }
        };
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        a = new Socket(InetAddress.getLoopbackAddress(), ss.getLocalPort());
        holder[0] = a;
        b = ss.accept();
        ss.close();
        sa = new Session(a.getInputStream(), flipping, a, "watch", ha, ra, 4096);
        sb = new Session(b.getInputStream(), b.getOutputStream(), b, "qin", hb, rb, 4096);
        sa.start();
        sb.start();
        ra.outLatch = new CountDownLatch(1);
        sa.send(new MemFile("p.jpg", random(100_000, 6)));
        assertTrue(rb.closed.await(10, TimeUnit.SECONDS));
        assertNotNull(rb.closeReason);
        assertTrue(rb.closeReason, rb.closeReason.contains("CRC") || rb.closeReason.contains("magic")
                || rb.closeReason.contains("length"));
        assertTrue(ra.outLatch.await(10, TimeUnit.SECONDS));
        assertEquals(Boolean.FALSE, ra.outResults.get("p.jpg"));
        assertFalse(hb.done.containsKey("p.jpg"));
    }

    @Test
    public void silentPeerTriggersTimeout() throws Exception {
        ServerSocket ss = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        a = new Socket(InetAddress.getLoopbackAddress(), ss.getLocalPort());
        b = ss.accept(); // b never runs a session: simulates a hung/killed peer
        ss.close();
        Recorder ra = new Recorder();
        sa = new Session(a.getInputStream(), a.getOutputStream(), a, "watch", new MemHandler(), ra, 4096);
        sa.idleTimeoutMs = 1500;
        sa.start();
        assertTrue(ra.closed.await(6, TimeUnit.SECONDS));
        assertTrue(ra.closeReason, ra.closeReason.contains("timed out"));
    }
}
