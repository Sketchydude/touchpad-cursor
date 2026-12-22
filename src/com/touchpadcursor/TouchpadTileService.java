package com.touchpadcursor;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Native Android Quick Settings tile allowing one-tap toggle of Touchpad Mode directly from the
 * system shade without opening the app. Requires zero extra permissions (API 24+).
 */
public final class TouchpadTileService extends TileService {

    public static void requestTileSync(Context context) {
        if (context == null) {
            return;
        }
        try {
            TileService.requestListeningState(
                    context.getApplicationContext(),
                    new ComponentName(context.getApplicationContext(), TouchpadTileService.class));
        } catch (Throwable t) {
            Diag.error("Tile", "requestListeningState failed", t);
        }
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        syncTileState();
    }

    @Override
    public void onClick() {
        super.onClick();
        if (!TouchpadAccessibilityService.isServiceRunning()) {
            openSettingsFromTile();
            return;
        }
        TouchpadAccessibilityService.toggleFromQuickSettings();
        syncTileState();
    }

    private void syncTileState() {
        Tile tile = getQsTile();
        if (tile == null) {
            return;
        }
        TouchpadSessionState.TileState state =
                TouchpadAccessibilityService.getQuickSettingsTileState();

        tile.setLabel(getString(R.string.tile_label));
        if (state == TouchpadSessionState.TileState.SETUP) {
            tile.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle(getString(R.string.tile_subtitle_setup));
            }
        } else if (state == TouchpadSessionState.TileState.ACTIVE) {
            tile.setState(Tile.STATE_ACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle(getString(R.string.tile_subtitle_active));
            }
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29) {
                tile.setSubtitle(getString(R.string.tile_subtitle_inactive));
            }
        }
        tile.updateTile();
    }

    @SuppressWarnings("deprecation")
    private void openSettingsFromTile() {
        Intent intent = new Intent(this, SettingsActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent pi = PendingIntent.getActivity(
                    this, 301, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(intent);
        }
    }
}
