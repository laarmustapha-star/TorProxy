package com.example.proxyclient.service;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

import androidx.core.app.NotificationCompat;

import com.example.proxyclient.R;
import com.example.proxyclient.ui.MainActivity;

public class ForegroundNotificationHelper {

    public static final String CHANNEL_ID = "proxy_connection";
    public static final int NOTIFICATION_ID = 2001;

    private final Context context;
    private final NotificationManager notificationManager;
    private String lastNotificationFingerprint = null;

    public ForegroundNotificationHelper(Context context) {
        this.context = context.getApplicationContext();
        this.notificationManager = context.getSystemService(NotificationManager.class);
        ensureChannel();
    }

    public Notification build(ConnectionSnapshot snapshot) {
        PendingIntent openApp = PendingIntent.getActivity(
                context,
                100,
                new Intent(context, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        PendingIntent disconnect = PendingIntent.getService(
                context,
                101,
                ProxyVpnService.createDisconnectIntent(context),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );

        String title = context.getString(R.string.notification_title);
        String body = (snapshot.detail == null ? snapshot.state.name() : snapshot.detail) + " · " + (snapshot.currentProfileName == null ? context.getString(R.string.app_name) : snapshot.currentProfileName);

        return new NotificationCompat.Builder(context, CHANNEL_ID)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(openApp)
                .setOngoing(snapshot.state != ConnectionState.IDLE && snapshot.state != ConnectionState.ERROR)
                .setOnlyAlertOnce(true)
                .addAction(0, context.getString(R.string.disconnect), disconnect)
                .build();
    }

    public synchronized void notifySnapshot(ConnectionSnapshot snapshot) {
        String fingerprint = snapshot.state + "|" + String.valueOf(snapshot.currentProfileName) + "|"
                + String.valueOf(snapshot.detail) + "|" + String.valueOf(snapshot.lastError);
        if (fingerprint.equals(lastNotificationFingerprint)) {
            return;
        }
        lastNotificationFingerprint = fingerprint;
        notificationManager.notify(NOTIFICATION_ID, build(snapshot));
    }

    private void ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel channel = new NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.notification_channel_name),
                    NotificationManager.IMPORTANCE_LOW
            );
            channel.setDescription(context.getString(R.string.notification_channel_description));
            notificationManager.createNotificationChannel(channel);
        }
    }
}
