package com.w2q.qin;

import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

import com.w2q.bt.LinkManager;

/**
 * Foreground service that keeps the RFCOMM listener alive while the QIN screen is off or the
 * user is in another app. Without it KitKat's low-memory killer reclaims the process (the QIN
 * has very little RAM) and the watch gets "read failed, socket might closed".
 */
public class TransferService extends Service implements LinkManager.Observer {
    static final String ACTION_STOP = "com.w2q.qin.STOP";
    private static final int NOTIF_ID = 1;

    public static void start(Context ctx) {
        ctx.startService(new Intent(ctx, TransferService.class));
    }

    public static void stop(Context ctx) {
        ctx.startService(new Intent(ctx, TransferService.class).setAction(ACTION_STOP));
    }

    private LinkManager link;

    @Override
    public void onCreate() {
        super.onCreate();
        link = LinkManager.get(this);
        link.setLocalName(Build.MANUFACTURER + " " + Build.MODEL);
        link.addObserver(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            link.disconnect("stopped on QIN");
            link.stopServer();
            stopForeground(true);
            stopSelf();
            return START_NOT_STICKY;
        }
        startForeground(NOTIF_ID, buildNotification());
        link.startServer();
        return START_STICKY;
    }

    @Override
    public void onLinkChanged() {
        android.app.NotificationManager nm =
                (android.app.NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        nm.notify(NOTIF_ID, buildNotification());
    }

    private Notification buildNotification() {
        LinkManager.Snapshot s = link.snapshot();
        String text = UiText.state(this, s);
        int active = s.activeCount();
        if (active > 0) text += " · " + getString(R.string.active_transfers, active);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class), PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(this)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(open)
                .setOngoing(true)
                .build();
    }

    @Override
    public void onDestroy() {
        link.removeObserver(this);
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
