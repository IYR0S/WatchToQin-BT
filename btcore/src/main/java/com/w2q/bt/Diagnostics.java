package com.w2q.bt;

import android.annotation.SuppressLint;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.PowerManager;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** On-device self check shown on the Diagnostics screen of both apps. */
public final class Diagnostics {
    private Diagnostics() {}

    public enum Level { OK, WARN, FAIL }

    public static final class Check {
        public final Level level;
        public final String text;

        Check(Level level, String text) {
            this.level = level;
            this.text = text;
        }
    }

    /**
     * @param missingPermissions runtime permissions the app could not obtain (may be empty)
     * @param isServer           true on the QIN (listening side)
     */
    @SuppressLint("MissingPermission")
    public static List<Check> run(Context ctx, List<String> missingPermissions, boolean isServer) {
        List<Check> out = new ArrayList<Check>();
        BluetoothAdapter a = BluetoothAdapter.getDefaultAdapter();
        if (a == null) {
            out.add(new Check(Level.FAIL, ctx.getString(R.string.w2q_diag_no_bt)));
            return out;
        }
        out.add(a.isEnabled()
                ? new Check(Level.OK, ctx.getString(R.string.w2q_diag_bt_on))
                : new Check(Level.FAIL, ctx.getString(R.string.w2q_diag_bt_off)));

        for (String p : missingPermissions) {
            out.add(new Check(Level.FAIL, ctx.getString(R.string.w2q_diag_perm_missing, shortPerm(p))));
        }
        if (missingPermissions.isEmpty()) {
            out.add(new Check(Level.OK, ctx.getString(R.string.w2q_diag_perms_ok)));
        }

        if (a.isEnabled() && missingPermissions.isEmpty()) {
            try {
                String name = a.getName();
                String mac = a.getAddress(); // real MAC on 4.4; 02:00:00:00:00:00 on 6.0+
                if (Build.VERSION.SDK_INT < 23) {
                    out.add(new Check(Level.OK, ctx.getString(R.string.w2q_diag_identity, name, mac)));
                } else {
                    out.add(new Check(Level.OK, ctx.getString(R.string.w2q_diag_identity_name, name)));
                }
                if (isServer) {
                    boolean discoverable = a.getScanMode() == BluetoothAdapter.SCAN_MODE_CONNECTABLE_DISCOVERABLE;
                    out.add(discoverable
                            ? new Check(Level.OK, ctx.getString(R.string.w2q_diag_discoverable))
                            : new Check(Level.WARN, ctx.getString(R.string.w2q_diag_not_discoverable)));
                }
                Set<BluetoothDevice> bonded = a.getBondedDevices();
                int n = bonded == null ? 0 : bonded.size();
                out.add(new Check(n > 0 ? Level.OK : Level.WARN,
                        ctx.getString(R.string.w2q_diag_bonded, n)));
                if (a.isDiscovering()) {
                    out.add(new Check(Level.WARN, ctx.getString(R.string.w2q_diag_discovering)));
                }
            } catch (SecurityException e) {
                out.add(new Check(Level.FAIL, ctx.getString(R.string.w2q_diag_perm_missing, e.getMessage())));
            }
        }

        // Storage
        File base = ctx.getExternalFilesDir(null);
        if (base == null) base = ctx.getFilesDir();
        long free = base.getUsableSpace();
        out.add(new Check(free > 50L * 1024 * 1024 ? Level.OK : free > 10L * 1024 * 1024 ? Level.WARN : Level.FAIL,
                ctx.getString(R.string.w2q_diag_storage, FileNames.humanSize(free))));
        if (Build.VERSION.SDK_INT < 29
                && !Environment.MEDIA_MOUNTED.equals(Environment.getExternalStorageState())) {
            out.add(new Check(Level.WARN, ctx.getString(R.string.w2q_diag_storage_unmounted)));
        }

        // Power
        PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
        if (Build.VERSION.SDK_INT >= 21 && pm != null && pm.isPowerSaveMode()) {
            out.add(new Check(Level.WARN, ctx.getString(R.string.w2q_diag_power_save)));
        }
        if (Build.VERSION.SDK_INT >= 23 && pm != null
                && !pm.isIgnoringBatteryOptimizations(ctx.getPackageName())) {
            out.add(new Check(Level.WARN, ctx.getString(R.string.w2q_diag_battery_opt)));
        }

        out.add(new Check(Level.OK, ctx.getString(R.string.w2q_diag_device,
                Build.MANUFACTURER + " " + Build.MODEL, Build.VERSION.RELEASE, Build.VERSION.SDK_INT)));
        return out;
    }

    private static String shortPerm(String p) {
        int dot = p.lastIndexOf('.');
        return dot >= 0 ? p.substring(dot + 1) : p;
    }

    /** Maps an English engine/connector error to a localized, actionable hint (or null). */
    public static String hintFor(Context ctx, String reason) {
        if (reason == null) return null;
        String r = reason.toLowerCase();
        if (r.contains("read failed") || r.contains("did not answer") || r.contains("service discovery")
                || r.contains("service not found")) {
            return ctx.getString(R.string.w2q_hint_qin_not_listening);
        }
        if (r.contains("refused") || r.contains("pairing") || r.contains("auth")) {
            return ctx.getString(R.string.w2q_hint_pairing);
        }
        if (r.contains("timed out")) return ctx.getString(R.string.w2q_hint_timeout);
        if (r.contains("storage") || r.contains("enospc") || r.contains("no space")) {
            return ctx.getString(R.string.w2q_hint_storage);
        }
        if (r.contains("crc") || r.contains("magic") || r.contains("frame")) {
            return ctx.getString(R.string.w2q_hint_corruption);
        }
        if (r.contains("protocol version")) return ctx.getString(R.string.w2q_hint_version);
        if (r.contains("bluetooth is off") || r.contains("turned off")) return ctx.getString(R.string.w2q_hint_bt_off);
        if (r.contains("permission")) return ctx.getString(R.string.w2q_hint_permission);
        if (r.contains("not responding")) return ctx.getString(R.string.w2q_hint_stack);
        if (r.contains("size changed") || r.contains("shorter")) return ctx.getString(R.string.w2q_hint_file_changed);
        return null;
    }
}
