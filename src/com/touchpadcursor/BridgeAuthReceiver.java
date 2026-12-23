package com.touchpadcursor;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/**
 * Receives the per-session 256-bit authentication token directly from MouseBridgeDaemon (UID 2000).
 *
 * Protected in AndroidManifest.xml with android:permission="android.permission.DUMP", which is
 * held by shell (ADB) and system components, and NEVER granted to third-party untrusted apps.
 */
public final class BridgeAuthReceiver extends BroadcastReceiver {

    private static final long RECONNECT_DEBOUNCE_MS = 500L;
    private static long lastReconnectRequestMs = 0L;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        if (!BridgeAuthUtil.ACTION_BRIDGE_TOKEN.equals(intent.getAction())) {
            return;
        }
        String token = intent.getStringExtra(BridgeAuthUtil.EXTRA_TOKEN);
        if (!BridgeAuthUtil.isValidTokenFormat(token)) {
            return;
        }
        TouchpadPrefs prefs = new TouchpadPrefs(context);
        String existing = prefs.getBridgeAuthToken();
        boolean unchanged = token.equals(existing);
        if (!unchanged) {
            prefs.setBridgeAuthToken(token);
        }
        setResultCode(Activity.RESULT_OK);

        MouseBridgeClient.Status currentStatus = TouchpadAccessibilityService.getBridgeStatus();
        if (unchanged && (currentStatus == MouseBridgeClient.Status.CONNECTED
                || currentStatus == MouseBridgeClient.Status.CONNECTED_NO_EVDEV)) {
            return;
        }

        long now = SystemClock.elapsedRealtime();
        synchronized (BridgeAuthReceiver.class) {
            if (unchanged && lastReconnectRequestMs > 0L
                    && (now - lastReconnectRequestMs) < RECONNECT_DEBOUNCE_MS) {
                return;
            }
            lastReconnectRequestMs = now;
        }
        TouchpadAccessibilityService.requestBridgeReconnect();
    }
}
