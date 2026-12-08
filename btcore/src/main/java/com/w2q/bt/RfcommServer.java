package com.w2q.bt;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothServerSocket;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;

/**
 * RFCOMM listener (runs on the QIN). Accepts one peer at a time; extra connections are closed.
 *
 * KitKat (Bluedroid) quirks handled here:
 * <ul>
 *   <li>{@code listenUsing…} fails with "Error: -1"/"bt socket closed" if the previous server
 *   socket was not closed, or right after Bluetooth was toggled. We retry with back-off.</li>
 *   <li>{@code accept()} has no timeout and only returns when closed – {@link #stop()} closes
 *   the server socket from another thread to unblock it.</li>
 * </ul>
 * Insecure listening is used so the watch can connect without pairing. A client that insists on
 * a secure link will still be accepted; Android pairs first and then delivers the socket.
 */
public final class RfcommServer {

    public interface Callback {
        /** Return true if the socket was taken, false to have it closed (busy). */
        boolean onAccepted(BluetoothSocket socket);

        void onServerState(boolean listening, String message);
    }

    private final BluetoothAdapter adapter;
    private final Callback callback;
    private volatile boolean running;
    private volatile BluetoothServerSocket serverSocket;
    private Thread thread;

    public RfcommServer(BluetoothAdapter adapter, Callback callback) {
        this.adapter = adapter;
        this.callback = callback;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "w2q-rfcomm-server");
        thread.setDaemon(true);
        thread.start();
    }

    public boolean isRunning() {
        return running;
    }

    public synchronized void stop() {
        running = false;
        closeServer();
        if (thread != null) thread.interrupt();
        thread = null;
    }

    @SuppressLint("MissingPermission")
    private void loop() {
        int failures = 0;
        while (running) {
            if (!adapter.isEnabled()) {
                callback.onServerState(false, "Bluetooth is off");
                sleep(2000);
                continue;
            }
            try {
                serverSocket = adapter.listenUsingInsecureRfcommWithServiceRecord(
                        BtConfig.SERVICE_NAME, BtConfig.SERVICE_UUID);
                failures = 0;
                callback.onServerState(true, "waiting for watch");
                BtLog.i("RFCOMM server listening");
                while (running) {
                    BluetoothSocket s = serverSocket.accept();
                    BtLog.i("accepted connection from " + safeName(s));
                    if (!callback.onAccepted(s)) {
                        BtLog.i("busy – closing extra connection");
                        try {
                            s.close();
                        } catch (IOException ignored) {
                            // ignore
                        }
                    }
                }
            } catch (IOException e) {
                closeServer();
                if (!running) break;
                failures++;
                BtLog.w("server socket error #" + failures, e);
                callback.onServerState(false, failures >= 5
                        ? "Bluetooth stack not responding – turn Bluetooth off and on (or reboot QIN)"
                        : "restarting listener…");
                sleep(Math.min(15000, 1000L * failures * failures));
            }
        }
        closeServer();
        callback.onServerState(false, "stopped");
    }

    private void closeServer() {
        BluetoothServerSocket s = serverSocket;
        serverSocket = null;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
                // ignore
            }
        }
    }

    @SuppressLint("MissingPermission")
    private static String safeName(BluetoothSocket s) {
        try {
            return s.getRemoteDevice().getName() + " / " + s.getRemoteDevice().getAddress();
        } catch (RuntimeException e) {
            return "?";
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
