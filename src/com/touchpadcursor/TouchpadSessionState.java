package com.touchpadcursor;

/**
 * Pure-Java state coordinator for TouchpadAccessibilityService, persistent notification, and
 * Quick Settings tile transitions (unit-tested on plain JVM without Android runtime).
 */
public final class TouchpadSessionState {

    public enum NotificationState {
        HIDDEN,
        ACTIVE,
        PAUSED_USER,
        PAUSED_KEYBOARD
    }

    public enum TileState {
        SETUP,
        ACTIVE,
        INACTIVE
    }

    private boolean serviceConnected = false;
    private boolean touchpadEnabled = false;
    private boolean pausedByUser = false;
    private boolean pausedByKeyboard = false;
    private boolean pauseOnKeyboardPref = true;
    private InjectionMode injectionMode = InjectionMode.SPLIT_HOLE;

    public void onServiceConnected(boolean initialEnabled, boolean pauseOnKeyboard) {
        this.serviceConnected = true;
        this.touchpadEnabled = initialEnabled;
        this.pausedByUser = false;
        this.pausedByKeyboard = false;
        this.pauseOnKeyboardPref = pauseOnKeyboard;
        this.injectionMode = InjectionMode.SPLIT_HOLE;
    }

    public void onServiceDisconnected() {
        this.serviceConnected = false;
        this.pausedByUser = false;
        this.pausedByKeyboard = false;
        this.injectionMode = InjectionMode.SPLIT_HOLE;
    }

    public boolean isServiceConnected() {
        return serviceConnected;
    }

    public boolean isTouchpadEnabled() {
        return touchpadEnabled;
    }

    public boolean isPausedByUser() {
        return pausedByUser;
    }

    public boolean isPausedByKeyboard() {
        return pausedByKeyboard;
    }

    public boolean isPauseOnKeyboardPref() {
        return pauseOnKeyboardPref;
    }

    public InjectionMode getInjectionMode() {
        return injectionMode;
    }

    public void setTouchpadActive(boolean enable) {
        this.touchpadEnabled = enable;
        this.pausedByUser = false;
        this.pausedByKeyboard = false;
    }

    /**
     * Handles the persistent notification Pause/Resume action.
     *
     * @return true if touchpad was disabled and is now enabled (caller should persist enabled=true);
     *         false if only pausedByUser was toggled.
     */
    public boolean togglePauseFromNotification() {
        if (!serviceConnected) {
            return false;
        }
        if (!touchpadEnabled) {
            setTouchpadActive(true);
            return true;
        }
        pausedByUser = !pausedByUser;
        if (pausedByUser) {
            pausedByKeyboard = false;
        }
        return false;
    }

    /** Computes the next enabled state when the Quick Settings tile is tapped. */
    public boolean computeNextStateForQuickSettingsToggle() {
        return !touchpadEnabled || pausedByUser;
    }

    /**
     * Updates keyboard-pause state from observed IME visibility.
     *
     * @return true if {@link #isPausedByKeyboard()} changed.
     */
    public boolean onKeyboardVisibilityObserved(boolean imeVisible) {
        if (!pauseOnKeyboardPref) {
            return false;
        }
        if (imeVisible == pausedByKeyboard) {
            return false;
        }
        pausedByKeyboard = imeVisible;
        return true;
    }

    /**
     * Updates the "Pause with keyboard" preference.
     *
     * @return true if disabling the preference immediately cleared an active keyboard pause.
     */
    public boolean onPauseOnKeyboardPrefChanged(boolean enabled) {
        this.pauseOnKeyboardPref = enabled;
        if (!enabled && pausedByKeyboard) {
            pausedByKeyboard = false;
            return true;
        }
        return false;
    }

    /**
     * Updates the active injection engine based on Evdev V5 bridge availability.
     *
     * @return true if the injection mode changed.
     */
    public boolean onEvdevConnectedChanged(boolean evdevConnected) {
        InjectionMode next = evdevConnected ? InjectionMode.MOUSE_BRIDGE : InjectionMode.SPLIT_HOLE;
        if (this.injectionMode == next) {
            return false;
        }
        this.injectionMode = next;
        return true;
    }

    public boolean isOverlayHidden() {
        return !serviceConnected || !touchpadEnabled || pausedByUser || pausedByKeyboard;
    }

    public boolean isPadReady(boolean overlaysAttached) {
        return overlaysAttached && !isOverlayHidden();
    }

    public boolean isTouchpadCurrentlyActive() {
        return serviceConnected && touchpadEnabled && !pausedByUser;
    }

    public NotificationState getNotificationState() {
        if (!serviceConnected || !touchpadEnabled) {
            return NotificationState.HIDDEN;
        }
        if (pausedByUser) {
            return NotificationState.PAUSED_USER;
        }
        if (pausedByKeyboard) {
            return NotificationState.PAUSED_KEYBOARD;
        }
        return NotificationState.ACTIVE;
    }

    public TileState getTileState() {
        if (!serviceConnected) {
            return TileState.SETUP;
        }
        return isTouchpadCurrentlyActive() ? TileState.ACTIVE : TileState.INACTIVE;
    }
}
