package com.touchpadcursor;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/**
 * Manages 4 disjoint TYPE_ACCESSIBILITY_OVERLAY panels (TOP, BOTTOM, LEFT, RIGHT)
 * framing a real physical hole around the injection point (cursor).
 *
 * v3.3.0 Same-DeviceId Split-Touch support:
 * - Sets FLAG_SPLIT_TOUCH on all 4 panels so Android's InputDispatcher routes our synthetic
 *   pointer (ID 15, same deviceId as the physical touchscreen) straight through the hole into
 *   the underlying app while keeping the user's real finger(s) uninterrupted on the panels!
 * - Tracks lastTouchDeviceId, lastTouchDownTimeMs, current hole center, and provides a clean
 *   snapshot of currently-down real pointers (automatically excluding a pointer in the middle
 *   of lifting during ACTION_POINTER_UP / ACTION_UP).
 */
public final class SplitTouchpadOverlay implements TouchpadOverlayView.PanelTouchSink {

    private static final int PANEL_COUNT = 4;
    private static final int MAX_MERGED_POINTERS = 10;

    private final Context context;
    private final WindowManager windowManager;
    private final GeometryState geometry;
    private final GestureEngine gestureEngine;

    private final TouchpadOverlayView[] panels = new TouchpadOverlayView[PANEL_COUNT];
    private final WindowManager.LayoutParams[] params = new WindowManager.LayoutParams[PANEL_COUNT];

    // Unified multi-panel pointer table (unique key = (panelIndex << 16) | (pointerId & 0xFFFF))
    private final int[] mergedKeys = new int[MAX_MERGED_POINTERS];
    private final float[] mergedXs = new float[MAX_MERGED_POINTERS];
    private final float[] mergedYs = new float[MAX_MERGED_POINTERS];
    private int mergedCount = 0;
    private int liftingSlotIndex = -1;

    private int lastTouchDeviceId = -1;
    private long lastTouchDownTimeMs = 0L;

    private boolean attached = false;
    private boolean pausedOrHidden = false;
    private boolean emergencyUntouchable = false;
    private boolean panelLayoutErrLogged = false;

    private GeometryState.SplitLayout currentLayout;
    private long lastHoleUpdateUptimeMs = 0L;

    public SplitTouchpadOverlay(
            Context context,
            WindowManager windowManager,
            GeometryState geometry,
            GestureEngine gestureEngine) {
        this.context = context;
        this.windowManager = windowManager;
        this.geometry = geometry;
        this.gestureEngine = gestureEngine;
    }

    public boolean attach(float initialHoleX, float initialHoleY) {
        if (attached) {
            return true;
        }
        mergedCount = 0;
        liftingSlotIndex = -1;
        GeometryState.SplitLayout layout = geometry.computeSplitLayout(initialHoleX, initialHoleY);
        currentLayout = layout;
        GeometryState.PanelRect[] rects = toRectArray(layout);

        try {
            for (int i = 0; i < PANEL_COUNT; i++) {
                TouchpadOverlayView v = new TouchpadOverlayView(context, i);
                v.setTouchSink(this);
                WindowManager.LayoutParams lp = createPanelParams(rects[i]);
                if (pausedOrHidden || rects[i].isEmpty()) {
                    v.setVisibility(View.GONE);
                } else {
                    v.setVisibility(View.VISIBLE);
                }
                windowManager.addView(v, lp);
                panels[i] = v;
                params[i] = lp;
            }
            attached = true;
            lastHoleUpdateUptimeMs = SystemClock.uptimeMillis();
            return true;
        } catch (Throwable t) {
            String msg = Diag.isVerbose()
                    ? "attach failed holeX=" + initialHoleX + " holeY=" + initialHoleY
                    : "attach failed";
            Diag.log("SplitOverlay", msg, t);
            detach();
            return false;
        }
    }

    public void detach() {
        mergedCount = 0;
        liftingSlotIndex = -1;
        for (int i = 0; i < PANEL_COUNT; i++) {
            if (panels[i] != null) {
                try {
                    windowManager.removeViewImmediate(panels[i]);
                } catch (Throwable ignored) {
                    // Safe during teardown: panel view or window token may already be detached.
                }
                panels[i] = null;
            }
            params[i] = null;
        }
        attached = false;
        emergencyUntouchable = false;
        currentLayout = null;
    }

    public boolean isAttached() {
        return attached;
    }

    public int getLastTouchDeviceId() {
        return lastTouchDeviceId;
    }

    public long getLastTouchDownTimeMs() {
        return lastTouchDownTimeMs;
    }

    public float getCurrentHoleCenterX() {
        return currentLayout != null ? currentLayout.targetX : geometry.getCursorScreenX();
    }

    public float getCurrentHoleCenterY() {
        return currentLayout != null ? currentLayout.targetY : geometry.getCursorScreenY();
    }

    /**
     * Copies all currently-touching real pointers (deduplicated by raw Android pointerId,
     * excluding any pointer currently lifting) into outIds/outXs/outYs.
     */
    public int snapshotActiveRealPointers(int[] outIds, float[] outXs, float[] outYs) {
        int maxOut = Math.min(outIds.length, Math.min(outXs.length, outYs.length));
        int count = 0;
        for (int i = 0; i < mergedCount && count < maxOut; i++) {
            if (i == liftingSlotIndex) {
                continue;
            }
            int rawId = mergedKeys[i] & 0xFFFF;
            if (rawId == MouseBridgeDaemon.SYNTHETIC_POINTER_ID) {
                continue;
            }
            boolean duplicate = false;
            for (int j = 0; j < count; j++) {
                if (outIds[j] == rawId) {
                    outXs[j] = mergedXs[i];
                    outYs[j] = mergedYs[i];
                    duplicate = true;
                    break;
                }
            }
            if (!duplicate) {
                outIds[count] = rawId;
                outXs[count] = mergedXs[i];
                outYs[count] = mergedYs[i];
                count++;
            }
        }
        return count;
    }

    public void positionHoleAt(float screenX, float screenY) {
        if (!attached) {
            return;
        }
        GeometryState.SplitLayout next = geometry.computeSplitLayout(screenX, screenY);
        boolean changed = hasLayoutChanged(currentLayout, next);
        currentLayout = next;
        if (changed) {
            applyCurrentLayout();
            lastHoleUpdateUptimeMs = SystemClock.uptimeMillis();
        }
    }

    public void refreshGeometry(float holeX, float holeY) {
        if (!attached) {
            return;
        }
        currentLayout = geometry.computeSplitLayout(holeX, holeY);
        applyCurrentLayout();
        lastHoleUpdateUptimeMs = SystemClock.uptimeMillis();
    }

    public boolean isPointClearInHole(float screenX, float screenY) {
        if (!attached || currentLayout == null) {
            return false;
        }
        return currentLayout.isClearForInjection(screenX, screenY, 3);
    }

    public long getRemainingSettleMs(long settleWindowMs) {
        long elapsed = SystemClock.uptimeMillis() - lastHoleUpdateUptimeMs;
        if (elapsed < 0L) {
            return settleWindowMs;
        }
        return Math.max(0L, settleWindowMs - elapsed);
    }

    public void setPausedOrHidden(boolean hidden) {
        if (this.pausedOrHidden == hidden) {
            return;
        }
        this.pausedOrHidden = hidden;
        if (hidden) {
            mergedCount = 0;
            liftingSlotIndex = -1;
        }
        if (attached) {
            applyCurrentLayout();
            if (!hidden) {
                lastHoleUpdateUptimeMs = SystemClock.uptimeMillis();
            }
        }
    }

    public void setEmergencyUntouchable(boolean untouchable) {
        if (this.emergencyUntouchable == untouchable) {
            return;
        }
        this.emergencyUntouchable = untouchable;
        if (attached) {
            applyCurrentLayout();
        }
    }

    // ---- Multi-panel touch merger (allows FLAG_SPLIT_TOUCH without breaking 2/3-finger gestures) ----

    @Override
    public void onPanelTouchEvent(
            int panelIndex,
            int deviceId,
            long downTimeMs,
            int actionMasked,
            int actionIndex,
            long eventTimeMs,
            int[] pointerIds,
            float[] screenXs,
            float[] screenYs,
            int pointerCount) {

        if (gestureEngine == null) {
            return;
        }

        if (deviceId > 0) {
            lastTouchDeviceId = deviceId;
        }
        if (actionMasked == GestureEngine.ACTION_DOWN && mergedCount == 0 && downTimeMs > 0L) {
            lastTouchDownTimeMs = downTimeMs;
        }

        if (actionMasked == GestureEngine.ACTION_CANCEL) {
            removeAllPointersForPanel(panelIndex);
            liftingSlotIndex = -1;
            if (mergedCount == 0) {
                gestureEngine.onTouchEvent(
                        GestureEngine.ACTION_CANCEL, 0, eventTimeMs, mergedKeys, mergedXs, mergedYs, 0);
            }
            return;
        }

        if (actionMasked == GestureEngine.ACTION_DOWN || actionMasked == GestureEngine.ACTION_POINTER_DOWN) {
            int pIdx = Math.max(0, Math.min(actionIndex, pointerCount - 1));
            int key = makeKey(panelIndex, pointerIds[pIdx]);
            boolean wasEmpty = (mergedCount == 0);
            int slot = upsertPointer(key, screenXs[pIdx], screenYs[pIdx]);
            for (int i = 0; i < pointerCount; i++) {
                if (i != pIdx) {
                    upsertPointer(makeKey(panelIndex, pointerIds[i]), screenXs[i], screenYs[i]);
                }
            }
            if (slot >= 0) {
                int syntheticAction = wasEmpty
                        ? GestureEngine.ACTION_DOWN
                        : GestureEngine.ACTION_POINTER_DOWN;
                gestureEngine.onTouchEvent(
                        syntheticAction, slot, eventTimeMs, mergedKeys, mergedXs, mergedYs, mergedCount);
            }
            return;
        }

        if (actionMasked == GestureEngine.ACTION_MOVE) {
            for (int i = 0; i < pointerCount; i++) {
                upsertPointer(makeKey(panelIndex, pointerIds[i]), screenXs[i], screenYs[i]);
            }
            if (mergedCount > 0) {
                gestureEngine.onTouchEvent(
                        GestureEngine.ACTION_MOVE, 0, eventTimeMs, mergedKeys, mergedXs, mergedYs, mergedCount);
            }
            return;
        }

        if (actionMasked == GestureEngine.ACTION_POINTER_UP || actionMasked == GestureEngine.ACTION_UP) {
            int pIdx = Math.max(0, Math.min(actionIndex, pointerCount - 1));
            int upKey = makeKey(panelIndex, pointerIds[pIdx]);
            for (int i = 0; i < pointerCount; i++) {
                upsertPointer(makeKey(panelIndex, pointerIds[i]), screenXs[i], screenYs[i]);
            }
            int slot = findKey(upKey);
            if (slot < 0) {
                return;
            }
            int syntheticAction = (mergedCount <= 1)
                    ? GestureEngine.ACTION_UP
                    : GestureEngine.ACTION_POINTER_UP;
            liftingSlotIndex = slot;
            try {
                gestureEngine.onTouchEvent(
                        syntheticAction, slot, eventTimeMs, mergedKeys, mergedXs, mergedYs, mergedCount);
            } finally {
                liftingSlotIndex = -1;
            }
            removeSlot(slot);
            if (actionMasked == GestureEngine.ACTION_UP) {
                removeAllPointersForPanel(panelIndex);
            }
        }
    }

    private int makeKey(int panelIndex, int pointerId) {
        return (panelIndex << 16) | (pointerId & 0xFFFF);
    }

    private int findKey(int key) {
        for (int i = 0; i < mergedCount; i++) {
            if (mergedKeys[i] == key) {
                return i;
            }
        }
        return -1;
    }

    private int upsertPointer(int key, float x, float y) {
        int idx = findKey(key);
        if (idx >= 0) {
            mergedXs[idx] = x;
            mergedYs[idx] = y;
            return idx;
        }
        if (mergedCount >= MAX_MERGED_POINTERS) {
            return -1;
        }
        int slot = mergedCount++;
        mergedKeys[slot] = key;
        mergedXs[slot] = x;
        mergedYs[slot] = y;
        return slot;
    }

    private void removeSlot(int slot) {
        if (slot < 0 || slot >= mergedCount) {
            return;
        }
        for (int i = slot; i < mergedCount - 1; i++) {
            mergedKeys[i] = mergedKeys[i + 1];
            mergedXs[i] = mergedXs[i + 1];
            mergedYs[i] = mergedYs[i + 1];
        }
        mergedCount--;
    }

    private void removeAllPointersForPanel(int panelIndex) {
        int prefix = panelIndex << 16;
        for (int i = mergedCount - 1; i >= 0; i--) {
            if ((mergedKeys[i] & 0xFFFF0000) == prefix) {
                removeSlot(i);
            }
        }
    }

    // ---- Layout management ----

    private void applyCurrentLayout() {
        if (!attached || currentLayout == null) {
            return;
        }
        GeometryState.PanelRect[] rects = toRectArray(currentLayout);
        int baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
                boolean anyFailed = false;

        for (int i = 0; i < PANEL_COUNT; i++) {
            TouchpadOverlayView v = panels[i];
            WindowManager.LayoutParams lp = params[i];
            if (v == null || lp == null) {
                continue;
            }
            GeometryState.PanelRect r = rects[i];
            boolean hidePanel = pausedOrHidden || r.isEmpty();

            if (hidePanel) {
                lp.flags = baseFlags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                lp.x = 0;
                lp.y = 0;
                lp.width = 0;
                lp.height = 0;
                if (v.getVisibility() != View.GONE) {
                    v.setVisibility(View.GONE);
                }
            } else {
                lp.flags = emergencyUntouchable
                        ? (baseFlags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                        : baseFlags;
                lp.x = r.x;
                lp.y = r.y;
                lp.width = r.width;
                lp.height = r.height;
                if (v.getVisibility() != View.VISIBLE) {
                    v.setVisibility(View.VISIBLE);
                }
            }
            try {
                windowManager.updateViewLayout(v, lp);
            } catch (Throwable t) {
                anyFailed = true;
                if (!panelLayoutErrLogged) {
                    panelLayoutErrLogged = true;
                    String msg = Diag.isVerbose()
                            ? "panel " + i + " updateViewLayout failed x=" + lp.x + " y=" + lp.y
                                    + " w=" + lp.width + " h=" + lp.height
                            : "panel " + i + " updateViewLayout failed";
                    Diag.log("SplitOverlay", msg, t);
                }
            }
        }
        if (!anyFailed) {
            panelLayoutErrLogged = false;
        }
    }

    private WindowManager.LayoutParams createPanelParams(GeometryState.PanelRect rect) {
        int baseFlags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_SPLIT_TOUCH
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS;
        boolean empty = pausedOrHidden || rect.isEmpty();
        int flags = (empty || emergencyUntouchable)
                ? (baseFlags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
                : baseFlags;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                empty ? 0 : rect.width,
                empty ? 0 : rect.height,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                flags,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = empty ? 0 : rect.x;
        lp.y = empty ? 0 : rect.y;
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        return lp;
    }

    private static GeometryState.PanelRect[] toRectArray(GeometryState.SplitLayout l) {
        return new GeometryState.PanelRect[]{l.top, l.bottom, l.left, l.right};
    }

    private static boolean hasLayoutChanged(GeometryState.SplitLayout a, GeometryState.SplitLayout b) {
        if (a == null || b == null) {
            return true;
        }
        return !rectEquals(a.top, b.top)
                || !rectEquals(a.bottom, b.bottom)
                || !rectEquals(a.left, b.left)
                || !rectEquals(a.right, b.right);
    }

    private static boolean rectEquals(GeometryState.PanelRect a, GeometryState.PanelRect b) {
        return a.x == b.x && a.y == b.y && a.width == b.width && a.height == b.height;
    }
}
