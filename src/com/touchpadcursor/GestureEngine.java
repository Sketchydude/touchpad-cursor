package com.touchpadcursor;

/**
 * Pure-Java gesture state machine (v3.5.0):
 * - Two selectable drag activation modes:
 *   1. DOUBLE_TAP_HOLD (default): tap once, then tap again and hold 160 ms on the 2nd tap ->
 *      activates kernel evdev-tracked simultaneous live drag!
 *      Uses a configurable click delay (0–350 ms, default 180 ms) ONLY in this mode so tapping
 *      to start a drag does NOT fire an unwanted click beforehand. Two quick taps replay a true
 *      double-click (spaced 65 ms apart so Android's 40 ms minimum double-tap gap is satisfied).
 *   2. SINGLE_HOLD (optional): hold 1 finger still for 300 ms (<= 12 dp) -> activates live drag.
 *      Single taps ALWAYS fire immediately with 0 ms delay in this mode!
 * - Kernel Evdev Live Drag & Live 2-Finger Scroll (Protocol V5):
 *   When MouseBridgeDaemon V5 has evdev access, drag and 2-finger scroll hand off to the kernel
 *   evdev reader so Android 14's ACTION_CANCEL on the touchpad overlay does NOT interrupt the
 *   gesture — the 4-way cross & target app follow the physical finger smoothly at high refresh rate
 *   until finger lift!
 * - Zero cursor jump on touch (slop anchoring + spike rejection).
 */
public final class GestureEngine {

    public static final int ACTION_DOWN = 0;
    public static final int ACTION_UP = 1;
    public static final int ACTION_MOVE = 2;
    public static final int ACTION_CANCEL = 3;
    public static final int ACTION_POINTER_DOWN = 5;
    public static final int ACTION_POINTER_UP = 6;

    // Exact gesture thresholds
    public static final long TAP_MAX_DURATION_MS = 320L;
    public static final float TAP_MAX_DISP_DP = 14f;
    public static final long DOUBLE_TAP_WINDOW_MS = 320L;
    /** Gap between replayed 1st & 2nd click when a fast double-click resolves a buffered tap (> 40 ms). */
    public static final long DOUBLE_CLICK_REPLAY_GAP_MS = 65L;
    /** Max swipe duration after a buffered tap to still flush the buffered tap on lift. */
    private static final long DEFERRED_TAP_MOVE_MAX_MS = 450L;

    /** Hold duration on 2nd tap to activate drag in double_tap_hold mode. */
    public static final long DOUBLE_TAP_HOLD_MS = 160L;
    /** Hold duration for optional single-finger hold drag mode. */
    public static final long SINGLE_HOLD_DRAG_MS = 300L;
    public static final float DRAG_HOLD_CANCEL_DISP_DP = 12f;

    public static final long TWO_FINGER_TAP_MAX_DURATION_MS = 320L;
    public static final float TWO_FINGER_TAP_MAX_DISP_DP = 14f;
    public static final float SCROLL_MIN_DISTANCE_DP = 4f;
    public static final float SCROLL_AXIS_LOCK_DP = 8f;

    public static final float A11Y_SCROLL_BASE_STEP_DP = 130f;

    public static final long THREE_FINGER_MAX_DURATION_MS = 450L;
    public static final float THREE_FINGER_MAX_DISP_DP = 20f;

    public static final long LONG_PRESS_RIGHT_CLICK_MS = 550L;

    private static final float CURSOR_MOVE_SLOP_DP = 3.5f;
    private static final float MAX_SINGLE_EVENT_DELTA_DP = 180f;

    private static final long SYNTHETIC_GUARD_WINDOW_MS = 350L;
    private static final float SYNTHETIC_GUARD_RADIUS_DP = 32f;

    public interface TimerScheduler {
        void schedule(Runnable runnable, long delayMs);
        void cancel(Runnable runnable);
    }

    public interface Listener {
        void onCursorMoved(float screenX, float screenY);
        void onCursorGestureFinished(float screenX, float screenY);
        void onLeftClick(float screenX, float screenY, boolean isDoubleClickSecondTap);
        void onRightClick(float screenX, float screenY);

        void onDragStateChanged(boolean dragging);
        void onDragRequiresBridge();

        /** Kernel evdev-tracked simultaneous live drag (Protocol V5). */
        void onEvdevDragStart(float screenX, float screenY, float sensitivity);
        /** Kernel evdev-tracked simultaneous 2-finger scroll (Protocol V5). */
        void onEvdevScrollStart(
                float cursorX,
                float cursorY,
                float scrollSpeed,
                boolean invert,
                boolean horizontal,
                float initDx,
                float initDy);
        /** Cancels an active remote evdev session (on pause/keyboard/disconnect/recovery). */
        void onEvdevCancel();

        boolean onA11yLiveScrollStep(float cursorX, float cursorY, float deltaX, float deltaY);
        void onScrollVisualIndicator(boolean active, float cursorX, float cursorY,
                                     float accumDx, float accumDy);
        void onGestureScroll(float startX, float startY, float endX, float endY, long durationMs);

        void onThreeFingerDeactivate();
        void onSyntheticTouchIntercepted();
        void onSuppressedSyntheticEnded();
    }

    private enum State {
        IDLE,
        ONE_FINGER,
        SECOND_TAP_CANDIDATE,
        DRAGGING_EVDEV,
        DRAGGING_UNAVAILABLE_HOLD,
        TWO_FINGERS,
        TWO_FINGERS_FINISHING,
        SCROLLING_EVDEV,
        THREE_FINGERS,
        SUPPRESSED_SYNTHETIC
    }

    private final GeometryState geometry;
    private final TimerScheduler scheduler;
    private final Listener listener;
    private final MultiFingerGestureTracker multiFinger;

    private boolean evdevBridgeAvailable = false;
    private boolean doubleTapHoldDrag = true;
    private int doubleTapClickDelayMs = TouchpadPrefs.DEFAULT_DOUBLE_TAP_CLICK_DELAY_MS;
    private float sensitivity = TouchpadPrefs.DEFAULT_SENSITIVITY;
    private boolean rightClickLongPress = false;

    private State state = State.IDLE;
    private int activePointerCount = 0;

    // 1-finger tracking
    private int primaryPointerId = -1;
    private long downTimeMs = 0L;
    private float downScreenX = 0f;
    private float downScreenY = 0f;
    private float lastScreenX = 0f;
    private float lastScreenY = 0f;
    private float latestFingerX = 0f;
    private float latestFingerY = 0f;
    private float maxOneFingerDispPx = 0f;
    private boolean cursorMoveStarted = false;
    private boolean bridgeToastShownForGesture = false;

    // Last tap tracking for double-click & double-tap-and-hold drag
    private long lastTapUpTimeMs = -10_000L;
    private float lastTapCursorX = 0f;
    private float lastTapCursorY = 0f;

    // Buffered tap state (used ONLY in double_tap_hold mode when doubleTapClickDelayMs > 0)
    private boolean pendingTapActive = false;
    private boolean pendingTapDeferredForMove = false;
    private float pendingTapX = 0f;
    private float pendingTapY = 0f;

    // Delayed 2nd click replay for fast double-click when tap 1 was buffered
    private boolean pendingSecondClickActive = false;
    private float pendingSecondClickX = 0f;
    private float pendingSecondClickY = 0f;

    // Self-injection guard
    private boolean syntheticGuardArmed = false;
    private float syntheticGuardScreenX = 0f;
    private float syntheticGuardScreenY = 0f;
    private long syntheticGuardArmedTimeMs = 0L;

    private final class HoldRunnable implements Runnable {
        @Override
        public void run() {
            onDragHoldTimeout();
        }
    }

    private final class PendingTapRunnable implements Runnable {
        @Override
        public void run() {
            onPendingTapTimeout();
        }
    }

    private final class SecondClickReplayRunnable implements Runnable {
        @Override
        public void run() {
            onSecondClickReplayTimeout();
        }
    }

    private final Runnable holdRunnable = new HoldRunnable();
    private final Runnable pendingTapRunnable = new PendingTapRunnable();
    private final Runnable secondClickReplayRunnable = new SecondClickReplayRunnable();

    public GestureEngine(GeometryState geometry, TimerScheduler scheduler, Listener listener) {
        this.geometry = geometry;
        this.scheduler = scheduler;
        this.listener = listener;
        this.multiFinger = new MultiFingerGestureTracker(geometry, listener);
    }

    public void setEvdevBridgeAvailable(boolean available) {
        this.evdevBridgeAvailable = available;
        this.multiFinger.setEvdevBridgeAvailable(available);
    }

    public boolean isEvdevBridgeAvailable() {
        return evdevBridgeAvailable;
    }

    public void setDoubleTapHoldDrag(boolean doubleTapHoldDrag) {
        this.doubleTapHoldDrag = doubleTapHoldDrag;
        if (!doubleTapHoldDrag && pendingTapActive) {
            // Switching to single-hold (0 ms clicks): flush any buffered tap immediately
            scheduler.cancel(pendingTapRunnable);
            pendingTapActive = false;
            pendingTapDeferredForMove = false;
            listener.onLeftClick(pendingTapX, pendingTapY, false);
        }
    }

    public boolean isDoubleTapHoldDrag() {
        return doubleTapHoldDrag;
    }

    public void setDoubleTapClickDelayMs(int delayMs) {
        this.doubleTapClickDelayMs = Math.max(
                TouchpadPrefs.MIN_DOUBLE_TAP_CLICK_DELAY_MS,
                Math.min(TouchpadPrefs.MAX_DOUBLE_TAP_CLICK_DELAY_MS, delayMs));
    }

    public int getDoubleTapClickDelayMs() {
        return doubleTapClickDelayMs;
    }

    public void setSensitivity(float sensitivity) {
        this.sensitivity = GeometryState.clamp(
                sensitivity, TouchpadPrefs.MIN_SENSITIVITY, TouchpadPrefs.MAX_SENSITIVITY);
    }

    public void setScrollSpeed(float scrollSpeed) {
        float clamped = GeometryState.clamp(
                scrollSpeed, TouchpadPrefs.MIN_SCROLL_SPEED, TouchpadPrefs.MAX_SCROLL_SPEED);
        this.multiFinger.setScrollSpeed(clamped);
    }

    public void setInvertScroll(boolean invertScroll) {
        this.multiFinger.setInvertScroll(invertScroll);
    }

    public void setA11yLiveHybridScroll(boolean enabled) {
        this.multiFinger.setA11yLiveHybridScroll(enabled);
    }

    public void setRightClickLongPress(boolean rightClickLongPress) {
        this.rightClickLongPress = rightClickLongPress;
        this.multiFinger.setRightClickLongPress(rightClickLongPress);
    }

    public int getActivePointerCount() {
        return activePointerCount;
    }

    public boolean isDragging() {
        return state == State.DRAGGING_EVDEV || state == State.DRAGGING_UNAVAILABLE_HOLD;
    }

    public boolean isRemoteSessionActive() {
        return state == State.DRAGGING_EVDEV || state == State.SCROLLING_EVDEV;
    }

    public void armSyntheticGuard(float screenX, float screenY, long nowMs) {
        this.syntheticGuardArmed = true;
        this.syntheticGuardScreenX = screenX;
        this.syntheticGuardScreenY = screenY;
        this.syntheticGuardArmedTimeMs = nowMs;
    }

    public void clearSyntheticGuard() {
        this.syntheticGuardArmed = false;
    }

    // ---- Remote Evdev Session Callbacks (from MouseBridgeDaemon V5) ----

    public void onRemoteCursorMoved(float screenX, float screenY) {
        if (state != State.DRAGGING_EVDEV) {
            return;
        }
        geometry.setCursorScreen(screenX, screenY);
        listener.onCursorMoved(geometry.getCursorScreenX(), geometry.getCursorScreenY());
    }

    public void onRemoteDragEnded(float finalX, float finalY) {
        if (state != State.DRAGGING_EVDEV) {
            return;
        }
        state = State.IDLE;
        activePointerCount = 0;
        geometry.setCursorScreen(finalX, finalY);
        float cx = geometry.getCursorScreenX();
        float cy = geometry.getCursorScreenY();
        listener.onCursorMoved(cx, cy);
        listener.onDragStateChanged(false);
        listener.onCursorGestureFinished(cx, cy);
    }

    public void onRemoteScrollEnded() {
        if (state != State.SCROLLING_EVDEV) {
            return;
        }
        state = State.IDLE;
        activePointerCount = 0;
        listener.onCursorGestureFinished(geometry.getCursorScreenX(), geometry.getCursorScreenY());
    }

    public void reset() {
        scheduler.cancel(holdRunnable);
        cancelPendingTap();
        cancelPendingSecondClick();

        boolean wasRemote = isRemoteSessionActive();
        boolean wasAnyDragging = isDragging();

        state = State.IDLE;
        activePointerCount = 0;
        primaryPointerId = -1;
        cursorMoveStarted = false;
        bridgeToastShownForGesture = false;
        multiFinger.reset();

        if (wasRemote) {
            listener.onEvdevCancel();
        }
        if (wasAnyDragging) {
            listener.onDragStateChanged(false);
        }
    }

    public void onTouchEvent(
            int actionMasked,
            int actionIndex,
            long eventTimeMs,
            int[] pointerIds,
            float[] screenXs,
            float[] screenYs,
            int pointerCount) {

        if (pointerCount <= 0 && actionMasked != ACTION_CANCEL) {
            return;
        }

        // While MouseBridgeDaemon V5 owns live drag/scroll via kernel /dev/input/eventX:
        // Android 14's InputDispatcher intentionally sends ACTION_CANCEL to TouchpadOverlayView
        // when deviceId=-1 ACTION_DOWN is injected. Ignore that ACTION_CANCEL until lift!
        if (state == State.DRAGGING_EVDEV || state == State.SCROLLING_EVDEV) {
            if (actionMasked == ACTION_DOWN) {
                boolean wasDragging = (state == State.DRAGGING_EVDEV);
                state = State.IDLE;
                listener.onEvdevCancel();
                if (wasDragging) {
                    listener.onDragStateChanged(false);
                }
            } else {
                if (actionMasked == ACTION_CANCEL || actionMasked == ACTION_UP) {
                    activePointerCount = 0;
                }
                return;
            }
        }

        if (actionMasked == ACTION_UP || actionMasked == ACTION_CANCEL) {
            activePointerCount = 0;
        } else if (actionMasked == ACTION_POINTER_UP) {
            activePointerCount = Math.max(0, pointerCount - 1);
        } else {
            activePointerCount = pointerCount;
        }

        if (state == State.SUPPRESSED_SYNTHETIC) {
            if (actionMasked == ACTION_UP || actionMasked == ACTION_CANCEL) {
                state = State.IDLE;
                listener.onSuppressedSyntheticEnded();
            }
            return;
        }

        switch (actionMasked) {
            case ACTION_DOWN:
                handleActionDown(eventTimeMs, pointerIds[0], screenXs[0], screenYs[0]);
                break;

            case ACTION_POINTER_DOWN:
                handlePointerDown(eventTimeMs, pointerIds, screenXs, screenYs, pointerCount);
                break;

            case ACTION_MOVE:
                handleActionMove(eventTimeMs, pointerIds, screenXs, screenYs, pointerCount);
                break;

            case ACTION_POINTER_UP:
                handlePointerUp(eventTimeMs, pointerIds, screenXs, screenYs, pointerCount);
                break;

            case ACTION_UP:
                handleActionUp(eventTimeMs, pointerIds[0], screenXs[0], screenYs[0]);
                break;

            case ACTION_CANCEL:
                reset();
                break;

            default:
                break;
        }
    }

    private void handleActionDown(long eventTimeMs, int pointerId, float screenX, float screenY) {
        if (syntheticGuardArmed) {
            long age = eventTimeMs - syntheticGuardArmedTimeMs;
            float dist = hypot(screenX - syntheticGuardScreenX, screenY - syntheticGuardScreenY);
            if (age >= -50L && age <= SYNTHETIC_GUARD_WINDOW_MS
                    && dist <= geometry.dpToPx(SYNTHETIC_GUARD_RADIUS_DP)) {
                syntheticGuardArmed = false;
                scheduler.cancel(holdRunnable);
                state = State.SUPPRESSED_SYNTHETIC;
                listener.onSyntheticTouchIntercepted();
                return;
            }
            if (age > SYNTHETIC_GUARD_WINDOW_MS) {
                syntheticGuardArmed = false;
            }
        }

        scheduler.cancel(holdRunnable);
        // Pause any pending buffered tap timer while a finger is down (never inject mid-touch!)
        scheduler.cancel(pendingTapRunnable);
        pendingTapDeferredForMove = false;

        primaryPointerId = pointerId;
        downTimeMs = eventTimeMs;
        downScreenX = screenX;
        downScreenY = screenY;
        lastScreenX = screenX;
        lastScreenY = screenY;
        latestFingerX = screenX;
        latestFingerY = screenY;
        maxOneFingerDispPx = 0f;
        cursorMoveStarted = false;
        bridgeToastShownForGesture = false;
        multiFinger.clearExceededThreePointers();

        long effectiveWindowMs = Math.max(DOUBLE_TAP_WINDOW_MS, doubleTapClickDelayMs);
        boolean withinDoubleTapWindow = (eventTimeMs - lastTapUpTimeMs) <= effectiveWindowMs
                && hypot(geometry.getCursorScreenX() - lastTapCursorX,
                        geometry.getCursorScreenY() - lastTapCursorY) <= geometry.dpToPx(24f);

        if (doubleTapHoldDrag && withinDoubleTapWindow) {
            // 2nd tap within window: holding 160 ms activates drag (with 0 pre-clicks if buffered!);
            // lifting quickly fires double-click!
            state = State.SECOND_TAP_CANDIDATE;
            scheduler.schedule(holdRunnable, DOUBLE_TAP_HOLD_MS);
            return;
        }

        // Outside double-tap window -> discard any stale buffered tap flag
        pendingTapActive = false;

        state = State.ONE_FINGER;
        if (!doubleTapHoldDrag) {
            scheduler.schedule(holdRunnable, SINGLE_HOLD_DRAG_MS);
        }
    }

    private void handlePointerDown(
            long eventTimeMs, int[] pointerIds, float[] screenXs, float[] screenYs, int pointerCount) {
        scheduler.cancel(holdRunnable);
        cancelPendingTap();

        if (state == State.DRAGGING_UNAVAILABLE_HOLD) {
            listener.onDragStateChanged(false);
        }

        if (pointerCount == 2) {
            state = State.TWO_FINGERS;
            multiFinger.beginTwoFingers(eventTimeMs, pointerIds, screenXs, screenYs);
        } else if (pointerCount == 3) {
            state = State.THREE_FINGERS;
            multiFinger.beginThreeFingers(eventTimeMs, pointerIds, screenXs, screenYs);
        } else if (pointerCount > 3) {
            multiFinger.markExceededThreePointers();
        }
    }

    private void handleActionMove(
            long eventTimeMs, int[] pointerIds, float[] screenXs, float[] screenYs, int pointerCount) {

        if (state == State.SECOND_TAP_CANDIDATE) {
            int idx = findPointerIndex(pointerIds, pointerCount, primaryPointerId);
            if (idx < 0) {
                return;
            }
            float x = screenXs[idx];
            float y = screenYs[idx];
            latestFingerX = x;
            latestFingerY = y;
            float totalDisp = hypot(x - downScreenX, y - downScreenY);
            if (totalDisp > maxOneFingerDispPx) {
                maxOneFingerDispPx = totalDisp;
            }
            // Moved > 12 dp before 160 ms hold expired -> user tapped then immediately swiped cursor
            if (maxOneFingerDispPx > geometry.dpToPx(DRAG_HOLD_CANCEL_DISP_DP)) {
                scheduler.cancel(holdRunnable);
                if (pendingTapActive) {
                    pendingTapActive = false;
                    pendingTapDeferredForMove = true;
                }
                state = State.ONE_FINGER;
                cursorMoveStarted = true;
                lastScreenX = x;
                lastScreenY = y;
            }
            return;
        }

        if (state == State.ONE_FINGER) {
            int idx = findPointerIndex(pointerIds, pointerCount, primaryPointerId);
            if (idx < 0) {
                return;
            }
            float x = screenXs[idx];
            float y = screenYs[idx];
            latestFingerX = x;
            latestFingerY = y;
            float totalDisp = hypot(x - downScreenX, y - downScreenY);
            if (totalDisp > maxOneFingerDispPx) {
                maxOneFingerDispPx = totalDisp;
            }
            if (maxOneFingerDispPx > geometry.dpToPx(DRAG_HOLD_CANCEL_DISP_DP)) {
                scheduler.cancel(holdRunnable);
            }

            if (!cursorMoveStarted) {
                if (maxOneFingerDispPx < geometry.dpToPx(CURSOR_MOVE_SLOP_DP)) {
                    return;
                }
                cursorMoveStarted = true;
                lastScreenX = x;
                lastScreenY = y;
                return;
            }

            float rawDx = x - lastScreenX;
            float rawDy = y - lastScreenY;
            lastScreenX = x;
            lastScreenY = y;

            if (hypot(rawDx, rawDy) > geometry.dpToPx(MAX_SINGLE_EVENT_DELTA_DP)) {
                return;
            }

            float dx = rawDx * sensitivity;
            float dy = rawDy * sensitivity;
            if (dx != 0f || dy != 0f) {
                geometry.moveCursorBy(dx, dy);
                listener.onCursorMoved(geometry.getCursorScreenX(), geometry.getCursorScreenY());
            }
            return;
        }

        if (state == State.DRAGGING_UNAVAILABLE_HOLD) {
            int idx = findPointerIndex(pointerIds, pointerCount, primaryPointerId);
            if (idx < 0) {
                return;
            }
            float x = screenXs[idx];
            float y = screenYs[idx];
            latestFingerX = x;
            latestFingerY = y;
            float totalDisp = hypot(x - downScreenX, y - downScreenY);
            if (totalDisp > maxOneFingerDispPx) {
                maxOneFingerDispPx = totalDisp;
            }
            if (maxOneFingerDispPx > geometry.dpToPx(DRAG_HOLD_CANCEL_DISP_DP)) {
                if (!bridgeToastShownForGesture) {
                    bridgeToastShownForGesture = true;
                    listener.onDragRequiresBridge();
                }
                float rawDx = x - lastScreenX;
                float rawDy = y - lastScreenY;
                if (hypot(rawDx, rawDy) <= geometry.dpToPx(MAX_SINGLE_EVENT_DELTA_DP)) {
                    float dx = rawDx * sensitivity;
                    float dy = rawDy * sensitivity;
                    if (dx != 0f || dy != 0f) {
                        geometry.moveCursorBy(dx, dy);
                        listener.onCursorMoved(geometry.getCursorScreenX(), geometry.getCursorScreenY());
                    }
                }
            }
            lastScreenX = x;
            lastScreenY = y;
            return;
        }

        if (state == State.TWO_FINGERS) {
            if (multiFinger.updateTwoFingerScroll(
                    pointerIds, screenXs, screenYs, pointerCount, true, MAX_SINGLE_EVENT_DELTA_DP)) {
                state = State.SCROLLING_EVDEV;
            }
            return;
        }

        if (state == State.THREE_FINGERS) {
            multiFinger.updateThreeFingerDisplacement(pointerIds, screenXs, screenYs, pointerCount);
        }
    }

    private void handlePointerUp(
            long eventTimeMs, int[] pointerIds, float[] screenXs, float[] screenYs, int pointerCount) {
        if (state == State.TWO_FINGERS) {
            multiFinger.updateTwoFingerScroll(
                    pointerIds, screenXs, screenYs, pointerCount, false, MAX_SINGLE_EVENT_DELTA_DP);
            state = State.TWO_FINGERS_FINISHING;
            return;
        }
        if (state == State.THREE_FINGERS) {
            multiFinger.updateThreeFingerDisplacement(pointerIds, screenXs, screenYs, pointerCount);
        }
    }

    private void handleActionUp(long eventTimeMs, int pointerId, float screenX, float screenY) {
        scheduler.cancel(holdRunnable);
        State prevState = state;
        state = State.IDLE;

        if (prevState == State.SECOND_TAP_CANDIDATE) {
            float totalDisp = Math.max(maxOneFingerDispPx, hypot(screenX - downScreenX, screenY - downScreenY));
            long duration = eventTimeMs - downTimeMs;
            boolean hadBufferedFirstTap = pendingTapActive;
            pendingTapActive = false;
            pendingTapDeferredForMove = false;

            if (duration < TAP_MAX_DURATION_MS && totalDisp < geometry.dpToPx(TAP_MAX_DISP_DP)) {
                float clickX = lastTapCursorX;
                float clickY = lastTapCursorY;
                lastTapUpTimeMs = -10_000L;
                if (hadBufferedFirstTap) {
                    // Tap 1 was held back waiting for possible drag -> replay true double-click
                    // (click 1 now + click 2 after 65 ms so Android recognizes the double-tap!)
                    listener.onLeftClick(clickX, clickY, false);
                    pendingSecondClickActive = true;
                    pendingSecondClickX = clickX;
                    pendingSecondClickY = clickY;
                    scheduler.schedule(secondClickReplayRunnable, DOUBLE_CLICK_REPLAY_GAP_MS);
                } else {
                    // Tap 1 already fired -> emit 2nd click immediately at locked cursor coords
                    listener.onLeftClick(clickX, clickY, true);
                }
            } else {
                if (hadBufferedFirstTap) {
                    listener.onLeftClick(pendingTapX, pendingTapY, false);
                }
                listener.onCursorGestureFinished(geometry.getCursorScreenX(), geometry.getCursorScreenY());
            }
            return;
        }

        if (prevState == State.ONE_FINGER) {
            float totalDisp = Math.max(maxOneFingerDispPx, hypot(screenX - downScreenX, screenY - downScreenY));
            long duration = eventTimeMs - downTimeMs;

            if (pendingTapDeferredForMove) {
                pendingTapDeferredForMove = false;
                if (duration < DEFERRED_TAP_MOVE_MAX_MS) {
                    listener.onLeftClick(pendingTapX, pendingTapY, false);
                }
                listener.onCursorGestureFinished(geometry.getCursorScreenX(), geometry.getCursorScreenY());
                return;
            }

            // Long press right-click in double_tap_hold mode (zero conflict with drag!)
            if (doubleTapHoldDrag
                    && rightClickLongPress
                    && duration >= LONG_PRESS_RIGHT_CLICK_MS
                    && totalDisp <= geometry.dpToPx(DRAG_HOLD_CANCEL_DISP_DP)) {
                listener.onRightClick(geometry.getCursorScreenX(), geometry.getCursorScreenY());
                return;
            }

            if (duration < TAP_MAX_DURATION_MS && totalDisp < geometry.dpToPx(TAP_MAX_DISP_DP)) {
                long effectiveWindowMs = Math.max(DOUBLE_TAP_WINDOW_MS, doubleTapClickDelayMs);
                boolean isSecondTap = (eventTimeMs - lastTapUpTimeMs) <= effectiveWindowMs
                        && hypot(geometry.getCursorScreenX() - lastTapCursorX,
                                geometry.getCursorScreenY() - lastTapCursorY) <= geometry.dpToPx(24f);

                if (doubleTapHoldDrag && doubleTapClickDelayMs > 0 && !isSecondTap) {
                    // Buffer tap 1 for doubleTapClickDelayMs ONLY in double_tap_hold mode:
                    // if tap 2 + hold arrives in time, drag starts with ZERO pre-click!
                    float clickX = geometry.getCursorScreenX();
                    float clickY = geometry.getCursorScreenY();
                    lastTapUpTimeMs = eventTimeMs;
                    lastTapCursorX = clickX;
                    lastTapCursorY = clickY;
                    pendingTapActive = true;
                    pendingTapX = clickX;
                    pendingTapY = clickY;
                    scheduler.schedule(pendingTapRunnable, doubleTapClickDelayMs);
                    return;
                }

                // Instant 0 ms click (always in single_hold mode, or when delay == 0, or 2nd tap)
                float clickX;
                float clickY;
                if (isSecondTap) {
                    clickX = lastTapCursorX;
                    clickY = lastTapCursorY;
                    lastTapUpTimeMs = -10_000L;
                } else {
                    clickX = geometry.getCursorScreenX();
                    clickY = geometry.getCursorScreenY();
                    lastTapUpTimeMs = eventTimeMs;
                    lastTapCursorX = clickX;
                    lastTapCursorY = clickY;
                }
                listener.onLeftClick(clickX, clickY, isSecondTap);
            } else {
                listener.onCursorGestureFinished(geometry.getCursorScreenX(), geometry.getCursorScreenY());
            }
            return;
        }

        if (prevState == State.DRAGGING_UNAVAILABLE_HOLD) {
            listener.onDragStateChanged(false);
            long holdDuration = eventTimeMs - downTimeMs;
            float totalDisp = Math.max(maxOneFingerDispPx, hypot(screenX - downScreenX, screenY - downScreenY));
            if (!doubleTapHoldDrag
                    && rightClickLongPress
                    && holdDuration >= LONG_PRESS_RIGHT_CLICK_MS
                    && totalDisp <= geometry.dpToPx(DRAG_HOLD_CANCEL_DISP_DP)) {
                listener.onRightClick(geometry.getCursorScreenX(), geometry.getCursorScreenY());
            } else {
                listener.onCursorGestureFinished(geometry.getCursorScreenX(), geometry.getCursorScreenY());
            }
            return;
        }

        if (prevState == State.TWO_FINGERS || prevState == State.TWO_FINGERS_FINISHING) {
            multiFinger.finishTwoFingers(eventTimeMs);
            return;
        }

        if (prevState == State.THREE_FINGERS) {
            multiFinger.finishThreeFingers(eventTimeMs);
        }
    }

    private void onPendingTapTimeout() {
        if (!pendingTapActive) {
            return;
        }
        pendingTapActive = false;
        pendingTapDeferredForMove = false;
        listener.onLeftClick(pendingTapX, pendingTapY, false);
    }

    private void onSecondClickReplayTimeout() {
        if (!pendingSecondClickActive) {
            return;
        }
        pendingSecondClickActive = false;
        listener.onLeftClick(pendingSecondClickX, pendingSecondClickY, true);
    }

    private void cancelPendingTap() {
        scheduler.cancel(pendingTapRunnable);
        pendingTapActive = false;
        pendingTapDeferredForMove = false;
    }

    private void cancelPendingSecondClick() {
        scheduler.cancel(secondClickReplayRunnable);
        pendingSecondClickActive = false;
    }

    private void onDragHoldTimeout() {
        boolean fromSecondTap = (state == State.SECOND_TAP_CANDIDATE);
        boolean fromSingleHold = (!doubleTapHoldDrag && state == State.ONE_FINGER);
        if (!fromSecondTap && !fromSingleHold) {
            return;
        }
        if (maxOneFingerDispPx > geometry.dpToPx(DRAG_HOLD_CANCEL_DISP_DP)) {
            return;
        }

        // Discard any buffered tap 1 so dragging NEVER fires an accidental click beforehand!
        cancelPendingTap();

        float startX = fromSecondTap ? lastTapCursorX : geometry.getCursorScreenX();
        float startY = fromSecondTap ? lastTapCursorY : geometry.getCursorScreenY();
        if (fromSecondTap) {
            lastTapUpTimeMs = -10_000L;
            geometry.setCursorScreen(startX, startY);
        }

        lastScreenX = latestFingerX;
        lastScreenY = latestFingerY;

        if (evdevBridgeAvailable) {
            state = State.DRAGGING_EVDEV;
            listener.onDragStateChanged(true);
            listener.onEvdevDragStart(startX, startY, sensitivity);
        } else {
            state = State.DRAGGING_UNAVAILABLE_HOLD;
            listener.onDragStateChanged(true);
            if (fromSecondTap || !rightClickLongPress) {
                bridgeToastShownForGesture = true;
                listener.onDragRequiresBridge();
            }
        }
    }

    private static int findPointerIndex(int[] pointerIds, int count, int targetId) {
        return MultiFingerGestureTracker.findPointerIndex(pointerIds, count, targetId);
    }

    private static float hypot(float dx, float dy) {
        return (float) Math.hypot(dx, dy);
    }
}
