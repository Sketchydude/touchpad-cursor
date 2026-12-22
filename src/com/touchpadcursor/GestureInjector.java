package com.touchpadcursor;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/**
 * Dual-engine gesture injector (v3.4.0):
 * 1. MOUSE_BRIDGE V5 (when MouseBridgeDaemon V5 has kernel evdev access):
 *    - Instant 0 ms clicks & right-clicks through the 4-panel physical hole.
 *    - True simultaneous 120 FPS live dragging & continuous pixel-exact 2-finger scrolling
 *      driven by kernel `/dev/input/eventX` tracking + clean single-pointer `deviceId = -1`
 *      injection (100% immune to Android 13/14 InputDispatcher & InputVerifier conflicts!).
 *    - Infinite scroll auto-reanchoring at screen edges so long feeds never hit a wall.
 * 2. SPLIT_HOLE (pure AccessibilityService or no-evdev fallback):
 *    - Dispatches clicks, right-clicks, and smooth gesture scrolls through the 4-panel hole.
 */
public final class GestureInjector {

    public static final long CLICK_DURATION_MS = 22L;
    public static final long RIGHT_CLICK_LONG_PRESS_MS = 620L;
    public static final long HOLE_SETTLE_MS = 65L;
    private static final long EVDEV_HOLE_REPOSITION_SETTLE_MS = 45L;

    private static final long EMERGENCY_PRE_SETTLE_MS = 70L;
    private static final long EMERGENCY_MAX_UNTOUCHABLE_MS = 130L;

    public interface Host {
        boolean dispatchGesture(GestureDescription gesture,
                                AccessibilityService.GestureResultCallback callback);
        boolean isPadReady();
        int getActiveUserPointerCount();
        int getDisplayRotation();
        void positionHoleAt(float screenX, float screenY);
        boolean isPointClearInHole(float screenX, float screenY);
        long getRemainingHoleSettleMs(long settleWindowMs);
        void setEmergencyUntouchable(boolean untouchable);
        void onInjectionModeChanged(InjectionMode newMode);
    }

    private enum PendingType {
        NONE,
        LEFT_CLICK,
        RIGHT_CLICK,
        SCROLL
    }

    private final Host host;
    private final GeometryState geometry;
    private final GestureEngine gestureEngine;
    private final MouseBridgeClient bridgeClient;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private InjectionMode mode = InjectionMode.SPLIT_HOLE;
    private boolean emergencyUntouchableActive = false;

    private Runnable pendingEvdevStartRunnable = null;

    private PendingType pendingType = PendingType.NONE;
    private float pendingX1;
    private float pendingY1;
    private float pendingX2;
    private float pendingY2;
    private long pendingDurationMs;
    private boolean pendingAlreadyRetried = false;

    private final class RestoreEmergencyRunnable implements Runnable {
        @Override
        public void run() {
            restoreEmergencyUntouchable();
        }
    }

    private final Runnable restoreEmergencyRunnable = new RestoreEmergencyRunnable();

    public GestureInjector(
            Host host,
            GeometryState geometry,
            GestureEngine gestureEngine,
            MouseBridgeClient bridgeClient) {
        this.host = host;
        this.geometry = geometry;
        this.gestureEngine = gestureEngine;
        this.bridgeClient = bridgeClient;
    }

    public InjectionMode getMode() {
        return mode;
    }

    public void updateBridgeStatus(MouseBridgeClient.Status status) {
        boolean evdevConnected = (status == MouseBridgeClient.Status.CONNECTED);
        InjectionMode next = evdevConnected ? InjectionMode.MOUSE_BRIDGE : InjectionMode.SPLIT_HOLE;
        gestureEngine.setEvdevBridgeAvailable(evdevConnected);
        if (this.mode != next) {
            this.mode = next;
            host.onInjectionModeChanged(next);
        }
    }

    public void injectLeftClick(float screenX, float screenY) {
        final float x = clampX(screenX);
        final float y = clampY(screenY);
        final boolean recenterAfter = Math.hypot(
                x - geometry.getCursorScreenX(), y - geometry.getCursorScreenY()) > 4f;

        if (bridgeClient != null && bridgeClient.isBridgeConnected()) {
            long delayMs = ensureHoleAtAndGetDelay(x, y);
            Runnable doClick = new Runnable() {
                @Override
                public void run() {
                    if (host.isPadReady() && bridgeClient.isBridgeConnected()) {
                        gestureEngine.armSyntheticGuard(x, y, SystemClock.uptimeMillis());
                        bridgeClient.sendClick(x, y);
                        if (recenterAfter) {
                            handler.postDelayed(new Runnable() {
                                @Override
                                public void run() {
                                    recenterHoleIfIdle(
                                            geometry.getCursorScreenX(), geometry.getCursorScreenY());
                                }
                            }, 32L);
                        }
                    }
                }
            };
            if (delayMs <= 0L) {
                doClick.run();
            } else {
                handler.postDelayed(doClick, delayMs);
            }
            return;
        }

        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0L, CLICK_DURATION_MS))
                .build();

        savePending(PendingType.LEFT_CLICK, x, y, x, y, CLICK_DURATION_MS, false);
        dispatchThroughHole(gesture, x, y,
                geometry.getCursorScreenX(), geometry.getCursorScreenY(), recenterAfter);
    }

    public void injectRightClick(float screenX, float screenY) {
        final float x = clampX(screenX);
        final float y = clampY(screenY);

        if (bridgeClient != null && bridgeClient.isBridgeConnected()) {
            long delayMs = ensureHoleAtAndGetDelay(x, y);
            if (delayMs <= 0L) {
                gestureEngine.armSyntheticGuard(x, y, SystemClock.uptimeMillis());
                bridgeClient.sendRightClick(x, y);
            } else {
                handler.postDelayed(new Runnable() {
                    @Override
                    public void run() {
                        if (host.isPadReady() && bridgeClient.isBridgeConnected()) {
                            gestureEngine.armSyntheticGuard(x, y, SystemClock.uptimeMillis());
                            bridgeClient.sendRightClick(x, y);
                        }
                    }
                }, delayMs);
            }
            return;
        }

        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0L, RIGHT_CLICK_LONG_PRESS_MS))
                .build();

        savePending(PendingType.RIGHT_CLICK, x, y, x, y, RIGHT_CLICK_LONG_PRESS_MS, false);
        dispatchThroughHole(gesture, x, y, x, y, false);
    }

    // ---- Kernel Evdev-Tracked Live Drag (Protocol V5) ----

    public void evdevDragStart(float screenX, float screenY, final float sensitivity) {
        cancelPendingEvdevStart();
        if (bridgeClient == null || !bridgeClient.isEvdevConnected()) {
            return;
        }
        final float x = clampX(screenX);
        final float y = clampY(screenY);
        final int screenW = geometry.getScreenWidth();
        final int screenH = geometry.getScreenHeight();
        final int rotation = host.getDisplayRotation();

        if (host.isPointClearInHole(x, y)) {
            bridgeClient.sendEvdevDragStart(x, y, screenW, screenH, rotation, sensitivity);
            return;
        }

        // Rare case (single-hold drift < 12 dp): center hole on cursor before ACTION_DOWN
        host.positionHoleAt(x, y);
        Runnable start = new Runnable() {
            @Override
            public void run() {
                pendingEvdevStartRunnable = null;
                if (host.isPadReady()
                        && gestureEngine.isRemoteSessionActive()
                        && bridgeClient.isEvdevConnected()) {
                    bridgeClient.sendEvdevDragStart(x, y, screenW, screenH, rotation, sensitivity);
                }
            }
        };
        pendingEvdevStartRunnable = start;
        handler.postDelayed(start, EVDEV_HOLE_REPOSITION_SETTLE_MS);
    }

    // ---- Kernel Evdev-Tracked Live 2-Finger Scroll (Protocol V5) ----

    public void evdevScrollStart(
            float cursorX,
            float cursorY,
            final float scrollSpeed,
            final boolean invert,
            final boolean horizontal,
            final float initDx,
            final float initDy) {
        cancelPendingEvdevStart();
        if (bridgeClient == null || !bridgeClient.isEvdevConnected()) {
            return;
        }
        final float x = clampX(cursorX);
        final float y = clampY(cursorY);
        final int screenW = geometry.getScreenWidth();
        final int screenH = geometry.getScreenHeight();
        final int rotation = host.getDisplayRotation();
        final float safeInset = Math.max(
                geometry.getMarginPx(), geometry.dpToPx(GeometryState.SYSTEM_GESTURE_GUARD_DP));

        if (host.isPointClearInHole(x, y)) {
            bridgeClient.sendEvdevScrollStart(
                    x, y, screenW, screenH, rotation, scrollSpeed,
                    invert, horizontal, safeInset, initDx, initDy);
            return;
        }

        // Cursor moved without lifting finger 1 before finger 2 landed: align hole to cursor
        host.positionHoleAt(x, y);
        Runnable start = new Runnable() {
            @Override
            public void run() {
                pendingEvdevStartRunnable = null;
                if (host.isPadReady()
                        && gestureEngine.isRemoteSessionActive()
                        && bridgeClient.isEvdevConnected()) {
                    bridgeClient.sendEvdevScrollStart(
                            x, y, screenW, screenH, rotation, scrollSpeed,
                            invert, horizontal, safeInset, initDx, initDy);
                }
            }
        };
        pendingEvdevStartRunnable = start;
        handler.postDelayed(start, EVDEV_HOLE_REPOSITION_SETTLE_MS);
    }

    public void evdevCancel() {
        cancelPendingEvdevStart();
        if (bridgeClient != null && bridgeClient.isBridgeConnected()) {
            bridgeClient.sendEvdevCancel();
        }
    }

    private void cancelPendingEvdevStart() {
        if (pendingEvdevStartRunnable != null) {
            handler.removeCallbacks(pendingEvdevStartRunnable);
            pendingEvdevStartRunnable = null;
        }
    }

    // ---- Fallback smooth gesture scroll (used when evdev is unavailable or daemon disconnected) ----

    public void injectFallbackGestureScroll(
            float startX, float startY, float endX, float endY, long durationMs) {
        if (!host.isPadReady()) {
            return;
        }
        final float sx = clampX(startX);
        final float sy = clampY(startY);
        final float ex = clampX(endX);
        final float ey = clampY(endY);
        float dist = (float) Math.hypot(ex - sx, ey - sy);
        final long dur = Math.max(180L, Math.min(700L, Math.max(durationMs, Math.round(dist * 2.6f))));

        if (bridgeClient != null && bridgeClient.isBridgeConnected()) {
            long delayMs = ensureHoleAtAndGetDelay(sx, sy);
            Runnable doSwipe = new Runnable() {
                @Override
                public void run() {
                    if (host.isPadReady() && bridgeClient.isBridgeConnected()) {
                        gestureEngine.armSyntheticGuard(sx, sy, SystemClock.uptimeMillis());
                        bridgeClient.sendSwipe(sx, sy, ex, ey, dur);
                    }
                }
            };
            if (delayMs <= 0L) {
                doSwipe.run();
            } else {
                handler.postDelayed(doSwipe, delayMs);
            }
            return;
        }

        Path path = new Path();
        path.moveTo(sx, sy);
        path.lineTo(ex, ey);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0L, dur, false))
                .build();

        savePending(PendingType.SCROLL, sx, sy, ex, ey, dur, false);
        dispatchThroughHole(gesture, sx, sy, geometry.getCursorScreenX(), geometry.getCursorScreenY(), true);
    }

    private void dispatchThroughHole(
            final GestureDescription gesture,
            final float startX,
            final float startY,
            final float recenterX,
            final float recenterY,
            final boolean recenterAfter) {

        if (!host.isPadReady()) {
            return;
        }

        long delayMs = ensureHoleAtAndGetDelay(startX, startY);

        Runnable doDispatch = new Runnable() {
            @Override
            public void run() {
                if (!host.isPadReady()) {
                    return;
                }
                gestureEngine.armSyntheticGuard(startX, startY, SystemClock.uptimeMillis());
                host.dispatchGesture(gesture, new AccessibilityService.GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gestureDescription) {
                        clearPending();
                        if (recenterAfter) {
                            recenterHoleIfIdle(recenterX, recenterY);
                        }
                    }

                    @Override
                    public void onCancelled(GestureDescription gestureDescription) {
                        if (recenterAfter) {
                            recenterHoleIfIdle(recenterX, recenterY);
                        }
                    }
                });
            }
        };

        if (delayMs <= 0L) {
            doDispatch.run();
        } else {
            handler.postDelayed(doDispatch, delayMs);
        }
    }

    private long ensureHoleAtAndGetDelay(float targetX, float targetY) {
        if (!host.isPointClearInHole(targetX, targetY)) {
            if (host.getActiveUserPointerCount() == 0) {
                host.positionHoleAt(targetX, targetY);
            }
            return HOLE_SETTLE_MS;
        }
        return host.getRemainingHoleSettleMs(HOLE_SETTLE_MS);
    }

    private void recenterHoleIfIdle(float x, float y) {
        if (host.isPadReady() && host.getActiveUserPointerCount() == 0) {
            host.positionHoleAt(x, y);
        }
    }

    public void onSyntheticTouchIntercepted() {
        // Replay handled on synthetic touch end
    }

    public void replayInterceptedActionIfAny() {
        if (pendingType == PendingType.NONE || pendingAlreadyRetried) {
            clearPending();
            return;
        }
        final PendingType type = pendingType;
        final float x1 = pendingX1;
        final float y1 = pendingY1;
        final float x2 = pendingX2;
        final float y2 = pendingY2;
        final long dur = pendingDurationMs;
        pendingAlreadyRetried = true;
        pendingType = PendingType.NONE;

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!host.isPadReady() || host.getActiveUserPointerCount() > 0) {
                    return;
                }
                dispatchEmergencyFallback(type, x1, y1, x2, y2, dur);
            }
        }, 20L);
    }

    private void dispatchEmergencyFallback(
            PendingType type, final float x1, final float y1, float x2, float y2, long dur) {
        host.positionHoleAt(x1, y1);
        setEmergencyUntouchable(true);
        handler.removeCallbacks(restoreEmergencyRunnable);
        handler.postDelayed(restoreEmergencyRunnable, EMERGENCY_MAX_UNTOUCHABLE_MS);

        Path path = new Path();
        path.moveTo(x1, y1);
        if (type == PendingType.SCROLL) {
            path.lineTo(x2, y2);
        }
        final GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0L, dur))
                .build();

        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!host.isPadReady()) {
                    restoreEmergencyUntouchable();
                    return;
                }
                gestureEngine.armSyntheticGuard(x1, y1, SystemClock.uptimeMillis());
                boolean ok = host.dispatchGesture(gesture, new AccessibilityService.GestureResultCallback() {
                    @Override
                    public void onCompleted(GestureDescription gestureDescription) {
                        handler.removeCallbacks(restoreEmergencyRunnable);
                        handler.postDelayed(restoreEmergencyRunnable, 16L);
                    }

                    @Override
                    public void onCancelled(GestureDescription gestureDescription) {
                        handler.removeCallbacks(restoreEmergencyRunnable);
                        restoreEmergencyUntouchable();
                    }
                });
                if (!ok) {
                    handler.removeCallbacks(restoreEmergencyRunnable);
                    restoreEmergencyUntouchable();
                }
            }
        }, EMERGENCY_PRE_SETTLE_MS);
    }

    private void setEmergencyUntouchable(boolean untouchable) {
        if (emergencyUntouchableActive != untouchable) {
            emergencyUntouchableActive = untouchable;
            host.setEmergencyUntouchable(untouchable);
        }
    }

    public void restoreEmergencyUntouchable() {
        handler.removeCallbacks(restoreEmergencyRunnable);
        if (emergencyUntouchableActive) {
            emergencyUntouchableActive = false;
            host.setEmergencyUntouchable(false);
        }
    }

    public void shutdown() {
        evdevCancel();
        handler.removeCallbacksAndMessages(null);
        restoreEmergencyUntouchable();
        clearPending();
    }

    private void savePending(
            PendingType type, float x1, float y1, float x2, float y2, long dur, boolean retried) {
        this.pendingType = type;
        this.pendingX1 = x1;
        this.pendingY1 = y1;
        this.pendingX2 = x2;
        this.pendingY2 = y2;
        this.pendingDurationMs = dur;
        this.pendingAlreadyRetried = retried;
    }

    private void clearPending() {
        this.pendingType = PendingType.NONE;
        this.pendingAlreadyRetried = false;
    }

    private float clampX(float x) {
        return GeometryState.clamp(x, 0f, Math.max(0f, geometry.getScreenWidth() - 1f));
    }

    private float clampY(float y) {
        return GeometryState.clamp(y, 0f, Math.max(0f, geometry.getScreenHeight() - 1f));
    }
}
