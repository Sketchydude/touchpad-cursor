package com.touchpadcursor;

/**
 * Active input injection engine:
 * - MOUSE_BRIDGE: real-time kernel evdev injection via local shell daemon (127.0.0.1),
 *   enabling simultaneous live drag and continuous pixel-exact scrolling!
 * - SPLIT_HOLE: AccessibilityService dispatchGesture through the 4-panel physical hole.
 */
public enum InjectionMode {
    MOUSE_BRIDGE,
    SPLIT_HOLE
}
