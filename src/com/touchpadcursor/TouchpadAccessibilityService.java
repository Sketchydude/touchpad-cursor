package com.touchpadcursor;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

import java.util.List;

/**
 * Core AccessibilityService for Touchpad Cursor (Protocol V5):
 * - SplitTouchpadOverlay (4 public TYPE_ACCESSIBILITY_OVERLAY panels around a real physical hole)
 * - MouseBridgeClient connecting to local MouseBridgeDaemon (127.0.0.1:41973) with mutual
 *   HMAC-SHA256 auth for simultaneous live dragging and continuous pixel-exact scrolling
 * - Seamless fallback to AccessibilityService dispatchGesture when daemon is not running
 * - Keyboard pause via getWindows() (TYPE_INPUT_METHOD)
 * - Landscape auto-activation with 220 ms orientation re-evaluation and manual override precedence
 */
public final class TouchpadAccessibilityService extends AccessibilityService
        implements SharedPreferences.OnSharedPreferenceChangeListener,
        GestureEngine.Listener,
        GestureInjector.Host,
        MouseBridgeClient.BridgeCallback {

    private static final long ORIENTATION_REEVAL_DELAY_MS = 220L;

    public interface StatusListener {
        void onServiceStateChanged();
    }

    private static volatile TouchpadAccessibilityService instance;
    private static volatile StatusListener statusListener;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final GeometryState geometry = new GeometryState();
    private final LiveScrollHelper liveScrollHelper = new LiveScrollHelper();

    private TouchpadPrefs prefs;
    private WindowManager windowManager;
    private DisplayManager displayManager;
    private TouchpadNotificationHelper notificationHelper;
    private MouseBridgeClient bridgeClient;
    private GestureEngine gestureEngine;
    private GestureInjector gestureInjector;
    private SplitTouchpadOverlay splitOverlay;

    private CursorOverlayView cursorView;
    private WindowManager.LayoutParams cursorParams;
    private boolean overlaysAttached = false;

    private final TouchpadSessionState sessionState = new TouchpadSessionState();
    private final LandscapeAutoController landscapeController = new LandscapeAutoController();
    private boolean updatingPrefsInternally = false;

    private final class OrientationReevalRunnable implements Runnable {
        @Override
        public void run() {
            handleOrientationAndGeometryReeval();
        }
    }

    private final class TouchpadDisplayListener implements DisplayManager.DisplayListener {
        @Override
        public void onDisplayAdded(int displayId) {
        }

        @Override
        public void onDisplayRemoved(int displayId) {
        }

        @Override
        public void onDisplayChanged(int displayId) {
            if (!sessionState.isServiceConnected()) {
                return;
            }
            refreshDisplayMetricsAndLayouts();
            scheduleOrientationReeval();
        }
    }

    private final Runnable orientationReevalRunnable = new OrientationReevalRunnable();
    private final DisplayManager.DisplayListener displayListener = new TouchpadDisplayListener();

    public static TouchpadAccessibilityService getInstance() {
        return instance;
    }

    public static boolean isServiceRunning() {
        TouchpadAccessibilityService s = instance;
        return s != null && s.sessionState.isServiceConnected();
    }

    public static boolean isTouchpadCurrentlyActive() {
        TouchpadAccessibilityService s = instance;
        return s != null && s.sessionState.isTouchpadCurrentlyActive();
    }

    public static TouchpadSessionState.TileState getQuickSettingsTileState() {
        TouchpadAccessibilityService s = instance;
        if (s == null) {
            return TouchpadSessionState.TileState.SETUP;
        }
        return s.sessionState.getTileState();
    }

    public static void toggleFromQuickSettings() {
        final TouchpadAccessibilityService s = instance;
        if (s == null || !s.sessionState.isServiceConnected()) {
            return;
        }
        s.mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (!s.sessionState.isServiceConnected()) {
                    return;
                }
                boolean nextEnable = s.sessionState.computeNextStateForQuickSettingsToggle();
                s.landscapeController.onManualToggle(nextEnable);
                s.setTouchpadActiveInternal(nextEnable, true);
            }
        });
    }

    public static InjectionMode getCurrentInjectionMode() {
        TouchpadAccessibilityService s = instance;
        if (s != null && s.gestureInjector != null) {
            return s.gestureInjector.getMode();
        }
        return null;
    }

    public static MouseBridgeClient.Status getBridgeStatus() {
        TouchpadAccessibilityService s = instance;
        if (s != null && s.bridgeClient != null) {
            return s.bridgeClient.getStatus();
        }
        return MouseBridgeClient.Status.DISCONNECTED;
    }

    public static void requestBridgeReconnect() {
        TouchpadAccessibilityService s = instance;
        if (s != null && s.bridgeClient != null) {
            s.bridgeClient.startOrReconnect();
        }
    }

    public static String getDiagnosticSummary() {
        TouchpadAccessibilityService s = instance;
        int clicks = (s != null && s.bridgeClient != null) ? s.bridgeClient.getClickCount() : 0;
        int drags = (s != null && s.bridgeClient != null) ? s.bridgeClient.getDragCount() : 0;
        int scrolls = (s != null && s.bridgeClient != null) ? s.bridgeClient.getScrollCount() : 0;
        String detail = (s != null && s.bridgeClient != null) ? s.bridgeClient.getStatusDetail() : "";
        MouseBridgeClient.Status st = getBridgeStatus();
        String detailSuffix = (detail != null && !detail.isEmpty()) ? (" (" + detail + ")") : "";
        return "API " + Build.VERSION.SDK_INT
                + " • Proto V5 (Evdev+Auth) • Bridge: " + st.name() + detailSuffix
                + " • C=" + clicks + " D=" + drags + " S=" + scrolls;
    }

    /** Returns a self-contained, privacy-safe diagnostic report (summary + local ring buffer). */
    public static String getFullDiagnosticReport() {
        String summary = getDiagnosticSummary();
        String trail = Diag.dump();
        if (trail.isEmpty()) {
            return summary;
        }
        return summary + "\n---\n" + trail;
    }

    public static void setStatusListener(StatusListener listener) {
        statusListener = listener;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;

        prefs = new TouchpadPrefs(this);
        sessionState.onServiceConnected(prefs.isEnabled(), prefs.isPauseOnKeyboard());
        Diag.log("Service", "connected (enabled=" + sessionState.isTouchpadEnabled() + ")");
        windowManager = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        notificationHelper = new TouchpadNotificationHelper(this);

        GestureEngine.TimerScheduler scheduler = new GestureEngine.TimerScheduler() {
            @Override
            public void schedule(Runnable runnable, long delayMs) {
                mainHandler.postDelayed(runnable, delayMs);
            }

            @Override
            public void cancel(Runnable runnable) {
                mainHandler.removeCallbacks(runnable);
            }
        };

        bridgeClient = new MouseBridgeClient(this, new MouseBridgeClient.TokenProvider() {
            @Override
            public String getAuthToken() {
                return prefs != null ? prefs.getBridgeAuthToken() : "";
            }
        });
        gestureEngine = new GestureEngine(geometry, scheduler, this);
        gestureInjector = new GestureInjector(this, geometry, gestureEngine, bridgeClient);
        splitOverlay = new SplitTouchpadOverlay(this, windowManager, geometry, gestureEngine);

        applyPreferencesToComponents();
        refreshDisplayMetricsOnly();
        landscapeController.initialize(toControllerOrientation(computeCurrentOrientation()));

        prefs.raw().registerOnSharedPreferenceChangeListener(this);
        if (displayManager != null) {
            displayManager.registerDisplayListener(displayListener, mainHandler);
        }

        // Probe local MouseBridgeDaemon automatically on startup
        bridgeClient.startOrReconnect();

        if (sessionState.isTouchpadEnabled()) {
            attachOverlaysIfNeeded();
            checkKeyboardVisibility();
            updateOverlayVisibilityAndFlags();
            updateNotification();
        } else {
            notificationHelper.cancel();
        }

        notifyStatusListener();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!sessionState.isTouchpadCurrentlyActive()) {
            return;
        }
        if (sessionState.isPauseOnKeyboardPref()) {
            checkKeyboardVisibility();
        }
    }

    @Override
    public void onInterrupt() {
        Diag.log("Service", "onInterrupt");
        if (gestureEngine != null) {
            gestureEngine.reset();
        }
        if (gestureInjector != null) {
            gestureInjector.restoreEmergencyUntouchable();
        }
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (!sessionState.isServiceConnected()) {
            return;
        }
        scheduleOrientationReeval();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        cleanup();
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        cleanup();
        super.onDestroy();
    }

    private void cleanup() {
        boolean wasConnected = sessionState.isServiceConnected();
        sessionState.onServiceDisconnected();
        if (wasConnected) {
            Diag.log("Service", "disconnected");
        }
        mainHandler.removeCallbacksAndMessages(null);
        if (prefs != null) {
            prefs.raw().unregisterOnSharedPreferenceChangeListener(this);
        }
        if (displayManager != null) {
            try {
                displayManager.unregisterDisplayListener(displayListener);
            } catch (Throwable ignored) {
                // Cleanup path: listener may already be unregistered during teardown.
            }
        }
        if (gestureEngine != null) {
            gestureEngine.reset();
        }
        if (gestureInjector != null) {
            gestureInjector.shutdown();
        }
        if (bridgeClient != null) {
            bridgeClient.shutdown();
        }
        detachOverlays();
        if (notificationHelper != null) {
            notificationHelper.cancel();
        }
        if (instance == this) {
            instance = null;
        }
        notifyStatusListener();
    }

    // ---- MouseBridgeClient.BridgeCallback ----

    @Override
    public void onBridgeStatusChanged(MouseBridgeClient.Status status, String detail) {
        if (!sessionState.isServiceConnected()) {
            return;
        }
        boolean evdevConnected = (status == MouseBridgeClient.Status.CONNECTED);
        sessionState.onEvdevConnectedChanged(evdevConnected);
        if (!evdevConnected && gestureEngine != null && gestureEngine.isRemoteSessionActive()) {
            gestureEngine.reset();
        }
        if (gestureInjector != null) {
            gestureInjector.updateBridgeStatus(status);
        }
        if (prefs != null) {
            prefs.setCachedInjectionMode(sessionState.getInjectionMode());
        }
        updateNotification();
        notifyStatusListener();
    }

    @Override
    public void onRemoteCursorMoved(float x, float y) {
        if (sessionState.isServiceConnected() && gestureEngine != null) {
            gestureEngine.onRemoteCursorMoved(x, y);
        }
    }

    @Override
    public void onRemoteDragEnded(float x, float y) {
        if (sessionState.isServiceConnected() && gestureEngine != null) {
            gestureEngine.onRemoteDragEnded(x, y);
        }
    }

    @Override
    public void onRemoteScrollEnded() {
        if (sessionState.isServiceConnected() && gestureEngine != null) {
            gestureEngine.onRemoteScrollEnded();
        }
    }

    // ---- SharedPreferences real-time listener ----

    @Override
    public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
        if (!sessionState.isServiceConnected() || updatingPrefsInternally || key == null) {
            return;
        }

        if (TouchpadPrefs.KEY_ENABLED.equals(key)) {
            applyManualTouchpadToggle(prefs.isEnabled());
            return;
        }

        applyPreferencesToComponents();

        if (TouchpadPrefs.KEY_MARGIN_DP.equals(key)) {
            refreshDisplayMetricsAndLayouts();
        } else if (TouchpadPrefs.KEY_AUTO_LANDSCAPE.equals(key)) {
            landscapeController.onAutoLandscapePrefChanged(prefs.isAutoLandscape());
        } else if (TouchpadPrefs.KEY_PAUSE_ON_KEYBOARD.equals(key)) {
            boolean enabled = prefs.isPauseOnKeyboard();
            if (sessionState.onPauseOnKeyboardPrefChanged(enabled)) {
                updateOverlayVisibilityAndFlags();
                updateNotification();
            } else if (enabled && sessionState.isTouchpadCurrentlyActive()) {
                checkKeyboardVisibility();
            }
        }
    }

    private void applyPreferencesToComponents() {
        if (prefs == null) {
            return;
        }
        if (gestureEngine != null) {
            gestureEngine.setSensitivity(prefs.getSensitivity());
            gestureEngine.setScrollSpeed(prefs.getScrollSpeed());
            gestureEngine.setInvertScroll(prefs.isInvertScroll());
            gestureEngine.setA11yLiveHybridScroll(
                    TouchpadPrefs.SCROLL_MODE_LIVE_HYBRID.equals(prefs.getScrollMode()));
            gestureEngine.setDoubleTapHoldDrag(
                    TouchpadPrefs.DRAG_MODE_DOUBLE_TAP_HOLD.equals(prefs.getDragMode()));
            gestureEngine.setDoubleTapClickDelayMs(prefs.getDoubleTapClickDelayMs());
            gestureEngine.setRightClickLongPress(
                    TouchpadPrefs.RIGHT_CLICK_LONG_PRESS.equals(prefs.getRightClickMode()));
        }
        geometry.updateMarginDp(prefs.getMarginDp());
        if (cursorView != null) {
            cursorView.setShowBorder(prefs.isShowBorder());
            cursorView.setShowClickRing(prefs.isShowClickRing());
            cursorView.setPadBounds(
                    geometry.getPadX(),
                    geometry.getPadY(),
                    geometry.getPadWidth(),
                    geometry.getPadHeight());
        }
    }

    // ---- Manual & automatic enable / pause / exit ----

    private void applyManualTouchpadToggle(boolean enable) {
        landscapeController.onManualToggle(enable);
        setTouchpadActiveInternal(enable, false);
    }

    private void setTouchpadActiveInternal(boolean enable, boolean syncPref) {
        sessionState.setTouchpadActive(enable);
        Diag.log("Service", "touchpad=" + enable);

        if (syncPref && prefs != null && prefs.isEnabled() != enable) {
            updatingPrefsInternally = true;
            try {
                prefs.setEnabled(enable);
            } finally {
                updatingPrefsInternally = false;
            }
        }

        if (enable) {
            if (bridgeClient != null && !bridgeClient.isBridgeConnected()) {
                bridgeClient.startOrReconnect();
            }
            attachOverlaysIfNeeded();
            refreshDisplayMetricsAndLayouts();
            if (sessionState.isPauseOnKeyboardPref()) {
                checkKeyboardVisibility();
            }
            updateOverlayVisibilityAndFlags();
            updateNotification();
        } else {
            if (gestureEngine != null) {
                gestureEngine.reset();
            }
            if (gestureInjector != null) {
                gestureInjector.shutdown();
            }
            detachOverlays();
            if (notificationHelper != null) {
                notificationHelper.cancel();
            }
        }
        notifyStatusListener();
    }

    public void onNotificationTogglePause() {
        if (!sessionState.isServiceConnected()) {
            return;
        }
        if (sessionState.togglePauseFromNotification()) {
            landscapeController.onManualToggle(true);
            setTouchpadActiveInternal(true, true);
            return;
        }
        if (sessionState.isPausedByUser()) {
            gestureEngine.reset();
            gestureInjector.restoreEmergencyUntouchable();
        } else if (sessionState.isPauseOnKeyboardPref()) {
            checkKeyboardVisibility();
        }
        updateOverlayVisibilityAndFlags();
        updateNotification();
        notifyStatusListener();
    }

    public void onNotificationOpenSettings() {
        Intent intent = new Intent(this, SettingsActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
    }

    public void onNotificationExit() {
        if (!sessionState.isServiceConnected()) {
            return;
        }
        landscapeController.onManualToggle(false);
        setTouchpadActiveInternal(false, true);
    }

    // ---- Orientation & Display Geometry ----

    private void scheduleOrientationReeval() {
        mainHandler.removeCallbacks(orientationReevalRunnable);
        mainHandler.postDelayed(orientationReevalRunnable, ORIENTATION_REEVAL_DELAY_MS);
    }

    private void handleOrientationAndGeometryReeval() {
        if (!sessionState.isServiceConnected()) {
            return;
        }
        refreshDisplayMetricsAndLayouts();

        int currentOrientation = toControllerOrientation(computeCurrentOrientation());
        boolean autoLandscape = prefs != null && prefs.isAutoLandscape();
        LandscapeAutoController.Decision decision = landscapeController.onOrientationEvaluated(
                currentOrientation, autoLandscape, sessionState.isTouchpadEnabled());
        if (decision == LandscapeAutoController.Decision.ENABLE) {
            setTouchpadActiveInternal(true, true);
        } else if (decision == LandscapeAutoController.Decision.DISABLE) {
            setTouchpadActiveInternal(false, true);
        }
    }

    private static int toControllerOrientation(int androidOrientation) {
        if (androidOrientation == Configuration.ORIENTATION_LANDSCAPE) {
            return LandscapeAutoController.ORIENTATION_LANDSCAPE;
        }
        return LandscapeAutoController.ORIENTATION_PORTRAIT;
    }

    private int computeCurrentOrientation() {
        int cfgOrient = getResources().getConfiguration().orientation;
        if (cfgOrient == Configuration.ORIENTATION_LANDSCAPE
                || cfgOrient == Configuration.ORIENTATION_PORTRAIT) {
            return cfgOrient;
        }
        return geometry.getScreenWidth() > geometry.getScreenHeight()
                ? Configuration.ORIENTATION_LANDSCAPE
                : Configuration.ORIENTATION_PORTRAIT;
    }

    @SuppressWarnings("deprecation")
    private void refreshDisplayMetricsOnly() {
        if (windowManager == null) {
            return;
        }
        DisplayMetrics realMetrics = new DisplayMetrics();
        windowManager.getDefaultDisplay().getRealMetrics(realMetrics);
        int marginDp = prefs != null ? prefs.getMarginDp() : TouchpadPrefs.DEFAULT_MARGIN_DP;
        geometry.updateMetrics(
                realMetrics.widthPixels, realMetrics.heightPixels, realMetrics.density, marginDp);
    }

    private void refreshDisplayMetricsAndLayouts() {
        refreshDisplayMetricsOnly();
        if (!overlaysAttached || windowManager == null) {
            return;
        }
        if (cursorView != null && cursorParams != null) {
            cursorView.updateDensity(geometry.getDensity());
            cursorView.setPadBounds(
                    geometry.getPadX(),
                    geometry.getPadY(),
                    geometry.getPadWidth(),
                    geometry.getPadHeight());
            cursorParams.x = 0;
            cursorParams.y = 0;
            cursorParams.width = geometry.getScreenWidth();
            cursorParams.height = geometry.getScreenHeight();
            try {
                windowManager.updateViewLayout(cursorView, cursorParams);
            } catch (Throwable t) {
                Diag.error("Service", "cursor updateViewLayout failed", t);
            }
            cursorView.setCursorPosition(geometry.getCursorScreenX(), geometry.getCursorScreenY());
        }
        if (splitOverlay != null && gestureEngine.getActivePointerCount() == 0) {
            splitOverlay.refreshGeometry(geometry.getCursorScreenX(), geometry.getCursorScreenY());
        }
    }

    // ---- Overlay Window Lifecycle ----

    private void attachOverlaysIfNeeded() {
        if (overlaysAttached || windowManager == null || splitOverlay == null) {
            return;
        }
        refreshDisplayMetricsOnly();

        boolean splitOk = splitOverlay.attach(
                geometry.getCursorScreenX(), geometry.getCursorScreenY());
        if (!splitOk) {
            return;
        }

        cursorView = new CursorOverlayView(this);
        cursorView.updateDensity(geometry.getDensity());
        cursorView.setShowBorder(prefs.isShowBorder());
        cursorView.setShowClickRing(prefs.isShowClickRing());
        cursorView.setPadBounds(
                geometry.getPadX(),
                geometry.getPadY(),
                geometry.getPadWidth(),
                geometry.getPadHeight());
        cursorView.setCursorPosition(geometry.getCursorScreenX(), geometry.getCursorScreenY());

        cursorParams = new WindowManager.LayoutParams(
                geometry.getScreenWidth(),
                geometry.getScreenHeight(),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        cursorParams.gravity = Gravity.TOP | Gravity.START;
        cursorParams.x = 0;
        cursorParams.y = 0;
        if (Build.VERSION.SDK_INT >= 28) {
            cursorParams.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }

        try {
            windowManager.addView(cursorView, cursorParams);
            overlaysAttached = true;
            gestureInjector.updateBridgeStatus(
                    bridgeClient != null ? bridgeClient.getStatus() : MouseBridgeClient.Status.DISCONNECTED);
        } catch (Throwable t) {
            Diag.error("Service", "cursor addView failed", t);
            detachOverlays();
        }
    }

    private void detachOverlays() {
        if (windowManager != null && cursorView != null) {
            try {
                windowManager.removeViewImmediate(cursorView);
            } catch (Throwable ignored) {
                // Cleanup path: view may already be detached by WindowManager during teardown.
            }
        }
        cursorView = null;
        cursorParams = null;
        if (splitOverlay != null) {
            splitOverlay.detach();
        }
        overlaysAttached = false;
    }

    private void updateOverlayVisibilityAndFlags() {
        if (!overlaysAttached || cursorView == null || splitOverlay == null) {
            return;
        }
        boolean hidden = sessionState.isOverlayHidden();
        cursorView.setVisibility(hidden ? View.GONE : View.VISIBLE);
        splitOverlay.setPausedOrHidden(hidden);
        if (!hidden && gestureEngine.getActivePointerCount() == 0) {
            splitOverlay.positionHoleAt(geometry.getCursorScreenX(), geometry.getCursorScreenY());
        }
    }

    // ---- Keyboard detection via getWindows() (TYPE_INPUT_METHOD only) ----
    // Privacy rationale (see SECURITY.md): Android API 26+ requires canRetrieveWindowContent="true"
    // alongside flagRetrieveInteractiveWindows for getWindows() to return interactive windows.
    // This method ONLY inspects window type (TYPE_INPUT_METHOD) and non-empty screen bounds.
    // DO NOT call getRoot() or read AccessibilityNodeInfo text/content/descriptions here.

    private void checkKeyboardVisibility() {
        if (!sessionState.isPauseOnKeyboardPref()) {
            return;
        }
        boolean imeVisible = false;
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                Rect bounds = new Rect();
                for (int i = 0; i < windows.size(); i++) {
                    AccessibilityWindowInfo w = windows.get(i);
                    if (w != null && w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                        w.getBoundsInScreen(bounds);
                        if (!bounds.isEmpty() && bounds.width() > 0 && bounds.height() > 0) {
                            imeVisible = true;
                            break;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Diag.error("Service", "getWindows failed during keyboard check", t);
        }

        if (sessionState.onKeyboardVisibilityObserved(imeVisible)) {
            if (sessionState.isPausedByKeyboard()) {
                gestureEngine.reset();
                gestureInjector.restoreEmergencyUntouchable();
            }
            updateOverlayVisibilityAndFlags();
            updateNotification();
            notifyStatusListener();
        }
    }

    private void updateNotification() {
        if (notificationHelper == null) {
            return;
        }
        TouchpadSessionState.NotificationState notifState = sessionState.getNotificationState();
        if (notifState == TouchpadSessionState.NotificationState.HIDDEN) {
            notificationHelper.cancel();
            return;
        }
        InjectionMode mode = gestureInjector != null ? gestureInjector.getMode() : InjectionMode.SPLIT_HOLE;
        notificationHelper.showOrUpdate(
                notifState == TouchpadSessionState.NotificationState.PAUSED_USER,
                notifState == TouchpadSessionState.NotificationState.PAUSED_KEYBOARD,
                mode);
    }

    private void notifyStatusListener() {
        TouchpadTileService.requestTileSync(this);
        StatusListener l = statusListener;
        if (l != null) {
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    StatusListener current = statusListener;
                    if (current != null) {
                        current.onServiceStateChanged();
                    }
                }
            });
        }
    }

    // ---- GestureEngine.Listener implementation ----

    @Override
    public void onCursorMoved(float screenX, float screenY) {
        if (cursorView != null) {
            cursorView.setCursorPosition(screenX, screenY);
        }
    }

    @Override
    public void onCursorGestureFinished(float screenX, float screenY) {
        if (splitOverlay != null && isPadReady()) {
            splitOverlay.positionHoleAt(screenX, screenY);
        }
    }

    @Override
    public void onLeftClick(float screenX, float screenY, boolean isDoubleClickSecondTap) {
        if (cursorView != null) {
            cursorView.triggerClickRing(screenX, screenY);
        }
        gestureInjector.injectLeftClick(screenX, screenY);
    }

    @Override
    public void onRightClick(float screenX, float screenY) {
        if (cursorView != null) {
            cursorView.setCursorPosition(screenX, screenY);
            cursorView.triggerClickRing(screenX, screenY);
        }
        gestureInjector.injectRightClick(screenX, screenY);
    }

    @Override
    public void onDragStateChanged(boolean dragging) {
        if (cursorView != null) {
            cursorView.setDragging(dragging);
        }
    }

    @Override
    public void onEvdevDragStart(float screenX, float screenY, float sensitivity) {
        gestureInjector.evdevDragStart(screenX, screenY, sensitivity);
    }

    @Override
    public void onEvdevScrollStart(
            float cursorX,
            float cursorY,
            float scrollSpeed,
            boolean invert,
            boolean horizontal,
            float initDx,
            float initDy) {
        gestureInjector.evdevScrollStart(
                cursorX, cursorY, scrollSpeed, invert, horizontal, initDx, initDy);
    }

    @Override
    public void onEvdevCancel() {
        gestureInjector.evdevCancel();
    }

    @Override
    public void onDragRequiresBridge() {
        Toast.makeText(this, R.string.toast_drag_needs_bridge, Toast.LENGTH_SHORT).show();
    }

    @Override
    public boolean onA11yLiveScrollStep(float cursorX, float cursorY, float deltaX, float deltaY) {
        return liveScrollHelper.performLiveScroll(this, cursorX, cursorY, deltaX, deltaY);
    }

    @Override
    public void onScrollVisualIndicator(
            boolean active, float cursorX, float cursorY, float accumDx, float accumDy) {
        if (cursorView != null) {
            cursorView.setScrollIndicator(active, accumDx, accumDy);
        }
    }

    @Override
    public void onGestureScroll(
            float startX, float startY, float endX, float endY, long durationMs) {
        gestureInjector.injectFallbackGestureScroll(startX, startY, endX, endY, durationMs);
    }

    @Override
    public void onThreeFingerDeactivate() {
        landscapeController.onManualToggle(false);
        setTouchpadActiveInternal(false, true);
        Toast.makeText(this, R.string.toast_touchpad_deactivated, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onSyntheticTouchIntercepted() {
        gestureInjector.onSyntheticTouchIntercepted();
    }

    @Override
    public void onSuppressedSyntheticEnded() {
        gestureInjector.replayInterceptedActionIfAny();
    }

    // ---- GestureInjector.Host implementation ----

    @Override
    public boolean dispatchGesture(
            GestureDescription gesture,
            AccessibilityService.GestureResultCallback callback) {
        return super.dispatchGesture(gesture, callback, null);
    }

    @Override
    public boolean isPadReady() {
        return splitOverlay != null
                && splitOverlay.isAttached()
                && sessionState.isPadReady(overlaysAttached);
    }

    @Override
    public int getActiveUserPointerCount() {
        return gestureEngine != null ? gestureEngine.getActivePointerCount() : 0;
    }

    @Override
    @SuppressWarnings("deprecation")
    public int getDisplayRotation() {
        if (windowManager == null) {
            return 0;
        }
        try {
            return windowManager.getDefaultDisplay().getRotation();
        } catch (Throwable t) {
            Diag.error("Service", "getDisplayRotation failed", t);
            return 0;
        }
    }

    @Override
    public void positionHoleAt(float screenX, float screenY) {
        if (splitOverlay != null) {
            splitOverlay.positionHoleAt(screenX, screenY);
        }
    }

    @Override
    public boolean isPointClearInHole(float screenX, float screenY) {
        return splitOverlay != null && splitOverlay.isPointClearInHole(screenX, screenY);
    }

    @Override
    public long getRemainingHoleSettleMs(long settleWindowMs) {
        return splitOverlay != null ? splitOverlay.getRemainingSettleMs(settleWindowMs) : settleWindowMs;
    }

    @Override
    public void setEmergencyUntouchable(boolean untouchable) {
        if (splitOverlay != null) {
            splitOverlay.setEmergencyUntouchable(untouchable);
        }
    }

    @Override
    public void onInjectionModeChanged(InjectionMode newMode) {
        if (prefs != null) {
            prefs.setCachedInjectionMode(newMode);
        }
        updateNotification();
        notifyStatusListener();
    }
}
