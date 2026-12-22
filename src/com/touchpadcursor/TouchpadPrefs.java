package com.touchpadcursor;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Centralized SharedPreferences access and validation for all persistent settings.
 */
public final class TouchpadPrefs {

    public static final String PREFS_NAME = "touchpad_cursor_prefs";

    public static final String KEY_ENABLED = "pref_enabled";
    public static final String KEY_AUTO_LANDSCAPE = "pref_auto_landscape";
    public static final String KEY_SENSITIVITY = "pref_sensitivity";
    public static final String KEY_SCROLL_SPEED = "pref_scroll_speed";
    public static final String KEY_MARGIN_DP = "pref_margin_dp";
    public static final String KEY_INVERT_SCROLL = "pref_invert_scroll";
    public static final String KEY_SHOW_BORDER = "pref_show_border";
    public static final String KEY_SHOW_CLICK_RING = "pref_show_click_ring";
    public static final String KEY_PAUSE_ON_KEYBOARD = "pref_pause_on_keyboard";
    public static final String KEY_RIGHT_CLICK_MODE = "pref_right_click_mode";
    public static final String KEY_SCROLL_MODE = "pref_scroll_mode";
    public static final String KEY_DRAG_MODE = "pref_drag_mode";
    public static final String KEY_DOUBLE_TAP_CLICK_DELAY_MS = "pref_double_tap_click_delay_ms";
    public static final String KEY_INJECTION_MODE_CACHE = "pref_injection_mode_cache";
    public static final String KEY_BRIDGE_AUTH_TOKEN = "pref_bridge_auth_token";
    public static final String KEY_VERBOSE_DIAG = "pref_verbose_diag";

    public static final String RIGHT_CLICK_TWO_FINGERS = "two_fingers";
    public static final String RIGHT_CLICK_LONG_PRESS = "long_press";

    public static final String SCROLL_MODE_LIVE_HYBRID = "live_hybrid";
    public static final String SCROLL_MODE_EXACT_GESTURE = "exact_gesture";

    public static final String DRAG_MODE_DOUBLE_TAP_HOLD = "double_tap_hold";
    public static final String DRAG_MODE_SINGLE_HOLD = "single_hold";

    public static final float DEFAULT_SENSITIVITY = 1.6f;
    public static final float MIN_SENSITIVITY = 0.3f;
    public static final float MAX_SENSITIVITY = 5.0f;

    public static final float DEFAULT_SCROLL_SPEED = 1.0f;
    public static final float MIN_SCROLL_SPEED = 0.2f;
    public static final float MAX_SCROLL_SPEED = 3.0f;

    public static final int DEFAULT_MARGIN_DP = 24;
    public static final int MIN_MARGIN_DP = 4;
    public static final int MAX_MARGIN_DP = 80;

    public static final int DEFAULT_DOUBLE_TAP_CLICK_DELAY_MS = 180;
    public static final int MIN_DOUBLE_TAP_CLICK_DELAY_MS = 0;
    public static final int MAX_DOUBLE_TAP_CLICK_DELAY_MS = 350;
    public static final int STEP_DOUBLE_TAP_CLICK_DELAY_MS = 10;

    private final SharedPreferences prefs;

    public TouchpadPrefs(Context context) {
        this.prefs = context.getApplicationContext()
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public SharedPreferences raw() {
        return prefs;
    }

    public boolean isEnabled() {
        return prefs.getBoolean(KEY_ENABLED, false);
    }

    public void setEnabled(boolean enabled) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply();
    }

    public boolean isAutoLandscape() {
        return prefs.getBoolean(KEY_AUTO_LANDSCAPE, false);
    }

    public void setAutoLandscape(boolean autoLandscape) {
        prefs.edit().putBoolean(KEY_AUTO_LANDSCAPE, autoLandscape).apply();
    }

    public float getSensitivity() {
        float val = prefs.getFloat(KEY_SENSITIVITY, DEFAULT_SENSITIVITY);
        return clampFloat(val, MIN_SENSITIVITY, MAX_SENSITIVITY);
    }

    public void setSensitivity(float sensitivity) {
        float clamped = clampFloat(sensitivity, MIN_SENSITIVITY, MAX_SENSITIVITY);
        prefs.edit().putFloat(KEY_SENSITIVITY, clamped).apply();
    }

    public float getScrollSpeed() {
        float val = prefs.getFloat(KEY_SCROLL_SPEED, DEFAULT_SCROLL_SPEED);
        return clampFloat(val, MIN_SCROLL_SPEED, MAX_SCROLL_SPEED);
    }

    public void setScrollSpeed(float scrollSpeed) {
        float clamped = clampFloat(scrollSpeed, MIN_SCROLL_SPEED, MAX_SCROLL_SPEED);
        prefs.edit().putFloat(KEY_SCROLL_SPEED, clamped).apply();
    }

    public int getMarginDp() {
        int val = prefs.getInt(KEY_MARGIN_DP, DEFAULT_MARGIN_DP);
        return Math.max(MIN_MARGIN_DP, Math.min(MAX_MARGIN_DP, val));
    }

    public void setMarginDp(int marginDp) {
        int clamped = Math.max(MIN_MARGIN_DP, Math.min(MAX_MARGIN_DP, marginDp));
        prefs.edit().putInt(KEY_MARGIN_DP, clamped).apply();
    }

    public boolean isInvertScroll() {
        return prefs.getBoolean(KEY_INVERT_SCROLL, false);
    }

    public void setInvertScroll(boolean invertScroll) {
        prefs.edit().putBoolean(KEY_INVERT_SCROLL, invertScroll).apply();
    }

    public boolean isShowBorder() {
        return prefs.getBoolean(KEY_SHOW_BORDER, true);
    }

    public void setShowBorder(boolean showBorder) {
        prefs.edit().putBoolean(KEY_SHOW_BORDER, showBorder).apply();
    }

    public boolean isShowClickRing() {
        return prefs.getBoolean(KEY_SHOW_CLICK_RING, true);
    }

    public void setShowClickRing(boolean showClickRing) {
        prefs.edit().putBoolean(KEY_SHOW_CLICK_RING, showClickRing).apply();
    }

    public boolean isPauseOnKeyboard() {
        return prefs.getBoolean(KEY_PAUSE_ON_KEYBOARD, true);
    }

    public void setPauseOnKeyboard(boolean pauseOnKeyboard) {
        prefs.edit().putBoolean(KEY_PAUSE_ON_KEYBOARD, pauseOnKeyboard).apply();
    }

    public String getRightClickMode() {
        String mode = prefs.getString(KEY_RIGHT_CLICK_MODE, RIGHT_CLICK_TWO_FINGERS);
        if (RIGHT_CLICK_LONG_PRESS.equals(mode)) {
            return RIGHT_CLICK_LONG_PRESS;
        }
        return RIGHT_CLICK_TWO_FINGERS;
    }

    public void setRightClickMode(String mode) {
        String normalized = RIGHT_CLICK_LONG_PRESS.equals(mode)
                ? RIGHT_CLICK_LONG_PRESS
                : RIGHT_CLICK_TWO_FINGERS;
        prefs.edit().putString(KEY_RIGHT_CLICK_MODE, normalized).apply();
    }

    public String getScrollMode() {
        String mode = prefs.getString(KEY_SCROLL_MODE, SCROLL_MODE_EXACT_GESTURE);
        if (SCROLL_MODE_LIVE_HYBRID.equals(mode)) {
            return SCROLL_MODE_LIVE_HYBRID;
        }
        return SCROLL_MODE_EXACT_GESTURE;
    }

    public void setScrollMode(String mode) {
        String normalized = SCROLL_MODE_LIVE_HYBRID.equals(mode)
                ? SCROLL_MODE_LIVE_HYBRID
                : SCROLL_MODE_EXACT_GESTURE;
        prefs.edit().putString(KEY_SCROLL_MODE, normalized).apply();
    }

    public String getDragMode() {
        String mode = prefs.getString(KEY_DRAG_MODE, DRAG_MODE_DOUBLE_TAP_HOLD);
        if (DRAG_MODE_SINGLE_HOLD.equals(mode)) {
            return DRAG_MODE_SINGLE_HOLD;
        }
        return DRAG_MODE_DOUBLE_TAP_HOLD;
    }

    public void setDragMode(String mode) {
        String normalized = DRAG_MODE_SINGLE_HOLD.equals(mode)
                ? DRAG_MODE_SINGLE_HOLD
                : DRAG_MODE_DOUBLE_TAP_HOLD;
        prefs.edit().putString(KEY_DRAG_MODE, normalized).apply();
    }

    public int getDoubleTapClickDelayMs() {
        int val = prefs.getInt(KEY_DOUBLE_TAP_CLICK_DELAY_MS, DEFAULT_DOUBLE_TAP_CLICK_DELAY_MS);
        return Math.max(MIN_DOUBLE_TAP_CLICK_DELAY_MS, Math.min(MAX_DOUBLE_TAP_CLICK_DELAY_MS, val));
    }

    public void setDoubleTapClickDelayMs(int delayMs) {
        int clamped = Math.max(MIN_DOUBLE_TAP_CLICK_DELAY_MS, Math.min(MAX_DOUBLE_TAP_CLICK_DELAY_MS, delayMs));
        prefs.edit().putInt(KEY_DOUBLE_TAP_CLICK_DELAY_MS, clamped).apply();
    }

    public void setCachedInjectionMode(InjectionMode mode) {
        prefs.edit().putString(KEY_INJECTION_MODE_CACHE, mode == null ? "" : mode.name()).apply();
    }

    public InjectionMode getCachedInjectionMode() {
        String s = prefs.getString(KEY_INJECTION_MODE_CACHE, "");
        if (InjectionMode.MOUSE_BRIDGE.name().equals(s)) {
            return InjectionMode.MOUSE_BRIDGE;
        }
        if (InjectionMode.SPLIT_HOLE.name().equals(s)) {
            return InjectionMode.SPLIT_HOLE;
        }
        return null;
    }

    public String getBridgeAuthToken() {
        String token = prefs.getString(KEY_BRIDGE_AUTH_TOKEN, "");
        return BridgeAuthUtil.isValidTokenFormat(token) ? token : "";
    }

    public void setBridgeAuthToken(String token) {
        if (!BridgeAuthUtil.isValidTokenFormat(token)) {
            return;
        }
        prefs.edit().putString(KEY_BRIDGE_AUTH_TOKEN, token).commit();
    }
    
    public boolean isVerboseDiag() {
        return prefs.getBoolean(KEY_VERBOSE_DIAG, false);
    }

    public void setVerboseDiag(boolean enabled) {
        prefs.edit().putBoolean(KEY_VERBOSE_DIAG, enabled).apply();
    }

    private static float clampFloat(float v, float min, float max) {
        return Math.max(min, Math.min(max, v));
    }
}
