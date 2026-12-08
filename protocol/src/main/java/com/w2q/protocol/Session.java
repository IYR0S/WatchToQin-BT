package com.w2q.protocol;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.CRC32;

/**
 * One full-duplex W2Q session over an already-connected byte stream (an RFCOMM socket in the
 * apps, a TCP loopback socket in unit tests). Both peers run the identical engine, so files can
 * flow watch→QIN and QIN→watch at the same time over one connection.
 *
 * <h3>Threads</h3>
 * <ul>
 *   <li><b>reader</b> – parses frames, writes incoming files. Never blocks on the socket output,
 *   it only enqueues control frames. This is what prevents the classic two-way deadlock where
 *   both sides are blocked writing while neither is reading.</li>
 *   <li><b>writer</b> – the only thread touching the OutputStream; control frames have priority
 *   over DATA so PING/ACCEPT/RESULT are never stuck behind megabytes of payload.</li>
 *   <li><b>sender</b> – sends queued outgoing files one at a time; DATA queue is bounded
 *   (back-pressure), so memory stays small on the 512 MB QIN.</li>
 *   <li><b>watchdog</b> – PING when idle; closes the session if nothing arrives for
 *   {@link #idleTimeoutMs}. Needed because BluetoothSocket has no read timeout and a link
 *   that silently drops (watch out of range, QIN BT stack crash) would otherwise hang
 *   forever.</li>
 * </ul>
 */
public final class Session {
    public static final int PROTOCOL_VERSION = 1;
    public static final int DEFAULT_CHUNK = 16 * 1024;
    private static final int MAX_QUEUED_DATA_FRAMES = 8;

    /** All callbacks arrive on background threads; post to the UI thread yourself. */
    public abstract static class Listener {
        public void onConnected(String peerName) {}

        public void onOutgoingQueued(int id, OutgoingFile file) {}

        public void onOutgoingStarted(int id, OutgoingFile file, long resumeOffset) {}

        public void onOutgoingProgress(int id, OutgoingFile file, long done, long total) {}

        public void onOutgoingFinished(int id, OutgoingFile file, boolean ok, String message) {}

        public void onIncomingStarted(FileOffer offer, long resumeOffset) {}

        public void onIncomingProgress(FileOffer offer, long done) {}

        public void onIncomingFinished(FileOffer offer, boolean ok, String message) {}

        public void onLog(String line) {}

        public void onClosed(String reason, Throwable error) {}
    }

    // Tunables (package-visible for tests).
    long pingIntervalMs = 4000;
    long idleTimeoutMs = 25000;
    long offerTimeoutMs = 30000;
    long helloTimeoutMs = 15000;
    long progressIntervalMs = 200;

    private final DataInputStream in;
    private final OutputStream out;
    private final Closeable transport;
    private final String localName;
    private final IncomingHandler handler;
    private final Listener listener;
    private final int localChunk;

    private final AtomicBoolean closeOnce = new AtomicBoolean();
    private volatile boolean closed;
    private final CountDownLatch helloLatch = new CountDownLatch(1);
    private volatile String peerName;
    private volatile int peerChunk = DEFAULT_CHUNK;

    private final AtomicInteger nextId = new AtomicInteger(1);
    private final BlockingQueue<Outgoing> outQueue = new LinkedBlockingQueue<Outgoing>();
    private final Map<Integer, Outgoing> outgoingById = new ConcurrentHashMap<Integer, Outgoing>();
    private final Map<Integer, Incoming> incoming = new ConcurrentHashMap<Integer, Incoming>();

    private final ArrayDeque<byte[]> ctrlQueue = new ArrayDeque<byte[]>();
    private final ArrayDeque<byte[]> dataQueue = new ArrayDeque<byte[]>();

    private volatile long lastRxMs;
    private volatile long lastTxMs;
    private volatile boolean busyVerifying;

    private Thread reader, writer, sender, watchdog;

    private static final class Outgoing {
        final int id;
        final OutgoingFile file;
        volatile boolean cancelled;
        final BlockingQueue<Frame> replies = new LinkedBlockingQueue<Frame>();

        Outgoing(int id, OutgoingFile file) {
            this.id = id;
            this.file = file;
        }
    }

    private static final class Incoming {
        final FileOffer offer;
        final IncomingHandler.Target target;
        final OutputStream out;
        long received;
        long lastProgressMs;

        Incoming(FileOffer offer, IncomingHandler.Target target, OutputStream out, long received) {
            this.offer = offer;
            this.target = target;
            this.out = out;
            this.received = received;
        }
    }

    public Session(InputStream input, OutputStream output, Closeable transport, String localName,
                   IncomingHandler handler, Listener listener) {
        this(input, output, transport, localName, handler, listener, DEFAULT_CHUNK);
    }

    public Session(InputStream input, OutputStream output, Closeable transport, String localName,
                   IncomingHandler handler, Listener listener, int chunkSize) {
        this.in = new DataInputStream(new BufferedInputStream(input, 32 * 1024));
        this.out = new BufferedOutputStream(output, 32 * 1024);
        this.transport = transport;
        this.localName = localName;
        this.handler = handler;
        this.listener = listener == null ? new Listener() {} : listener;
        this.localChunk = Math.max(1024, Math.min(chunkSize, Frame.MAX_PAYLOAD - Msg.DATA_HEADER));
    }

    public synchronized void start() {
        if (reader != null) throw new IllegalStateException("already started");
        lastRxMs = lastTxMs = now();
        enqueueCtrl(Msg.hello(PROTOCOL_VERSION, localName, localChunk));
        reader = thread("w2q-reader", new Runnable() { @Override public void run() { readerLoop(); } });
        writer = thread("w2q-writer", new Runnable() { @Override public void run() { writerLoop(); } });
        sender = thread("w2q-sender", new Runnable() { @Override public void run() { senderLoop(); } });
        watchdog = thread("w2q-watchdog", new Runnable() { @Override public void run() { watchdogLoop(); } });
        writer.start();
        reader.start();
        sender.start();
        watchdog.start();
    }

    public String peerName() {
        return peerName;
    }

    public boolean isClosed() {
        return closed;
    }

    public boolean isHandshakeDone() {
        return helloLatch.getCount() == 0;
    }

    /** Queues a file for sending; returns the transfer id. */
    public int send(OutgoingFile file) {
        Outgoing o = new Outgoing(nextId.getAndIncrement(), file);
        if (closed) {
            listener.onOutgoingFinished(o.id, file, false, "not connected");
            return o.id;
        }
        outQueue.add(o);
        listener.onOutgoingQueued(o.id, file);
        return o.id;
    }

    public void cancelOutgoing(int id) {
        Outgoing o = outgoingById.get(id);
        if (o != null) o.cancelled = true;
        for (Outgoing q : outQueue) {
            if (q.id == id) q.cancelled = true;
        }
    }

    public void cancelIncoming(int id) {
        Incoming inc = incoming.remove(id);
        if (inc != null) {
            enqueueCtrl(Msg.cancel(id, false, "cancelled by receiver"));
            closeQuietly(inc.out);
            inc.target.abort(true);
            listener.onIncomingFinished(inc.offer, false, "cancelled");
        }
    }

    /** Polite shutdown: tells the peer, waits briefly for the BYE to flush, then closes. */
    public void close(String reason) {
        if (closed) return;
        enqueueCtrl(Msg.text(Frame.T_BYE, reason));
        long deadline = now() + 800;
        synchronized (this) {
            while (!closed && !ctrlQueue.isEmpty() && now() < deadline) {
                try {
                    wait(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        shutdown("closed: " + reason, null);
    }

    // ------------------------------------------------------------------ writer

    private synchronized void enqueueCtrl(Frame f) {
        if (closed) return;
        ctrlQueue.add(f.encode());
        notifyAll();
    }

    private synchronized void enqueueData(Frame f) throws InterruptedException, IOException {
        while (dataQueue.size() >= MAX_QUEUED_DATA_FRAMES && !closed) {
            wait(500);
        }
        if (closed) throw new IOException("connection closed");
        dataQueue.add(f.encode());
        notifyAll();
    }

    private synchronized byte[] takeNext() throws InterruptedException {
        while (ctrlQueue.isEmpty() && dataQueue.isEmpty() && !closed) {
            wait();
        }
        if (closed) return null;
        byte[] b = !ctrlQueue.isEmpty() ? ctrlQueue.poll() : dataQueue.poll();
        notifyAll();
        return b;
    }

    private synchronized boolean queuesEmpty() {
        return ctrlQueue.isEmpty() && dataQueue.isEmpty();
    }

    private void writerLoop() {
        try {
            while (true) {
                byte[] b = takeNext();
                if (b == null) return;
                out.write(b);
                if (queuesEmpty()) out.flush();
                lastTxMs = now();
            }
        } catch (InterruptedException e) {
            // closing
        } catch (IOException e) {
            shutdown("write failed: " + e.getMessage(), e);
        }
    }

    // ------------------------------------------------------------------ reader

    private void readerLoop() {
        try {
            while (!closed) {
                Frame f = Frame.read(in);
                lastRxMs = now();
                dispatch(f);
            }
        } catch (EOFException e) {
            shutdown("peer disconnected", null);
        } catch (IOException e) {
            shutdown(closed ? "closed" : "connection lost: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            shutdown("internal error: " + e, e);
        }
    }

    private void dispatch(Frame f) throws IOException {
        switch (f.type) {
            case Frame.T_HELLO: {
                DataInputStream i = Msg.in(f);
                int version = i.readInt();
                String name = i.readUTF();
                int chunk = i.readInt();
                if (version != PROTOCOL_VERSION) {
                    enqueueCtrl(Msg.text(Frame.T_ERROR, "protocol version " + PROTOCOL_VERSION
                            + " required, got " + version + ". Install the same app version on both devices."));
                    throw new ProtocolException("peer protocol version " + version
                            + " != " + PROTOCOL_VERSION + " – update both apps");
                }
                peerName = name;
                peerChunk = Math.max(1024, Math.min(chunk, Frame.MAX_PAYLOAD - Msg.DATA_HEADER));
                helloLatch.countDown();
                listener.onConnected(name);
                break;
            }
            case Frame.T_PING:
                enqueueCtrl(new Frame(Frame.T_PONG, null));
                break;
            case Frame.T_PONG:
                break;
            case Frame.T_OFFER:
                handleOffer(Msg.parseOffer(f));
                break;
            case Frame.T_DATA:
                handleData(f.payload);
                break;
            case Frame.T_DONE:
                handleDone(Msg.in(f).readInt());
                break;
            case Frame.T_ACCEPT:
            case Frame.T_REJECT:
            case Frame.T_RESULT: {
                int id = Msg.in(f).readInt();
                Outgoing o = outgoingById.get(id);
                if (o != null) o.replies.add(f);
                break;
            }
            case Frame.T_CANCEL: {
                DataInputStream i = Msg.in(f);
                int id = i.readInt();
                boolean fromSender = i.readBoolean();
                String reason = i.readUTF();
                if (fromSender) {
                    Incoming inc = incoming.remove(id);
                    if (inc != null) {
                        closeQuietly(inc.out);
                        inc.target.abort(true);
                        listener.onIncomingFinished(inc.offer, false, "sender cancelled: " + reason);
                    }
                } else {
                    Outgoing o = outgoingById.get(id);
                    if (o != null) o.replies.add(f);
                }
                break;
            }
            case Frame.T_BYE:
                shutdown("peer closed: " + Msg.in(f).readUTF(), null);
                break;
            case Frame.T_ERROR:
                shutdown("peer error: " + Msg.in(f).readUTF(), null);
                break;
            default:
                listener.onLog("ignoring unknown frame type " + f.type);
        }
    }

    private void handleOffer(FileOffer offer) {
        if (helloLatch.getCount() != 0) {
            enqueueCtrl(Msg.idAndText(Frame.T_REJECT, offer.id, "no HELLO yet"));
            return;
        }
        if (offer.size < 0 || incoming.containsKey(offer.id)) {
            enqueueCtrl(Msg.idAndText(Frame.T_REJECT, offer.id, "invalid offer"));
            return;
        }
        IncomingHandler.Target target;
        try {
            target = handler.prepare(offer);
        } catch (IncomingHandler.Rejected r) {
            enqueueCtrl(Msg.idAndText(Frame.T_REJECT, offer.id, r.getMessage()));
            listener.onIncomingFinished(offer, false, "rejected: " + r.getMessage());
            return;
        } catch (IOException e) {
            enqueueCtrl(Msg.idAndText(Frame.T_REJECT, offer.id, "receiver error: " + e.getMessage()));
            listener.onIncomingFinished(offer, false, "cannot store file: " + e.getMessage());
            return;
        }
        long offset = target.resumeOffset();
        if (offset < 0 || offset > offer.size) {
            target.abort(false);
            enqueueCtrl(Msg.idAndText(Frame.T_REJECT, offer.id, "bad resume state, retry"));
            listener.onIncomingFinished(offer, false, "bad resume state – discarded partial file");
            return;
        }
        OutputStream os;
        try {
            os = target.openOutput();
        } catch (IOException e) {
            target.abort(true);
            enqueueCtrl(Msg.idAndText(Frame.T_REJECT, offer.id, "cannot open file: " + e.getMessage()));
            listener.onIncomingFinished(offer, false, "cannot open file: " + e.getMessage());
            return;
        }
        Incoming inc = new Incoming(offer, target, os, offset);
        incoming.put(offer.id, inc);
        enqueueCtrl(Msg.accept(offer.id, offset));
        listener.onIncomingStarted(offer, offset);
    }

    private void handleData(byte[] p) throws IOException {
        if (p.length < Msg.DATA_HEADER) throw new ProtocolException("short DATA frame");
        int id = Msg.dataId(p);
        long offset = Msg.dataOffset(p);
        Incoming inc = incoming.get(id);
        if (inc == null) return; // late data for a cancelled transfer – drop
        if (offset != inc.received) {
            throw new ProtocolException("DATA offset " + offset + " != expected " + inc.received);
        }
        int len = p.length - Msg.DATA_HEADER;
        if (inc.received + len > inc.offer.size) {
            throw new ProtocolException("peer sent more bytes than announced");
        }
        try {
            inc.out.write(p, Msg.DATA_HEADER, len);
        } catch (IOException e) {
            incoming.remove(id);
            closeQuietly(inc.out);
            inc.target.abort(true);
            String reason = "write failed (storage full or removed?): " + e.getMessage();
            enqueueCtrl(Msg.cancel(id, false, reason));
            listener.onIncomingFinished(inc.offer, false, reason);
            return;
        }
        inc.received += len;
        long t = now();
        if (t - inc.lastProgressMs >= progressIntervalMs || inc.received == inc.offer.size) {
            inc.lastProgressMs = t;
            listener.onIncomingProgress(inc.offer, inc.received);
        }
    }

    private void handleDone(int id) {
        Incoming inc = incoming.remove(id);
        if (inc == null) return;
        FileOffer offer = inc.offer;
        try {
            inc.out.flush();
        } catch (IOException ignored) {
            // reported by the verify step below
        }
        closeQuietly(inc.out);
        if (inc.received != offer.size) {
            inc.target.abort(true);
            enqueueCtrl(Msg.result(id, false, "size mismatch " + inc.received + "/" + offer.size));
            listener.onIncomingFinished(offer, false, "incomplete file");
            return;
        }
        busyVerifying = true;
        try {
            long[] check = crcOf(inc.target.openForVerify());
            if (check[1] != offer.size || check[0] != offer.crc32) {
                inc.target.abort(false);
                enqueueCtrl(Msg.result(id, false, "CRC mismatch – file corrupted, resend"));
                listener.onIncomingFinished(offer, false, "corrupted (CRC mismatch) – resend");
                return;
            }
            String where = inc.target.commit();
            enqueueCtrl(Msg.result(id, true, where));
            listener.onIncomingFinished(offer, true, where);
        } catch (IOException e) {
            inc.target.abort(true);
            enqueueCtrl(Msg.result(id, false, "receiver could not save: " + e.getMessage()));
            listener.onIncomingFinished(offer, false, "could not save: " + e.getMessage());
        } finally {
            busyVerifying = false;
            lastRxMs = now();
        }
    }

    // ------------------------------------------------------------------ sender

    private void senderLoop() {
        try {
            while (!closed) {
                Outgoing o = outQueue.take();
                if (o.cancelled) {
                    listener.onOutgoingFinished(o.id, o.file, false, "cancelled");
                    continue;
                }
                try {
                    sendOne(o);
                } catch (IOException e) {
                    listener.onOutgoingFinished(o.id, o.file, false, e.getMessage());
                } catch (RuntimeException e) {
                    listener.onOutgoingFinished(o.id, o.file, false, "error: " + e);
                } finally {
                    outgoingById.remove(o.id);
                }
            }
        } catch (InterruptedException e) {
            // closing
        }
        List<Outgoing> rest = new ArrayList<Outgoing>();
        outQueue.drainTo(rest);
        for (Outgoing o : rest) {
            listener.onOutgoingFinished(o.id, o.file, false, "disconnected before sending");
        }
    }

    private void sendOne(Outgoing o) throws IOException, InterruptedException {
        if (!helloLatch.await(helloTimeoutMs, TimeUnit.MILLISECONDS)) {
            throw new IOException("peer did not answer (is W2Q open on the other device?)");
        }
        OutgoingFile file = o.file;
        long size = file.size();
        long crc = file.crc32();
        FileOffer offer = new FileOffer(o.id, file.name(), size, file.mime(), crc, file.modifiedMillis());
        outgoingById.put(o.id, o);
        enqueueCtrl(Msg.offer(offer));

        Frame reply;
        try {
            reply = o.replies.poll(offerTimeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            listener.onOutgoingFinished(o.id, file, false, "disconnected");
            throw e;
        }
        if (reply == null) throw new IOException("peer did not answer the offer in time");
        if (reply.type == Frame.T_REJECT) {
            DataInputStream i = Msg.in(reply);
            i.readInt();
            listener.onOutgoingFinished(o.id, file, false, "rejected: " + i.readUTF());
            return;
        }
        if (reply.type == Frame.T_CANCEL) {
            listener.onOutgoingFinished(o.id, file, false, "cancelled by receiver");
            return;
        }
        if (reply.type != Frame.T_ACCEPT) throw new ProtocolException("unexpected reply " + reply.type);
        DataInputStream ai = Msg.in(reply);
        ai.readInt();
        long offset = ai.readLong();
        if (offset < 0 || offset > size) throw new ProtocolException("bad resume offset " + offset);
        listener.onOutgoingStarted(o.id, file, offset);

        int chunk = Math.min(localChunk, peerChunk);
        byte[] buf = new byte[chunk];
        long sent = offset;
        long lastProgress = 0;
        InputStream is = file.open(offset);
        try {
            while (sent < size) {
                if (closed) throw new IOException("disconnected");
                if (o.cancelled) {
                    enqueueCtrl(Msg.cancel(o.id, true, "cancelled by sender"));
                    listener.onOutgoingFinished(o.id, file, false, "cancelled");
                    return;
                }
                Frame c = o.replies.poll();
                if (c != null && c.type == Frame.T_CANCEL) {
                    DataInputStream ci = Msg.in(c);
                    ci.readInt();
                    ci.readBoolean();
                    listener.onOutgoingFinished(o.id, file, false, "receiver stopped: " + ci.readUTF());
                    return;
                }
                int want = (int) Math.min(chunk, size - sent);
                int n = readUpTo(is, buf, want);
                if (n <= 0) throw new IOException("file became shorter while sending");
                try {
                    enqueueData(Msg.data(o.id, sent, buf, n));
                } catch (InterruptedException e) {
                    listener.onOutgoingFinished(o.id, file, false, "disconnected");
                    throw e;
                }
                sent += n;
                long t = now();
                if (t - lastProgress >= progressIntervalMs || sent == size) {
                    lastProgress = t;
                    listener.onOutgoingProgress(o.id, file, sent, size);
                }
            }
        } finally {
            closeQuietly(is);
        }
        // Enqueue DONE in the data queue so it is guaranteed to be written strictly AFTER all
        // buffered DATA frames (ctrlQueue has higher priority and would otherwise overtake them).
        enqueueData(Msg.done(o.id));

        // Receiver re-reads the file to verify the CRC: allow ~1 s per MB on slow eMMC.
        long resultTimeout = 30000 + size / 1024;
        long deadline = now() + resultTimeout;
        while (true) {
            long left = deadline - now();
            if (left <= 0) throw new IOException("no confirmation from receiver");
            Frame r;
            try {
                r = o.replies.poll(left, TimeUnit.MILLISECONDS);
            } catch (InterruptedException e) {
                listener.onOutgoingFinished(o.id, file, false, "disconnected before confirmation");
                throw e;
            }
            if (r == null) continue;
            if (r.type == Frame.T_RESULT) {
                DataInputStream ri = Msg.in(r);
                ri.readInt();
                boolean ok = ri.readBoolean();
                String msg = ri.readUTF();
                listener.onOutgoingFinished(o.id, file, ok, msg);
                return;
            }
            if (r.type == Frame.T_CANCEL) {
                listener.onOutgoingFinished(o.id, file, false, "receiver cancelled");
                return;
            }
        }
    }

    // ------------------------------------------------------------------ watchdog / shutdown

    private void watchdogLoop() {
        try {
            while (!closed) {
                Thread.sleep(1000);
                long t = now();
                if (!busyVerifying && t - lastRxMs > idleTimeoutMs) {
                    shutdown("connection timed out – no data for " + (idleTimeoutMs / 1000)
                            + " s (out of range, Bluetooth turned off, or app killed)", null);
                    return;
                }
                if (t - lastTxMs >= pingIntervalMs) {
                    enqueueCtrl(new Frame(Frame.T_PING, null));
                }
            }
        } catch (InterruptedException e) {
            // closing
        }
    }

    private void shutdown(String reason, Throwable error) {
        if (!closeOnce.compareAndSet(false, true)) return;
        synchronized (this) {
            closed = true;
            notifyAll();
        }
        closeQuietly(transport);
        closeQuietly(in);
        closeQuietly(out);
        Thread self = Thread.currentThread();
        if (sender != null && sender != self) sender.interrupt();
        if (watchdog != null && watchdog != self) watchdog.interrupt();
        if (writer != null && writer != self) writer.interrupt();
        for (Integer id : new ArrayList<Integer>(incoming.keySet())) {
            Incoming inc = incoming.remove(id);
            if (inc != null) {
                closeQuietly(inc.out);
                inc.target.abort(true);
                listener.onIncomingFinished(inc.offer, false, "disconnected – will resume on next send");
            }
        }
        helloLatch.countDown();
        listener.onClosed(reason, error);
    }

    // ------------------------------------------------------------------ helpers

    /** Returns {crc32, length}. Closes the stream. */
    public static long[] crcOf(InputStream is) throws IOException {
        CRC32 c = new CRC32();
        long total = 0;
        byte[] buf = new byte[32 * 1024];
        try {
            int n;
            while ((n = is.read(buf)) > 0) {
                c.update(buf, 0, n);
                total += n;
            }
        } finally {
            closeQuietly(is);
        }
        return new long[]{c.getValue(), total};
    }

    private static int readUpTo(InputStream is, byte[] buf, int want) throws IOException {
        int got = 0;
        while (got < want) {
            int n = is.read(buf, got, want - got);
            if (n < 0) break;
            got += n;
        }
        return got;
    }

    static void closeQuietly(Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (IOException ignored) {
            // nothing useful to do
        } catch (RuntimeException ignored) {
            // some BluetoothSocket implementations throw NPE on double close (KitKat)
        }
    }

    private static Thread thread(String name, Runnable r) {
        Thread t = new Thread(r, name);
        t.setDaemon(true);
        return t;
    }

    private static long now() {
        return System.nanoTime() / 1_000_000L;
    }
}
