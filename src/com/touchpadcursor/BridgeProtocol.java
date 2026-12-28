package com.touchpadcursor;

/**
 * Pure-Java protocol parsing and parameter validation helpers for {@link MouseBridgeDaemon} (V5).
 *
 * Strictly validates all numeric arguments against NaN/Infinity and sane screen bounds before
 * any input injection or evdev session state is touched.
 */
final class BridgeProtocol {

    static final float MIN_COORD_BOUND = -10000f;
    static final float MAX_COORD_BOUND = 20000f;
    static final int MAX_DISPLAY_DIM = 16384;

    static final long MIN_SWIPE_DURATION_MS = 120L;
    static final long MAX_SWIPE_DURATION_MS = 800L;

    static final class DragStartArgs {
        final float cursorX;
        final float cursorY;
        final int screenW;
        final int screenH;
        final int rotation;
        final float sensitivity;

        DragStartArgs(
                float cursorX, float cursorY, int screenW, int screenH,
                int rotation, float sensitivity) {
            this.cursorX = cursorX;
            this.cursorY = cursorY;
            this.screenW = screenW;
            this.screenH = screenH;
            this.rotation = rotation;
            this.sensitivity = sensitivity;
        }
    }

    static final class ScrollStartArgs {
        final float anchorX;
        final float anchorY;
        final int screenW;
        final int screenH;
        final int rotation;
        final float speed;
        final boolean invert;
        final boolean horizontal;
        final float safeInsetPx;
        final float initDx;
        final float initDy;

        ScrollStartArgs(
                float anchorX, float anchorY, int screenW, int screenH, int rotation,
                float speed, boolean invert, boolean horizontal,
                float safeInsetPx, float initDx, float initDy) {
            this.anchorX = anchorX;
            this.anchorY = anchorY;
            this.screenW = screenW;
            this.screenH = screenH;
            this.rotation = rotation;
            this.speed = speed;
            this.invert = invert;
            this.horizontal = horizontal;
            this.safeInsetPx = safeInsetPx;
            this.initDx = initDx;
            this.initDy = initDy;
        }
    }

    static final class SwipeArgs {
        final float startX;
        final float startY;
        final float endX;
        final float endY;
        final long durationMs;

        SwipeArgs(float startX, float startY, float endX, float endY, long durationMs) {
            this.startX = startX;
            this.startY = startY;
            this.endX = endX;
            this.endY = endY;
            this.durationMs = durationMs;
        }
    }

    private BridgeProtocol() {
    }

    static float parseFiniteFloat(String s) {
        float v = Float.parseFloat(s);
        if (!Float.isFinite(v)) {
            throw new IllegalArgumentException("Non-finite float value");
        }
        return v;
    }

    static float parseCoord(String s) {
        float v = parseFiniteFloat(s);
        if (v < MIN_COORD_BOUND || v > MAX_COORD_BOUND) {
            throw new IllegalArgumentException("Coordinate out of bounds");
        }
        return v;
    }

    static int parseDisplayDim(String s) {
        int v = Integer.parseInt(s);
        if (v < 1 || v > MAX_DISPLAY_DIM) {
            throw new IllegalArgumentException("Display dimension out of bounds");
        }
        return v;
    }

    static int parseRotation(String s) {
        int v = Integer.parseInt(s);
        if (v < 0 || v > 3) {
            throw new IllegalArgumentException("Display rotation out of bounds");
        }
        return v;
    }

    static long parseSwipeDurationMs(String s) {
        long raw = Long.parseLong(s);
        return Math.max(MIN_SWIPE_DURATION_MS, Math.min(MAX_SWIPE_DURATION_MS, raw));
    }

    static float clamp(float val, float min, float max) {
        return Math.max(min, Math.min(max, val));
    }

    static SwipeArgs parseSwipeArgs(String[] parts) {
        return new SwipeArgs(
                parseCoord(parts[1]),
                parseCoord(parts[2]),
                parseCoord(parts[3]),
                parseCoord(parts[4]),
                parseSwipeDurationMs(parts[5]));
    }

    static DragStartArgs parseDragStartArgs(String[] parts) {
        return new DragStartArgs(
                parseCoord(parts[1]),
                parseCoord(parts[2]),
                parseDisplayDim(parts[3]),
                parseDisplayDim(parts[4]),
                parseRotation(parts[5]),
                clamp(parseFiniteFloat(parts[6]), 0.1f, 10.0f));
    }

    static ScrollStartArgs parseScrollStartArgs(String[] parts) {
        return new ScrollStartArgs(
                parseCoord(parts[1]),
                parseCoord(parts[2]),
                parseDisplayDim(parts[3]),
                parseDisplayDim(parts[4]),
                parseRotation(parts[5]),
                clamp(parseFiniteFloat(parts[6]), 0.1f, 10.0f),
                "1".equals(parts[7]),
                "1".equals(parts[8]),
                clamp(parseFiniteFloat(parts[9]), 0f, 2000f),
                clamp(parseFiniteFloat(parts[10]), -2000f, 2000f),
                clamp(parseFiniteFloat(parts[11]), -2000f, 2000f));
    }
}
