package com.touchpadcursor;

/**
 * Pure-Java presentation and slider-conversion model for {@link SettingsActivity}.
 *
 * Keeps all seekbar scaling, clamping, drag-mode visibility, and engine-status card state
 * resolution completely decoupled from Android Views so it can be unit-tested on the host JVM.
 */
public final class SettingsUiModel {

    public static final int MAX_SENSITIVITY_PROGRESS = 47;
    public static final int MAX_SCROLL_SPEED_PROGRESS = 28;
    public static final int MAX_MARGIN_PROGRESS =
            TouchpadPrefs.MAX_MARGIN_DP - TouchpadPrefs.MIN_MARGIN_DP;
    public static final int MAX_DOUBLE_TAP_DELAY_PROGRESS =
            (TouchpadPrefs.MAX_DOUBLE_TAP_CLICK_DELAY_MS
                    - TouchpadPrefs.MIN_DOUBLE_TAP_CLICK_DELAY_MS)
                    / TouchpadPrefs.STEP_DOUBLE_TAP_CLICK_DELAY_MS;

    public enum CardTone {
        OK,
        WARN,
        INFO
    }

    public enum EngineCardKind {
        SERVICE_PENDING,
        BRIDGE_V5_EVDEV,
        BRIDGE_NO_EVDEV,
        BRIDGE_OUTDATED,
        BRIDGE_AUTH_FAILED,
        BRIDGE_SECURITY_BLOCKED,
        FALLBACK_SPLIT_HOLE
    }

    public static final class EngineCardState {
        public final EngineCardKind kind;
        public final CardTone tone;
        public final boolean showBridgeActions;

        public EngineCardState(EngineCardKind kind, CardTone tone, boolean showBridgeActions) {
            this.kind = kind;
            this.tone = tone;
            this.showBridgeActions = showBridgeActions;
        }
    }

    private SettingsUiModel() {
    }

    public static float progressToSensitivity(int progress) {
        int clamped = clamp(progress, 0, MAX_SENSITIVITY_PROGRESS);
        float raw = TouchpadPrefs.MIN_SENSITIVITY + (clamped * 0.1f);
        return Math.round(raw * 10f) / 10f;
    }

    public static int sensitivityToProgress(float sensitivity) {
        if (!Float.isFinite(sensitivity)) {
            return sensitivityToProgress(TouchpadPrefs.DEFAULT_SENSITIVITY);
        }
        int p = Math.round((sensitivity - TouchpadPrefs.MIN_SENSITIVITY) * 10f);
        return clamp(p, 0, MAX_SENSITIVITY_PROGRESS);
    }

    public static float progressToScrollSpeed(int progress) {
        int clamped = clamp(progress, 0, MAX_SCROLL_SPEED_PROGRESS);
        float raw = TouchpadPrefs.MIN_SCROLL_SPEED + (clamped * 0.1f);
        return Math.round(raw * 10f) / 10f;
    }

    public static int scrollSpeedToProgress(float scrollSpeed) {
        if (!Float.isFinite(scrollSpeed)) {
            return scrollSpeedToProgress(TouchpadPrefs.DEFAULT_SCROLL_SPEED);
        }
        int p = Math.round((scrollSpeed - TouchpadPrefs.MIN_SCROLL_SPEED) * 10f);
        return clamp(p, 0, MAX_SCROLL_SPEED_PROGRESS);
    }

    public static int progressToMarginDp(int progress) {
        int clamped = clamp(progress, 0, MAX_MARGIN_PROGRESS);
        return TouchpadPrefs.MIN_MARGIN_DP + clamped;
    }

    public static int marginDpToProgress(int marginDp) {
        return clamp(marginDp - TouchpadPrefs.MIN_MARGIN_DP, 0, MAX_MARGIN_PROGRESS);
    }

    public static int progressToDoubleTapDelayMs(int progress) {
        int clamped = clamp(progress, 0, MAX_DOUBLE_TAP_DELAY_PROGRESS);
        int ms = TouchpadPrefs.MIN_DOUBLE_TAP_CLICK_DELAY_MS
                + (clamped * TouchpadPrefs.STEP_DOUBLE_TAP_CLICK_DELAY_MS);
        return clamp(
                ms,
                TouchpadPrefs.MIN_DOUBLE_TAP_CLICK_DELAY_MS,
                TouchpadPrefs.MAX_DOUBLE_TAP_CLICK_DELAY_MS);
    }

    public static int doubleTapDelayMsToProgress(int delayMs) {
        int p = Math.round((float) (delayMs - TouchpadPrefs.MIN_DOUBLE_TAP_CLICK_DELAY_MS)
                / (float) TouchpadPrefs.STEP_DOUBLE_TAP_CLICK_DELAY_MS);
        return clamp(p, 0, MAX_DOUBLE_TAP_DELAY_PROGRESS);
    }

    public static boolean isDoubleTapDelayVisible(String dragMode) {
        return !TouchpadPrefs.DRAG_MODE_SINGLE_HOLD.equals(dragMode);
    }

    public static boolean shouldAutoReconnectOnResume(
            boolean serviceRunning, MouseBridgeClient.Status bridgeStatus) {
        return serviceRunning && bridgeStatus != MouseBridgeClient.Status.CONNECTED;
    }

    public static EngineCardState resolveEngineCard(
            boolean serviceRunning, MouseBridgeClient.Status bridgeStatus) {
        if (!serviceRunning) {
            return new EngineCardState(EngineCardKind.SERVICE_PENDING, CardTone.INFO, true);
        }
        if (bridgeStatus == MouseBridgeClient.Status.CONNECTED) {
            return new EngineCardState(EngineCardKind.BRIDGE_V5_EVDEV, CardTone.OK, false);
        }
        if (bridgeStatus == MouseBridgeClient.Status.CONNECTED_NO_EVDEV) {
            return new EngineCardState(EngineCardKind.BRIDGE_NO_EVDEV, CardTone.WARN, true);
        }
        if (bridgeStatus == MouseBridgeClient.Status.OUTDATED_DAEMON) {
            return new EngineCardState(EngineCardKind.BRIDGE_OUTDATED, CardTone.WARN, true);
        }
        if (bridgeStatus == MouseBridgeClient.Status.AUTH_FAILED) {
            return new EngineCardState(EngineCardKind.BRIDGE_AUTH_FAILED, CardTone.WARN, true);
        }
        if (bridgeStatus == MouseBridgeClient.Status.SECURITY_BLOCKED) {
            return new EngineCardState(EngineCardKind.BRIDGE_SECURITY_BLOCKED, CardTone.WARN, true);
        }
        return new EngineCardState(EngineCardKind.FALLBACK_SPLIT_HOLE, CardTone.INFO, true);
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
