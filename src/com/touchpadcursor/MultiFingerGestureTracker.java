package com.touchpadcursor;

/**
 * Pure-Java tracker for 2-finger scrolling / 2-finger right-click and 3-finger deactivation
 * gestures, owned by {@link GestureEngine}.
 *
 * Encapsulates midpoint tracking, axis locking, evdev scroll handoff, fallback accessibility
 * stepwise/exact scrolling, scroll visual indicator lifecycle, and 3-finger displacement checks.
 */
final class MultiFingerGestureTracker {

    private enum ScrollAxis {
        NONE,
        VERTICAL,
        HORIZONTAL
    }

    private final GeometryState geometry;
    private final GestureEngine.Listener listener;

    private float scrollSpeed = TouchpadPrefs.DEFAULT_SCROLL_SPEED;
    private boolean invertScroll = false;
    private boolean a11yLiveHybridScroll = false;
    private boolean rightClickLongPress = false;
    private boolean evdevBridgeAvailable = false;

    // 2-finger tracking
    private int scrollPtrId0 = -1;
    private int scrollPtrId1 = -1;
    private long twoFingerStartTimeMs = 0L;
    private float twoFingerStartMidX = 0f;
    private float twoFingerStartMidY = 0f;
    private float prevTwoFingerMidX = 0f;
    private float prevTwoFingerMidY = 0f;
    private float accumScrollDx = 0f;
    private float accumScrollDy = 0f;
    private float a11yLiveBufferX = 0f;
    private float a11yLiveBufferY = 0f;
    private float maxTwoFingerDispPx = 0f;
    private ScrollAxis scrollAxis = ScrollAxis.NONE;
    private boolean a11yLiveSucceededThisGesture = false;
    private boolean a11yLiveFailedThisGesture = false;
    private boolean scrollIndicatorShown = false;

    // 3-finger tracking
    private long threeFingerStartTimeMs = 0L;
    private final int[] threePtrIds = new int[3];
    private final float[] threeStartX = new float[3];
    private final float[] threeStartY = new float[3];
    private float maxThreeFingerDispPx = 0f;
    private boolean exceededThreePointers = false;

    MultiFingerGestureTracker(GeometryState geometry, GestureEngine.Listener listener) {
        this.geometry = geometry;
        this.listener = listener;
    }

    void setEvdevBridgeAvailable(boolean available) {
        this.evdevBridgeAvailable = available;
    }

    void setScrollSpeed(float scrollSpeed) {
        this.scrollSpeed = scrollSpeed;
    }

    void setInvertScroll(boolean invertScroll) {
        this.invertScroll = invertScroll;
    }

    void setA11yLiveHybridScroll(boolean enabled) {
        this.a11yLiveHybridScroll = enabled;
    }

    void setRightClickLongPress(boolean rightClickLongPress) {
        this.rightClickLongPress = rightClickLongPress;
    }

    void clearExceededThreePointers() {
        this.exceededThreePointers = false;
    }

    void markExceededThreePointers() {
        this.exceededThreePointers = true;
    }

    void reset() {
        boolean wasScrollInd = scrollIndicatorShown;
        scrollPtrId0 = -1;
        scrollPtrId1 = -1;
        accumScrollDx = 0f;
        accumScrollDy = 0f;
        a11yLiveBufferX = 0f;
        a11yLiveBufferY = 0f;
        scrollAxis = ScrollAxis.NONE;
        scrollIndicatorShown = false;
        if (wasScrollInd) {
            listener.onScrollVisualIndicator(
                    false, geometry.getCursorScreenX(), geometry.getCursorScreenY(), 0f, 0f);
        }
    }

    void beginTwoFingers(long eventTimeMs, int[] pointerIds, float[] screenXs, float[] screenYs) {
        scrollPtrId0 = pointerIds[0];
        scrollPtrId1 = pointerIds[1];
        twoFingerStartTimeMs = eventTimeMs;
        float midX = 0.5f * (screenXs[0] + screenXs[1]);
        float midY = 0.5f * (screenYs[0] + screenYs[1]);
        twoFingerStartMidX = midX;
        twoFingerStartMidY = midY;
        prevTwoFingerMidX = midX;
        prevTwoFingerMidY = midY;
        accumScrollDx = 0f;
        accumScrollDy = 0f;
        a11yLiveBufferX = 0f;
        a11yLiveBufferY = 0f;
        maxTwoFingerDispPx = 0f;
        scrollAxis = ScrollAxis.NONE;
        a11yLiveSucceededThisGesture = false;
        a11yLiveFailedThisGesture = false;
        scrollIndicatorShown = false;
    }

    void beginThreeFingers(long eventTimeMs, int[] pointerIds, float[] screenXs, float[] screenYs) {
        if (scrollIndicatorShown) {
            scrollIndicatorShown = false;
            listener.onScrollVisualIndicator(
                    false, geometry.getCursorScreenX(), geometry.getCursorScreenY(), 0f, 0f);
        }
        threeFingerStartTimeMs = eventTimeMs;
        maxThreeFingerDispPx = 0f;
        for (int i = 0; i < 3; i++) {
            threePtrIds[i] = pointerIds[i];
            threeStartX[i] = screenXs[i];
            threeStartY[i] = screenYs[i];
        }
        accumScrollDx = 0f;
        accumScrollDy = 0f;
    }

    /**
     * Updates 2-finger scroll accumulation.
     *
     * @return {@code true} if the gesture handed off to kernel evdev live scrolling
     *         (caller should transition state to {@code SCROLLING_EVDEV}).
     */
    boolean updateTwoFingerScroll(
            int[] pointerIds,
            float[] screenXs,
            float[] screenYs,
            int pointerCount,
            boolean allowLive,
            float maxSingleEventDeltaDp) {
        int i0 = findPointerIndex(pointerIds, pointerCount, scrollPtrId0);
        int i1 = findPointerIndex(pointerIds, pointerCount, scrollPtrId1);
        if (i0 < 0 || i1 < 0) {
            return false;
        }
        float midX = 0.5f * (screenXs[i0] + screenXs[i1]);
        float midY = 0.5f * (screenYs[i0] + screenYs[i1]);

        float stepDx = midX - prevTwoFingerMidX;
        float stepDy = midY - prevTwoFingerMidY;
        prevTwoFingerMidX = midX;
        prevTwoFingerMidY = midY;

        if (hypot(stepDx, stepDy) > geometry.dpToPx(maxSingleEventDeltaDp)) {
            return false;
        }

        accumScrollDx += stepDx;
        accumScrollDy += stepDy;
        a11yLiveBufferX += stepDx;
        a11yLiveBufferY += stepDy;

        float totalDisp = hypot(midX - twoFingerStartMidX, midY - twoFingerStartMidY);
        if (totalDisp > maxTwoFingerDispPx) {
            maxTwoFingerDispPx = totalDisp;
        }

        if (scrollAxis == ScrollAxis.NONE && totalDisp >= geometry.dpToPx(GestureEngine.SCROLL_AXIS_LOCK_DP)) {
            if (Math.abs(accumScrollDx) > Math.abs(accumScrollDy) * 1.5f) {
                scrollAxis = ScrollAxis.HORIZONTAL;
            } else {
                scrollAxis = ScrollAxis.VERTICAL;
            }
        }

        if (!allowLive || scrollAxis == ScrollAxis.NONE) {
            return false;
        }

        if (evdevBridgeAvailable) {
            boolean horizontal = (scrollAxis == ScrollAxis.HORIZONTAL);
            float initDx = horizontal ? (accumScrollDx * scrollSpeed) : 0f;
            float initDy = horizontal ? 0f : (accumScrollDy * scrollSpeed);
            if (invertScroll) {
                initDx = -initDx;
                initDy = -initDy;
            }
            listener.onEvdevScrollStart(
                    geometry.getCursorScreenX(),
                    geometry.getCursorScreenY(),
                    scrollSpeed,
                    invertScroll,
                    horizontal,
                    initDx,
                    initDy);
            return true;
        }

        if (a11yLiveHybridScroll && !a11yLiveFailedThisGesture) {
            float stepPx = geometry.dpToPx(GestureEngine.A11Y_SCROLL_BASE_STEP_DP / scrollSpeed);
            if (scrollAxis == ScrollAxis.VERTICAL && Math.abs(a11yLiveBufferY) >= stepPx) {
                float signedStep = invertScroll ? -a11yLiveBufferY : a11yLiveBufferY;
                boolean ok = listener.onA11yLiveScrollStep(
                        geometry.getCursorScreenX(), geometry.getCursorScreenY(), 0f, signedStep);
                if (ok) {
                    a11yLiveSucceededThisGesture = true;
                    a11yLiveBufferY -= Math.copySign(stepPx, a11yLiveBufferY);
                } else {
                    a11yLiveFailedThisGesture = true;
                }
            } else if (scrollAxis == ScrollAxis.HORIZONTAL && Math.abs(a11yLiveBufferX) >= stepPx) {
                float signedStep = invertScroll ? -a11yLiveBufferX : a11yLiveBufferX;
                boolean ok = listener.onA11yLiveScrollStep(
                        geometry.getCursorScreenX(), geometry.getCursorScreenY(), signedStep, 0f);
                if (ok) {
                    a11yLiveSucceededThisGesture = true;
                    a11yLiveBufferX -= Math.copySign(stepPx, a11yLiveBufferX);
                } else {
                    a11yLiveFailedThisGesture = true;
                }
            }
        }

        if (!a11yLiveSucceededThisGesture
                && totalDisp >= geometry.dpToPx(GestureEngine.SCROLL_MIN_DISTANCE_DP)) {
            scrollIndicatorShown = true;
            float visDx = (scrollAxis == ScrollAxis.HORIZONTAL)
                    ? ((invertScroll ? -accumScrollDx : accumScrollDx) * scrollSpeed) : 0f;
            float visDy = (scrollAxis == ScrollAxis.HORIZONTAL)
                    ? 0f : ((invertScroll ? -accumScrollDy : accumScrollDy) * scrollSpeed);
            listener.onScrollVisualIndicator(
                    true, geometry.getCursorScreenX(), geometry.getCursorScreenY(), visDx, visDy);
        }
        return false;
    }

    void finishTwoFingers(long eventTimeMs) {
        if (scrollIndicatorShown) {
            scrollIndicatorShown = false;
            listener.onScrollVisualIndicator(
                    false, geometry.getCursorScreenX(), geometry.getCursorScreenY(), 0f, 0f);
        }

        long duration = eventTimeMs - twoFingerStartTimeMs;
        if (!a11yLiveSucceededThisGesture
                && duration < GestureEngine.TWO_FINGER_TAP_MAX_DURATION_MS
                && maxTwoFingerDispPx < geometry.dpToPx(GestureEngine.TWO_FINGER_TAP_MAX_DISP_DP)) {
            if (!rightClickLongPress) {
                listener.onRightClick(geometry.getCursorScreenX(), geometry.getCursorScreenY());
            }
            return;
        }

        if (a11yLiveSucceededThisGesture) {
            listener.onCursorGestureFinished(geometry.getCursorScreenX(), geometry.getCursorScreenY());
            return;
        }

        float minScrollPx = geometry.dpToPx(GestureEngine.SCROLL_MIN_DISTANCE_DP);
        float effectiveDx = (scrollAxis == ScrollAxis.HORIZONTAL) ? (accumScrollDx * scrollSpeed) : 0f;
        float effectiveDy = (scrollAxis == ScrollAxis.HORIZONTAL) ? 0f : (accumScrollDy * scrollSpeed);
        if (invertScroll) {
            effectiveDx = -effectiveDx;
            effectiveDy = -effectiveDy;
        }

        if (Math.hypot(effectiveDx, effectiveDy) >= minScrollPx) {
            GeometryState.ScrollSegment seg = geometry.computeScrollSegment(
                    geometry.getCursorScreenX(),
                    geometry.getCursorScreenY(),
                    effectiveDx,
                    effectiveDy);
            listener.onGestureScroll(seg.startX, seg.startY, seg.endX, seg.endY, seg.durationMs);
        } else {
            listener.onCursorGestureFinished(geometry.getCursorScreenX(), geometry.getCursorScreenY());
        }
    }

    void updateThreeFingerDisplacement(
            int[] pointerIds, float[] screenXs, float[] screenYs, int pointerCount) {
        for (int k = 0; k < 3; k++) {
            int idx = findPointerIndex(pointerIds, pointerCount, threePtrIds[k]);
            if (idx >= 0) {
                float disp = hypot(screenXs[idx] - threeStartX[k], screenYs[idx] - threeStartY[k]);
                if (disp > maxThreeFingerDispPx) {
                    maxThreeFingerDispPx = disp;
                }
            }
        }
    }

    void finishThreeFingers(long eventTimeMs) {
        long duration = eventTimeMs - threeFingerStartTimeMs;
        if (!exceededThreePointers
                && duration < GestureEngine.THREE_FINGER_MAX_DURATION_MS
                && maxThreeFingerDispPx < geometry.dpToPx(GestureEngine.THREE_FINGER_MAX_DISP_DP)) {
            listener.onThreeFingerDeactivate();
        }
    }

    static int findPointerIndex(int[] pointerIds, int count, int targetId) {
        for (int i = 0; i < count; i++) {
            if (pointerIds[i] == targetId) {
                return i;
            }
        }
        return -1;
    }

    private static float hypot(float dx, float dy) {
        return (float) Math.hypot(dx, dy);
    }
}
