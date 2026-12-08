package com.w2q.bt;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;

import java.io.IOException;

/**
 * Client-side RFCOMM connect with the fallbacks that real devices need.
 *
 * <ol>
 *   <li><b>Insecure</b> socket by service UUID – no pairing dialog. Preferred, because pairing
 *   a Galaxy Watch with a second "phone" is awkward and the QIN has no touch screen.</li>
 *   <li><b>Secure</b> socket by UUID – triggers SSP pairing if the insecure link is refused
 *   (some firmware forbids unauthenticated RFCOMM).</li>
 *   <li>Refresh the remote SDP cache ({@code fetchUuidsWithSdp}) and retry – after the QIN app
 *   restarts, its RFCOMM channel number can change while the watch still has the old SDP
 *   record cached, giving "read failed, socket might closed or timeout, read ret: -1".</li>
 * </ol>
 * Discovery is always cancelled first: an active inquiry starves the connection and is the
 * #1 cause of slow/failed connects on Android.
 */
public final class RfcommConnector {
    private RfcommConnector() {}

    public interface Progress {
        void step(String message);
    }

    @SuppressLint("MissingPermission")
    public static BluetoothSocket connect(BluetoothAdapter adapter, BluetoothDevice device, Progress p)
            throws IOException {
        IOException last = null;
        for (int round = 0; round < 2; round++) {
            safeCancelDiscovery(adapter);
            // 1) insecure
            try {
                p.step("connecting (insecure)… " + round);
                return open(device.createInsecureRfcommSocketToServiceRecord(BtConfig.SERVICE_UUID));
            } catch (IOException e) {
                last = e;
                BtLog.w("insecure connect failed", e);
            }
            sleep(600);
            // 2) secure (may show a pairing prompt on both devices)
            try {
                p.step("connecting (secure / pairing)… " + round);
                return open(device.createRfcommSocketToServiceRecord(BtConfig.SERVICE_UUID));
            } catch (IOException e) {
                last = e;
                BtLog.w("secure connect failed", e);
            }
            // 3) refresh stale SDP cache, then loop again
            if (round == 0) {
                p.step("refreshing service record…");
                try {
                    device.fetchUuidsWithSdp();
                } catch (RuntimeException e) {
                    BtLog.w("fetchUuidsWithSdp failed", e);
                }
                sleep(2500);
            }
        }
        throw new IOException(describe(last), last);
    }

    private static BluetoothSocket open(BluetoothSocket s) throws IOException {
        try {
            s.connect();
            return s;
        } catch (IOException e) {
            try {
                s.close();
            } catch (IOException ignored) {
                // ignore
            }
            throw e;
        }
    }

    @SuppressLint("MissingPermission")
    private static void safeCancelDiscovery(BluetoothAdapter adapter) {
        try {
            if (adapter.isDiscovering()) adapter.cancelDiscovery();
        } catch (SecurityException e) {
            BtLog.w("cancelDiscovery not permitted", e);
        }
    }

    static String describe(IOException e) {
        String m = e == null || e.getMessage() == null ? "" : e.getMessage();
        if (m.contains("read failed") || m.contains("timeout")) {
            return "QIN did not answer. Open W2Q on the QIN, make sure it shows 'Waiting for watch', "
                    + "then retry. (" + m + ")";
        }
        if (m.contains("Service discovery failed")) {
            return "W2Q service not found on the device – is the QIN app open? (" + m + ")";
        }
        if (m.contains("refused") || m.contains("auth")) {
            return "Connection refused / pairing rejected. Pair both devices in Bluetooth settings "
                    + "and retry. (" + m + ")";
        }
        return "Bluetooth connect failed: " + m;
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
