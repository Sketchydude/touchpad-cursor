package com.touchpadcursor;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.List;

/**
 * Performs real-time simultaneous scrolling while two fingers are actively moving on the touchpad,
 * by dispatching AccessibilityNodeInfo scroll actions to the deepest scrollable container directly
 * under the cursor.
 *
 * Because AccessibilityNodeInfo.performAction does not use MotionEventInjector, it NEVER cancels
 * the user's active two-finger touch stream! No text or private content is ever read or stored.
 */
public final class LiveScrollHelper {

    private static final int MAX_DEPTH = 40;
    private static volatile boolean performActionErrLogged = false;

    private final Rect tmpRect = new Rect();

    /**
     * Attempts to scroll the scrollable container under (cursorScreenX, cursorScreenY).
     *
     * Direction convention (matching natural finger drag):
     * - deltaY < 0 (fingers moved UP): scroll content DOWN / FORWARD to reveal lower items
     * - deltaY > 0 (fingers moved DOWN): scroll content UP / BACKWARD to reveal upper items
     * - deltaX < 0 (fingers moved LEFT): scroll content RIGHT / FORWARD
     * - deltaX > 0 (fingers moved RIGHT): scroll content LEFT / BACKWARD
     *
     * @return true if an underlying scrollable node accepted and performed the scroll action.
     */
    public boolean performLiveScroll(
            AccessibilityService service,
            float cursorScreenX,
            float cursorScreenY,
            float deltaX,
            float deltaY) {
        if (service == null) {
            return false;
        }
        int cx = Math.round(cursorScreenX);
        int cy = Math.round(cursorScreenY);

        int primaryAction;
        int fallbackAction;
        if (Math.abs(deltaY) >= Math.abs(deltaX)) {
            if (deltaY < 0f) {
                primaryAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN.getId();
                fallbackAction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
            } else {
                primaryAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP.getId();
                fallbackAction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
            }
        } else {
            if (deltaX < 0f) {
                primaryAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.getId();
                fallbackAction = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
            } else {
                primaryAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.getId();
                fallbackAction = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
            }
        }

        try {
            List<AccessibilityWindowInfo> windows = service.getWindows();
            if (windows == null || windows.isEmpty()) {
                return false;
            }

            // Pick the highest-layer non-overlay application/system window containing the cursor
            AccessibilityWindowInfo targetWindow = null;
            int bestLayer = Integer.MIN_VALUE;
            for (int i = 0; i < windows.size(); i++) {
                AccessibilityWindowInfo w = windows.get(i);
                if (w == null) {
                    continue;
                }
                int type = w.getType();
                if (type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
                        || type == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                    continue;
                }
                w.getBoundsInScreen(tmpRect);
                if (tmpRect.contains(cx, cy) && w.getLayer() >= bestLayer) {
                    bestLayer = w.getLayer();
                    targetWindow = w;
                }
            }

            if (targetWindow == null) {
                return false;
            }

            AccessibilityNodeInfo root = targetWindow.getRoot();
            if (root == null) {
                return false;
            }

            AccessibilityNodeInfo scrollable = findDeepestScrollable(
                    root, cx, cy, primaryAction, fallbackAction, 0);
            if (scrollable == null) {
                return false;
            }

            if (scrollable.performAction(primaryAction)) {
                performActionErrLogged = false;
                return true;
            }
            boolean ok = scrollable.performAction(fallbackAction);
            performActionErrLogged = false;
            return ok;
        } catch (Throwable t) {
            if (!performActionErrLogged) {
                performActionErrLogged = true;
                Diag.log("LiveScroll", "performAction failed", t);
            }
            return false;
        }
    }

    private AccessibilityNodeInfo findDeepestScrollable(
            AccessibilityNodeInfo node,
            int cx,
            int cy,
            int primaryAction,
            int fallbackAction,
            int depth) {
        if (node == null || depth > MAX_DEPTH || !node.isVisibleToUser()) {
            return null;
        }
        node.getBoundsInScreen(tmpRect);
        if (!tmpRect.contains(cx, cy)) {
            return null;
        }

        // Search children first (in reverse order so top-most child wins) to find the innermost scroller
        int childCount = node.getChildCount();
        for (int i = childCount - 1; i >= 0; i--) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) {
                continue;
            }
            AccessibilityNodeInfo deeper = findDeepestScrollable(
                    child, cx, cy, primaryAction, fallbackAction, depth + 1);
            if (deeper != null) {
                return deeper;
            }
        }

        if (node.isScrollable() && supportsAction(node, primaryAction, fallbackAction)) {
            return node;
        }
        return null;
    }

    private static boolean supportsAction(
            AccessibilityNodeInfo node, int primaryAction, int fallbackAction) {
        List<AccessibilityNodeInfo.AccessibilityAction> actions = node.getActionList();
        if (actions == null) {
            return false;
        }
        for (int i = 0; i < actions.size(); i++) {
            int id = actions.get(i).getId();
            if (id == primaryAction || id == fallbackAction) {
                return true;
            }
        }
        return false;
    }
}
