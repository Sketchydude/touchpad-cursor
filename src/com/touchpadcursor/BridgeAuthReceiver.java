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
        TouchpadPrefs prefs = new TouchpadPrefs(context);
        String existing = prefs.getBridgeAuthToken();
        MouseBridgeClient.Status currentStatus = TouchpadAccessibilityService.getBridgeStatus();
        long now = SystemClock.elapsedRealtime();

        BridgeAuthUtil.TokenActionDecision decision;
        synchronized (BridgeAuthReceiver.class) {
            decision = BridgeAuthUtil.decideTokenAction(
                    token, existing, currentStatus, now, lastReconnectRequestMs);
            if (!decision.acceptToken) {
                return;
            }
            if (decision.requestReconnect) {
                lastReconnectRequestMs = now;
            }
        }

        if (decision.saveToPrefs) {
            prefs.setBridgeAuthToken(token);
        }
        setResultCode(Activity.RESULT_OK);
        if (decision.requestReconnect) {
            TouchpadAccessibilityService.requestBridgeReconnect();
        }
    }
}
