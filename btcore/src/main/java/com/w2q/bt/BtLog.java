package com.w2q.bt;

import android.util.Log;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;

/** In-memory ring log shown on the "Diagnostics" screen so field problems can be read on-device. */
public final class BtLog {
    private static final String TAG = "W2Q";
    private static final int MAX = 300;
    private static final LinkedList<String> LINES = new LinkedList<String>();
    private static final SimpleDateFormat FMT = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private BtLog() {}

    public static void i(String msg) {
        Log.i(TAG, msg);
        add(msg);
    }

    public static void w(String msg, Throwable t) {
        Log.w(TAG, msg, t);
        add(msg + (t != null ? " (" + t.getClass().getSimpleName() + ": " + t.getMessage() + ")" : ""));
    }

    private static synchronized void add(String msg) {
        LINES.addFirst(FMT.format(new Date()) + "  " + msg);
        while (LINES.size() > MAX) LINES.removeLast();
    }

    public static synchronized List<String> snapshot() {
        return new ArrayList<String>(LINES);
    }
}
