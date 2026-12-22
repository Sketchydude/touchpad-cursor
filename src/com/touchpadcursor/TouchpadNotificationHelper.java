package com.touchpadcursor;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.Icon;
import android.os.Build;

/**
 * Manages the persistent control notification with Pause/Resume, Settings, and Exit actions.
 * All actions dispatch broadcasts handled by TouchpadActionReceiver.
 * Uses only POST_NOTIFICATIONS (no foreground service permission required).
 */
public final class TouchpadNotificationHelper {

    public static final String CHANNEL_ID = "touchpad_cursor_control";
    public static final int NOTIFICATION_ID = 1001;

    private final Context context;
    private final NotificationManager notificationManager;

    public TouchpadNotificationHelper(Context context) {
        this.context = context.getApplicationContext();
        this.notificationManager = (NotificationManager)
                this.context.getSystemService(Context.NOTIFICATION_SERVICE);
        ensureChannel();
    }

    private void ensureChannel() {
        if (notificationManager == null) {
            return;
        }
        NotificationChannel channel = new NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription(context.getString(R.string.notif_channel_desc));
        channel.setShowBadge(false);
        channel.setSound(null, null);
        channel.enableVibration(false);
        notificationManager.createNotificationChannel(channel);
    }

    public boolean canPostNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            return context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    public void showOrUpdate(boolean pausedByUser, boolean pausedByKeyboard, InjectionMode mode) {
        if (notificationManager == null || !canPostNotifications()) {
            return;
        }

        String title;
        if (pausedByUser) {
            title = context.getString(R.string.notif_title_paused);
        } else if (pausedByKeyboard) {
            title = context.getString(R.string.notif_title_keyboard);
        } else {
            title = context.getString(R.string.notif_title_active);
        }

        String modeText = (mode == InjectionMode.MOUSE_BRIDGE)
                ? context.getString(R.string.injection_mode_mouse_bridge)
                : context.getString(R.string.injection_mode_split_hole);

        PendingIntent togglePi = createActionPendingIntent(
                TouchpadActionReceiver.ACTION_TOGGLE_PAUSE, 101);
        PendingIntent settingsPi = createActionPendingIntent(
                TouchpadActionReceiver.ACTION_OPEN_SETTINGS, 102);
        PendingIntent exitPi = createActionPendingIntent(
                TouchpadActionReceiver.ACTION_EXIT, 103);

        String toggleLabel = pausedByUser
                ? context.getString(R.string.notif_action_resume)
                : context.getString(R.string.notif_action_pause);

        Icon emptyIcon = Icon.createWithResource(context, R.drawable.ic_notification);

        Notification.Action toggleAction = new Notification.Action.Builder(
                emptyIcon, toggleLabel, togglePi).build();
        Notification.Action settingsAction = new Notification.Action.Builder(
                emptyIcon, context.getString(R.string.notif_action_settings), settingsPi).build();
        Notification.Action exitAction = new Notification.Action.Builder(
                emptyIcon, context.getString(R.string.notif_action_exit), exitPi).build();

        Notification notification = new Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(title)
                .setContentText(modeText)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(settingsPi)
                .addAction(toggleAction)
                .addAction(settingsAction)
                .addAction(exitAction)
                .build();

        try {
            notificationManager.notify(NOTIFICATION_ID, notification);
        } catch (SecurityException se) {
            Diag.error("Notification", "POST_NOTIFICATIONS denied during notify", se);
        }
    }

    public void cancel() {
        if (notificationManager != null) {
            notificationManager.cancel(NOTIFICATION_ID);
        }
    }

    private PendingIntent createActionPendingIntent(String action, int requestCode) {
        Intent intent = new Intent(context, TouchpadActionReceiver.class);
        intent.setAction(action);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(context, requestCode, intent, flags);
    }
}
