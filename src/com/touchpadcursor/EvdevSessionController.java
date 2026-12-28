package com.touchpadcursor;

import android.view.MotionEvent;

import java.util.Locale;

/**
 * Pure-Java state machine managing kernel evdev-tracked live drag and live 2-finger scroll
 * sessions for {@link MouseBridgeDaemon}.
 *
 * Translates raw touchscreen deltas from {@link EvdevTouchTracker} into clean single-pointer
 * {@code ACTION_DOWN -> ACTION_MOVE -> ACTION_UP} streams at up to ~120 Hz (8 ms cap), performs
 * seamless edge re-anchoring for infinite scrolling, and streams {@code P}/{@code E}/{@code SE}
 * updates back to the connected client.
 */
final class EvdevSessionController {

    interface LineSender {
        void sendLine(String line);
    }

    static final long MIN_MOVE_INJECT_INTERVAL_MS = 8L; // ~120 Hz cap
    static final float MIN_SCROLL_COMMIT_TRAVEL_PX = 18f;

    private static final int SESSION_NONE = 0;
    private static final int SESSION_DRAG = 1;
    private static final int SESSION_SCROLL = 2;

    private final MouseBridgeDaemon.DaemonBackend backend;
    private final LineSender lineSender;
    private final boolean verbose;

    private final Object lock = new Object();
    private volatile boolean evdevReady = false;
    private EvdevTouchTracker.DeviceSpec evdevSpec = null;
    private EvdevTouchTracker evdevTracker = null;
    private final float[] tmpScreenDelta = new float[2];
    private final int[] tmpActiveSlots = new int[4];

    private int sessionMode = SESSION_NONE;
    private long sessionDownTimeMs = 0L;
    private long lastMoveInjectMs = 0L;
    private int sessionMoveCount = 0;
    private int sessionReanchorCount = 0;

    private int sessScreenW = 1080;
    private int sessScreenH = 2400;
    private int sessRotation = 0;

    // Live Drag session state
    private int dragSlot = -1;
    private int dragLastRawX = 0;
    private int dragLastRawY = 0;
    private float dragCursorX = 0f;
    private float dragCursorY = 0f;
    private float dragSensitivity = 1.6f;
    private boolean dragDirty = false;

    // Live Scroll session state
    private int scrollSlot0 = -1;
    private int scrollSlot1 = -1;
    private float scrollLastMidRawX = 0f;
    private float scrollLastMidRawY = 0f;
    private float scrollAnchorX = 0f;
    private float scrollAnchorY = 0f;
    private float scrollVirtualX = 0f;
    private float scrollVirtualY = 0f;
    private float scrollSpeed = 1.0f;
    private boolean scrollInvert = false;
    private boolean scrollHorizontal = false;
    private float scrollSafeLeft = 48f;
    private float scrollSafeRight = 1032f;
    private float scrollSafeTop = 48f;
    private float scrollSafeBottom = 2352f;
    private float scrollPendingDx = 0f;
    private float scrollPendingDy = 0f;
    private float scrollTotalTravelPx = 0f;

    EvdevSessionController(
            MouseBridgeDaemon.DaemonBackend backend,
            LineSender lineSender,
            boolean verbose) {
        this.backend = backend;
        this.lineSender = lineSender;
        this.verbose = verbose;
    }

    void attachEvdevDevice(EvdevTouchTracker.DeviceSpec spec, EvdevTouchTracker tracker) {
        synchronized (lock) {
            this.evdevSpec = spec;
            this.evdevTracker = tracker;
            this.evdevReady = (spec != null && tracker != null);
        }
    }

    void detachEvdevAndCancel() {
        evdevReady = false;
        cancelActiveSession(true);
    }

    boolean isEvdevReady() {
        return evdevReady;
    }

    EvdevTouchTracker.DeviceSpec getEvdevSpec() {
        synchronized (lock) {
            return evdevSpec;
        }
    }

    boolean isSessionActiveForTest() {
        synchronized (lock) {
            return sessionMode != SESSION_NONE;
        }
    }

    int getReanchorCountForTest() {
        synchronized (lock) {
            return sessionReanchorCount;
        }
    }

    void processRawRecord(byte[] buf, int offset, int recSize) {
        synchronized (lock) {
            if (evdevTracker != null && evdevTracker.processRawRecord(buf, offset, recSize)) {
                onEvdevFrameLocked();
            }
        }
    }

    void startDrag(BridgeProtocol.DragStartArgs args) {
        synchronized (lock) {
            if (!evdevReady || evdevTracker == null) {
                lineSender.sendLine(String.format(Locale.US, "E %.1f %.1f", args.cursorX, args.cursorY));
                return;
            }
            if (sessionMode != SESSION_NONE) {
                finishActiveSessionLocked(true, false);
            }

            int slot = evdevTracker.findFirstActiveSlot();
            if (slot < 0) {
                if (verbose) {
                    System.out.println("ED skipped: no active evdev finger");
                }
                lineSender.sendLine(String.format(Locale.US, "E %.1f %.1f", args.cursorX, args.cursorY));
                return;
            }

            sessScreenW = Math.max(1, args.screenW);
            sessScreenH = Math.max(1, args.screenH);
            sessRotation = args.rotation;

            dragSlot = slot;
            dragLastRawX = evdevTracker.getSlotX(slot);
            dragLastRawY = evdevTracker.getSlotY(slot);
            dragCursorX = BridgeProtocol.clamp(args.cursorX, 0f, sessScreenW - 1f);
            dragCursorY = BridgeProtocol.clamp(args.cursorY, 0f, sessScreenH - 1f);
            dragSensitivity = args.sensitivity;
            dragDirty = false;
            sessionMoveCount = 0;

            long now = backend.uptimeMillis();
            boolean ok = backend.injectTouchEvent(
                    now, now, MotionEvent.ACTION_DOWN, dragCursorX, dragCursorY, 1.0f);
            if (!ok) {
                System.err.println("ED ACTION_DOWN failed at (" + dragCursorX + "," + dragCursorY + ")");
                lineSender.sendLine(String.format(Locale.US, "E %.1f %.1f", dragCursorX, dragCursorY));
                return;
            }

            sessionMode = SESSION_DRAG;
            sessionDownTimeMs = now;
            lastMoveInjectMs = now;
            if (verbose) {
                System.out.println(String.format(
                        Locale.US, "ED start slot=%d pos=(%.1f,%.1f) rot=%d sens=%.2f",
                        slot, dragCursorX, dragCursorY, args.rotation, args.sensitivity));
            }
        }
    }

    void startScroll(BridgeProtocol.ScrollStartArgs args) {
        synchronized (lock) {
            if (!evdevReady || evdevTracker == null) {
                lineSender.sendLine("SE");
                return;
            }
            if (sessionMode != SESSION_NONE) {
                finishActiveSessionLocked(true, false);
            }

            int count = evdevTracker.findActiveSlots(tmpActiveSlots, 2);
            if (count < 2) {
                if (verbose) {
                    System.out.println("ES skipped: only " + count + " active evdev finger(s)");
                }
                lineSender.sendLine("SE");
                return;
            }

            sessScreenW = Math.max(1, args.screenW);
            sessScreenH = Math.max(1, args.screenH);
            sessRotation = args.rotation;

            scrollSlot0 = tmpActiveSlots[0];
            scrollSlot1 = tmpActiveSlots[1];
            scrollLastMidRawX = 0.5f * (evdevTracker.getSlotX(scrollSlot0) + evdevTracker.getSlotX(scrollSlot1));
            scrollLastMidRawY = 0.5f * (evdevTracker.getSlotY(scrollSlot0) + evdevTracker.getSlotY(scrollSlot1));

            scrollAnchorX = BridgeProtocol.clamp(args.anchorX, 0f, sessScreenW - 1f);
            scrollAnchorY = BridgeProtocol.clamp(args.anchorY, 0f, sessScreenH - 1f);
            scrollVirtualX = scrollAnchorX;
            scrollVirtualY = scrollAnchorY;
            scrollSpeed = args.speed;
            scrollInvert = args.invert;
            scrollHorizontal = args.horizontal;

            float inset = Math.max(24f, args.safeInsetPx);
            scrollSafeLeft = Math.min(inset, sessScreenW * 0.25f);
            scrollSafeRight = Math.max(scrollSafeLeft + 4f, sessScreenW - scrollSafeLeft);
            scrollSafeTop = Math.min(inset, sessScreenH * 0.25f);
            scrollSafeBottom = Math.max(scrollSafeTop + 4f, sessScreenH - scrollSafeTop);

            scrollPendingDx = 0f;
            scrollPendingDy = 0f;
            scrollTotalTravelPx = 0f;
            sessionMoveCount = 0;
            sessionReanchorCount = 0;

            long now = backend.uptimeMillis();
            boolean ok = backend.injectTouchEvent(
                    now, now, MotionEvent.ACTION_DOWN, scrollAnchorX, scrollAnchorY, 1.0f);
            if (!ok) {
                System.err.println("ES ACTION_DOWN failed at (" + scrollAnchorX + "," + scrollAnchorY + ")");
                lineSender.sendLine("SE");
                return;
            }

            sessionMode = SESSION_SCROLL;
            sessionDownTimeMs = now;
            lastMoveInjectMs = now;

            // Apply initial axis-lock movement right away so there is zero dead-zone feel
            if (args.initDx != 0f || args.initDy != 0f) {
                applyScrollStepLocked(args.initDx, args.initDy, backend.uptimeMillis());
            }

            if (verbose) {
                System.out.println(String.format(
                        Locale.US, "ES start slots=(%d,%d) anchor=(%.1f,%.1f) axis=%s rot=%d spd=%.2f",
                        scrollSlot0, scrollSlot1, scrollAnchorX, scrollAnchorY,
                        args.horizontal ? "H" : "V", args.rotation, args.speed));
            }
        }
    }

    void cancelActiveSession(boolean notifyClient) {
        synchronized (lock) {
            if (sessionMode != SESSION_NONE) {
                finishActiveSessionLocked(true, notifyClient);
            }
        }
    }

    private void onEvdevFrameLocked() {
        if (sessionMode == SESSION_DRAG) {
            handleDragFrameLocked();
        } else if (sessionMode == SESSION_SCROLL) {
            handleScrollFrameLocked();
        }
    }

    private void handleDragFrameLocked() {
        if (!evdevTracker.isSlotActive(dragSlot)) {
            if (dragDirty) {
                long now = backend.uptimeMillis();
                backend.injectTouchEvent(
                        sessionDownTimeMs, now, MotionEvent.ACTION_MOVE, dragCursorX, dragCursorY, 1.0f);
                dragDirty = false;
            }
            finishActiveSessionLocked(false, true);
            return;
        }

        int rx = evdevTracker.getSlotX(dragSlot);
        int ry = evdevTracker.getSlotY(dragSlot);
        int dRawX = rx - dragLastRawX;
        int dRawY = ry - dragLastRawY;
        dragLastRawX = rx;
        dragLastRawY = ry;

        if (dRawX == 0 && dRawY == 0) {
            return;
        }

        evdevTracker.rawDeltaToScreenDelta(dRawX, dRawY, sessScreenW, sessScreenH, sessRotation, tmpScreenDelta);
        float maxSpike = Math.max(sessScreenW, sessScreenH) * 0.35f;
        if (Math.hypot(tmpScreenDelta[0], tmpScreenDelta[1]) > maxSpike) {
            return;
        }

        float nextX = BridgeProtocol.clamp(dragCursorX + tmpScreenDelta[0] * dragSensitivity, 0f, sessScreenW - 1f);
        float nextY = BridgeProtocol.clamp(dragCursorY + tmpScreenDelta[1] * dragSensitivity, 0f, sessScreenH - 1f);
        if (nextX != dragCursorX || nextY != dragCursorY) {
            dragCursorX = nextX;
            dragCursorY = nextY;
            dragDirty = true;
        }

        long now = backend.uptimeMillis();
        if (dragDirty && (now - lastMoveInjectMs) >= MIN_MOVE_INJECT_INTERVAL_MS) {
            backend.injectTouchEvent(
                    sessionDownTimeMs, now, MotionEvent.ACTION_MOVE, dragCursorX, dragCursorY, 1.0f);
            lineSender.sendLine(String.format(Locale.US, "P %.1f %.1f", dragCursorX, dragCursorY));
            lastMoveInjectMs = now;
            dragDirty = false;
            sessionMoveCount++;
        }
    }

    private void handleScrollFrameLocked() {
        if (!evdevTracker.isSlotActive(scrollSlot0) || !evdevTracker.isSlotActive(scrollSlot1)) {
            if (scrollPendingDx != 0f || scrollPendingDy != 0f) {
                applyScrollStepLocked(scrollPendingDx, scrollPendingDy, backend.uptimeMillis());
                scrollPendingDx = 0f;
                scrollPendingDy = 0f;
            }
            boolean cancelInsteadOfUp = (scrollTotalTravelPx < MIN_SCROLL_COMMIT_TRAVEL_PX);
            finishActiveSessionLocked(cancelInsteadOfUp, true);
            return;
        }

        float midRawX = 0.5f * (evdevTracker.getSlotX(scrollSlot0) + evdevTracker.getSlotX(scrollSlot1));
        float midRawY = 0.5f * (evdevTracker.getSlotY(scrollSlot0) + evdevTracker.getSlotY(scrollSlot1));
        float dRawX = midRawX - scrollLastMidRawX;
        float dRawY = midRawY - scrollLastMidRawY;
        scrollLastMidRawX = midRawX;
        scrollLastMidRawY = midRawY;

        if (dRawX == 0f && dRawY == 0f) {
            return;
        }

        evdevTracker.rawDeltaToScreenDelta(dRawX, dRawY, sessScreenW, sessScreenH, sessRotation, tmpScreenDelta);
        float maxSpike = Math.max(sessScreenW, sessScreenH) * 0.35f;
        if (Math.hypot(tmpScreenDelta[0], tmpScreenDelta[1]) > maxSpike) {
            return;
        }

        float dx = scrollHorizontal ? (tmpScreenDelta[0] * scrollSpeed) : 0f;
        float dy = scrollHorizontal ? 0f : (tmpScreenDelta[1] * scrollSpeed);
        if (scrollInvert) {
            dx = -dx;
            dy = -dy;
        }

        scrollPendingDx += dx;
        scrollPendingDy += dy;

        long now = backend.uptimeMillis();
        if ((now - lastMoveInjectMs) >= MIN_MOVE_INJECT_INTERVAL_MS
                && (Math.abs(scrollPendingDx) >= 0.5f || Math.abs(scrollPendingDy) >= 0.5f)) {
            applyScrollStepLocked(scrollPendingDx, scrollPendingDy, now);
            scrollPendingDx = 0f;
            scrollPendingDy = 0f;
            lastMoveInjectMs = now;
        }
    }

    private void applyScrollStepLocked(float deltaX, float deltaY, long now) {
        float nextX = scrollVirtualX + deltaX;
        float nextY = scrollVirtualY + deltaY;
        scrollTotalTravelPx += (float) Math.hypot(deltaX, deltaY);

        boolean hitEdge = (nextX < scrollSafeLeft || nextX > scrollSafeRight
                || nextY < scrollSafeTop || nextY > scrollSafeBottom);
        if (hitEdge) {
            float edgeX = BridgeProtocol.clamp(nextX, scrollSafeLeft, scrollSafeRight);
            float edgeY = BridgeProtocol.clamp(nextY, scrollSafeTop, scrollSafeBottom);
            float remX = nextX - edgeX;
            float remY = nextY - edgeY;

            backend.injectTouchEvent(sessionDownTimeMs, now, MotionEvent.ACTION_MOVE, edgeX, edgeY, 1.0f);
            backend.injectTouchEvent(sessionDownTimeMs, now + 1L, MotionEvent.ACTION_UP, edgeX, edgeY, 0.0f);

            // Re-anchor cleanly inside the open hole for seamless infinite scrolling
            long newDown = backend.uptimeMillis();
            if (newDown <= now + 1L) {
                newDown = now + 2L;
            }
            sessionDownTimeMs = newDown;
            scrollVirtualX = scrollAnchorX;
            scrollVirtualY = scrollAnchorY;
            backend.injectTouchEvent(
                    sessionDownTimeMs, newDown, MotionEvent.ACTION_DOWN, scrollAnchorX, scrollAnchorY, 1.0f);
            sessionReanchorCount++;

            if (remX != 0f || remY != 0f) {
                scrollVirtualX = BridgeProtocol.clamp(scrollAnchorX + remX, scrollSafeLeft, scrollSafeRight);
                scrollVirtualY = BridgeProtocol.clamp(scrollAnchorY + remY, scrollSafeTop, scrollSafeBottom);
                backend.injectTouchEvent(sessionDownTimeMs, newDown + 1L, MotionEvent.ACTION_MOVE,
                        scrollVirtualX, scrollVirtualY, 1.0f);
            }
            sessionMoveCount++;
            return;
        }

        scrollVirtualX = nextX;
        scrollVirtualY = nextY;
        backend.injectTouchEvent(
                sessionDownTimeMs, now, MotionEvent.ACTION_MOVE, scrollVirtualX, scrollVirtualY, 1.0f);
        sessionMoveCount++;
    }

    private void finishActiveSessionLocked(boolean cancelAction, boolean notifyClient) {
        int prevMode = sessionMode;
        sessionMode = SESSION_NONE;

        long now = backend.uptimeMillis();
        int action = cancelAction ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP;

        if (prevMode == SESSION_DRAG) {
            backend.injectTouchEvent(sessionDownTimeMs, now, action, dragCursorX, dragCursorY, 0.0f);
            if (verbose) {
                System.out.println(String.format(
                        Locale.US, "ED end action=%s moves=%d final=(%.1f,%.1f)",
                        cancelAction ? "CANCEL" : "UP", sessionMoveCount, dragCursorX, dragCursorY));
            }
            if (notifyClient) {
                lineSender.sendLine(String.format(Locale.US, "E %.1f %.1f", dragCursorX, dragCursorY));
            }
        } else if (prevMode == SESSION_SCROLL) {
            backend.injectTouchEvent(sessionDownTimeMs, now, action, scrollVirtualX, scrollVirtualY, 0.0f);
            if (verbose) {
                System.out.println(String.format(
                        Locale.US, "ES end action=%s moves=%d reanchors=%d travel=%.1f",
                        cancelAction ? "CANCEL" : "UP", sessionMoveCount, sessionReanchorCount, scrollTotalTravelPx));
            }
            if (notifyClient) {
                lineSender.sendLine("SE");
            }
        }
    }
}
