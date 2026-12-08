package com.w2q.bt;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;

import com.w2q.protocol.FileOffer;
import com.w2q.protocol.OutgoingFile;
import com.w2q.protocol.Session;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Process-wide link state shared by the watch and QIN apps. UIs observe a simple "something
 * changed" signal and re-read {@link #snapshot()} – this keeps the KitKat Views UI and the Wear
 * Compose UI equally simple.
 */
public final class LinkManager {

    public enum State { IDLE, LISTENING, CONNECTING, CONNECTED, BT_OFF, ERROR }

    public enum Dir { OUT, IN }

    public enum Status { QUEUED, RUNNING, DONE, FAILED }

    public static final class Item {
        public final Dir dir;
        public final int id;
        public final String name;
        public final long size;
        public final String mime;
        public volatile long done;
        public volatile Status status = Status.QUEUED;
        public volatile String message = "";
        final OutgoingFile source; // null for incoming

        Item(Dir dir, int id, String name, long size, String mime, OutgoingFile source) {
            this.dir = dir;
            this.id = id;
            this.name = name;
            this.size = size;
            this.mime = mime;
            this.source = source;
        }

        public int percent() {
            return size <= 0 ? (status == Status.DONE ? 100 : 0) : (int) (done * 100 / size);
        }
    }

    public static final class Snapshot {
        public final State state;
        public final String peer;
        public final String detail;
        public final List<Item> items;

        Snapshot(State state, String peer, String detail, List<Item> items) {
            this.state = state;
            this.peer = peer;
            this.detail = detail;
            this.items = items;
        }

        public int activeCount() {
            int n = 0;
            for (Item i : items) if (i.status == Status.QUEUED || i.status == Status.RUNNING) n++;
            return n;
        }

        public int failedOutgoing() {
            int n = 0;
            for (Item i : items) if (i.dir == Dir.OUT && i.status == Status.FAILED) n++;
            return n;
        }
    }

    public interface Observer {
        void onLinkChanged();
    }

    @SuppressLint("StaticFieldLeak") // application context only
    private static LinkManager instance;

    public static synchronized LinkManager get(Context ctx) {
        if (instance == null) instance = new LinkManager(ctx.getApplicationContext());
        return instance;
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final CopyOnWriteArrayList<Observer> observers = new CopyOnWriteArrayList<Observer>();
    private final LinkedList<Item> items = new LinkedList<Item>();
    private final BluetoothAdapter adapter;
    private final StagingIncomingHandler incomingHandler;
    private final PowerManager.WakeLock wakeLock;

    private volatile State state = State.IDLE;
    private volatile String peer;
    private volatile String detail = "";
    private volatile Session session;
    private volatile RfcommServer server;
    private volatile boolean serverWanted;
    private volatile BluetoothDevice lastDevice;
    private String localName = "W2Q";
    private boolean notifyPosted;

    private LinkManager(Context app) {
        this.app = app;
        this.adapter = BluetoothAdapter.getDefaultAdapter();
        this.incomingHandler = new StagingIncomingHandler(app, Publisher.forDevice());
        PowerManager pm = (PowerManager) app.getSystemService(Context.POWER_SERVICE);
        this.wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "w2q:transfer");
        this.wakeLock.setReferenceCounted(false);
        if (adapter == null) {
            state = State.ERROR;
            detail = "This device has no Bluetooth adapter";
        } else if (!adapter.isEnabled()) {
            state = State.BT_OFF;
        }
        app.registerReceiver(btStateReceiver, new IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED));
    }

    public void setLocalName(String name) {
        this.localName = name;
    }

    public BluetoothAdapter adapter() {
        return adapter;
    }

    public void addObserver(Observer o) {
        observers.addIfAbsent(o);
    }

    public void removeObserver(Observer o) {
        observers.remove(o);
    }

    public Snapshot snapshot() {
        List<Item> copy;
        synchronized (items) {
            copy = new ArrayList<Item>(items);
        }
        return new Snapshot(state, peer, detail, copy);
    }

    public boolean isConnected() {
        Session s = session;
        return s != null && !s.isClosed() && state == State.CONNECTED;
    }

    // ------------------------------------------------------------------ server (QIN)

    public synchronized void startServer() {
        serverWanted = true;
        if (adapter == null) return;
        if (server == null) {
            server = new RfcommServer(adapter, new RfcommServer.Callback() {
                @Override
                public boolean onAccepted(BluetoothSocket socket) {
                    if (isConnected()) return false;
                    attach(socket);
                    return true;
                }

                @Override
                public void onServerState(boolean listening, String message) {
                    if (isConnected()) return;
                    if (listening) setState(State.LISTENING, null, message);
                    else if (adapter.isEnabled()) setState(State.ERROR, null, message);
                    else setState(State.BT_OFF, null, message);
                }
            });
        }
        server.start();
    }

    public synchronized void stopServer() {
        serverWanted = false;
        if (server != null) server.stop();
        server = null;
        if (!isConnected()) setState(State.IDLE, null, "");
    }

    // ------------------------------------------------------------------ client (watch)

    public void connect(final BluetoothDevice device) {
        if (adapter == null) return;
        if (isConnected()) disconnect("switching device");
        lastDevice = device;
        setState(State.CONNECTING, safeName(device), "connecting…");
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    BluetoothSocket s = RfcommConnector.connect(adapter, device, new RfcommConnector.Progress() {
                        @Override
                        public void step(String message) {
                            setState(State.CONNECTING, safeName(device), message);
                        }
                    });
                    attach(s);
                } catch (IOException e) {
                    BtLog.w("connect failed", e);
                    setState(State.ERROR, safeName(device), e.getMessage());
                } catch (SecurityException e) {
                    setState(State.ERROR, safeName(device), "Bluetooth permission missing: " + e.getMessage());
                }
            }
        }, "w2q-connect");
        t.setDaemon(true);
        t.start();
    }

    public BluetoothDevice lastDevice() {
        return lastDevice;
    }

    public void reconnect() {
        BluetoothDevice d = lastDevice;
        if (d != null) connect(d);
    }

    public void disconnect(String reason) {
        Session s = session;
        if (s != null) s.close(reason);
    }

    // ------------------------------------------------------------------ transfers

    public void send(OutgoingFile f) {
        Session s = session;
        if (s == null || s.isClosed()) {
            Item it = new Item(Dir.OUT, -1, f.name(), f.size(), f.mime(), f);
            it.status = Status.FAILED;
            it.message = "not connected";
            addItem(it);
            return;
        }
        s.send(f); // item is created in onOutgoingQueued
    }

    /** Re-sends every failed outgoing item; resume makes this cheap after a drop. */
    public int retryFailed() {
        List<OutgoingFile> again = new ArrayList<OutgoingFile>();
        synchronized (items) {
            for (Item i : new ArrayList<Item>(items)) {
                if (i.dir == Dir.OUT && i.status == Status.FAILED && i.source != null) {
                    again.add(i.source);
                    items.remove(i);
                }
            }
        }
        for (OutgoingFile f : again) send(f);
        changed();
        return again.size();
    }

    public void cancel(Item item) {
        Session s = session;
        if (s == null) return;
        if (item.dir == Dir.OUT) s.cancelOutgoing(item.id);
        else s.cancelIncoming(item.id);
    }

    public void clearFinished() {
        synchronized (items) {
            for (Item i : new ArrayList<Item>(items)) {
                if (i.status == Status.DONE || i.status == Status.FAILED) items.remove(i);
            }
        }
        changed();
    }

    // ------------------------------------------------------------------ internals

    @SuppressLint("MissingPermission")
    private void attach(final BluetoothSocket socket) {
        final String name = safeName(socket.getRemoteDevice());
        try {
            Session s = new Session(socket.getInputStream(), socket.getOutputStream(), socket,
                    localName, incomingHandler, new SessionListener(), Session.DEFAULT_CHUNK);
            session = s;
            setState(State.CONNECTED, name, "handshake…");
            acquireWake();
            s.start();
        } catch (IOException e) {
            BtLog.w("attach failed", e);
            try {
                socket.close();
            } catch (IOException ignored) {
                // ignore
            }
            setState(State.ERROR, name, "socket error: " + e.getMessage());
        }
    }

    private final class SessionListener extends Session.Listener {
        @Override
        public void onConnected(String peerName) {
            BtLog.i("connected to " + peerName);
            setState(State.CONNECTED, peerName, "connected");
        }

        @Override
        public void onOutgoingQueued(int id, OutgoingFile f) {
            addItem(new Item(Dir.OUT, id, f.name(), f.size(), f.mime(), f));
        }

        @Override
        public void onOutgoingStarted(int id, OutgoingFile f, long resumeOffset) {
            Item i = find(Dir.OUT, id);
            if (i != null) {
                i.status = Status.RUNNING;
                i.done = resumeOffset;
                i.message = resumeOffset > 0 ? "resuming" : "";
            }
            changed();
        }

        @Override
        public void onOutgoingProgress(int id, OutgoingFile f, long done, long total) {
            Item i = find(Dir.OUT, id);
            if (i != null) i.done = done;
            changed();
        }

        @Override
        public void onOutgoingFinished(int id, OutgoingFile f, boolean ok, String message) {
            Item i = find(Dir.OUT, id);
            if (i == null) {
                i = new Item(Dir.OUT, id, f.name(), f.size(), f.mime(), f);
                addItem(i);
            }
            i.status = ok ? Status.DONE : Status.FAILED;
            if (ok) i.done = i.size;
            i.message = message == null ? "" : message;
            BtLog.i("send " + f.name() + ": " + (ok ? "OK " : "FAILED ") + message);
            changed();
        }

        @Override
        public void onIncomingStarted(FileOffer offer, long resumeOffset) {
            Item i = new Item(Dir.IN, offer.id, FileNames.sanitize(offer.name), offer.size, offer.mime, null);
            i.status = Status.RUNNING;
            i.done = resumeOffset;
            addItem(i);
        }

        @Override
        public void onIncomingProgress(FileOffer offer, long done) {
            Item i = find(Dir.IN, offer.id);
            if (i != null) i.done = done;
            changed();
        }

        @Override
        public void onIncomingFinished(FileOffer offer, boolean ok, String message) {
            Item i = find(Dir.IN, offer.id);
            if (i == null) {
                i = new Item(Dir.IN, offer.id, FileNames.sanitize(offer.name), offer.size, offer.mime, null);
                addItem(i);
            }
            i.status = ok ? Status.DONE : Status.FAILED;
            if (ok) i.done = i.size;
            i.message = message == null ? "" : message;
            if (ok && FileNames.unsupportedOnKitKat(offer.name, offer.mime)) {
                i.message += "  ⚠ format may not open on Android 4.4";
            }
            BtLog.i("receive " + offer.name + ": " + (ok ? "OK " : "FAILED ") + message);
            changed();
        }

        @Override
        public void onLog(String line) {
            BtLog.i(line);
        }

        @Override
        public void onClosed(String reason, Throwable error) {
            BtLog.w("session closed: " + reason, error);
            session = null;
            releaseWake();
            if (serverWanted && adapter != null && adapter.isEnabled()) {
                setState(State.LISTENING, null, "disconnected (" + reason + ") – waiting for watch");
            } else {
                setState(adapter != null && adapter.isEnabled() ? State.ERROR : State.BT_OFF,
                        peer, reason);
            }
        }
    }

    private final BroadcastReceiver btStateReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            int st = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR);
            if (st == BluetoothAdapter.STATE_TURNING_OFF || st == BluetoothAdapter.STATE_OFF) {
                BtLog.i("Bluetooth turned off");
                Session s = session;
                if (s != null) s.close("Bluetooth turned off");
                setState(State.BT_OFF, null, "Bluetooth is off");
            } else if (st == BluetoothAdapter.STATE_ON) {
                BtLog.i("Bluetooth turned on");
                if (serverWanted) {
                    // Bluedroid needs a fresh server socket after a toggle.
                    synchronized (LinkManager.this) {
                        if (server != null) server.stop();
                        server = null;
                    }
                    startServer();
                } else {
                    setState(State.IDLE, null, "");
                }
            }
        }
    };

    private void acquireWake() {
        try {
            // Safety timeout: never hold the CPU awake for more than 2 h even if something leaks.
            wakeLock.acquire(2 * 60 * 60 * 1000L);
        } catch (SecurityException e) {
            BtLog.w("WAKE_LOCK missing", e);
        }
    }

    private void releaseWake() {
        try {
            if (wakeLock.isHeld()) wakeLock.release();
        } catch (RuntimeException ignored) {
            // ignore
        }
    }

    private void addItem(Item i) {
        synchronized (items) {
            items.addFirst(i);
            while (items.size() > 100) items.removeLast();
        }
        changed();
    }

    private Item find(Dir dir, int id) {
        synchronized (items) {
            for (Item i : items) if (i.dir == dir && i.id == id) return i;
        }
        return null;
    }

    private void setState(State s, String peerName, String detailText) {
        state = s;
        if (peerName != null || s == State.LISTENING || s == State.IDLE) peer = peerName;
        detail = detailText == null ? "" : detailText;
        changed();
    }

    /** Coalesces bursts of progress updates into one UI refresh per frame-ish. */
    private void changed() {
        synchronized (this) {
            if (notifyPosted) return;
            notifyPosted = true;
        }
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                synchronized (LinkManager.this) {
                    notifyPosted = false;
                }
                for (Observer o : observers) o.onLinkChanged();
            }
        }, 100);
    }

    @SuppressLint("MissingPermission")
    static String safeName(BluetoothDevice d) {
        if (d == null) return null;
        try {
            String n = d.getName();
            return n != null ? n : d.getAddress();
        } catch (SecurityException e) {
            return d.getAddress();
        }
    }
}
