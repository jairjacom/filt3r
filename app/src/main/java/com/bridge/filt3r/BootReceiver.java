package com.bridge.filt3r;

import android.app.ForegroundServiceStartNotAllowedException;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;

/**
 * Starts the VPN again after the phone restarts, when the user switched "Re-start filt3r" on and the VPN was
 * wanted before. If it cannot start (VPN permission gone, Android refuses a start from here, or the service
 * starts but finds no node), a notification says so, so the phone never looks protected when it is not.
 */
public class BootReceiver extends BroadcastReceiver {

    private static final int NOTIFICATION_ID = 2;
    private static final String CHANNEL_ID = "reconnect";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        Settings settings = new Settings(context);
        if (!settings.restartAfterBoot() || !settings.wantsRunning()) {
            return;
        }
        if (VpnService.prepare(context) != null) {
            notifyNotReconnected(context); // consent has gone: only an activity can ask for it again
            return;
        }
        try {
            // A second start while Android's own Always-on VPN is starting the service is ignored by the service.
            context.startForegroundService(new Intent(context, Filt3rVpnService.class)
                    .putExtra(Filt3rVpnService.EXTRA_FROM_BOOT, true));
        } catch (ForegroundServiceStartNotAllowedException e) {
            notifyNotReconnected(context);
        }
    }

    /** Tells the user the VPN is not back; tapping it opens the app and connects, asking for VPN permission if it must. */
    static void notifyNotReconnected(Context context) {
        NotificationManager nm = context.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(
                CHANNEL_ID, context.getString(R.string.boot_reconnect_channel), NotificationManager.IMPORTANCE_HIGH));
        PendingIntent tap = PendingIntent.getActivity(context, 0, MainActivity.connectIntent(context),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        nm.notify(NOTIFICATION_ID, new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_tile)
                .setContentTitle(context.getString(R.string.boot_reconnect_title))
                .setContentText(context.getString(R.string.boot_reconnect_text))
                .setCategory(Notification.CATEGORY_ERROR)
                .setContentIntent(tap)
                .setAutoCancel(true)
                .build());
    }

    /** Removes the notice above once a start is under way. */
    static void cancelNotice(Context context) {
        context.getSystemService(NotificationManager.class).cancel(NOTIFICATION_ID);
    }
}
