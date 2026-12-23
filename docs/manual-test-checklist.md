# Manual Device Test Checklist

Run this checklist on a real Android device (reference: Xiaomi POCO X5 5G, Android 14 / HyperOS) before tagging a release for paths coupled to OEM/Android WindowManager and hardware digitizers.

## 1. Installation & Permissions
- [ ] In-place upgrade (`adb install -r -g`) preserves user preferences and does not require uninstall.
- [ ] On Android 13+ / HyperOS, enabling **Touchpad Cursor** in **Settings → Accessibility** binds `TouchpadAccessibilityService` and turns the Accessibility status card green.
- [ ] Notification permission prompt works on Android 13+; persistent notification appears when touchpad mode is active.
- [ ] **Copy log** inside **Technical details** copies a self-contained diagnostic trail without ADB and contains **no** auth token, pointer coordinates, or window text.

## 2. Protocol V5 Daemon & Reconnect
- [ ] `./start-bridge.sh` starts `MouseBridgeDaemon V5`, logs `Evdev READY` and `Broadcast completed: result=-1`, and **never** logs the session token.
- [ ] Settings card turns green (**Active engine: Evdev Real-Time V5 (authenticated)**).
- [ ] Unplugging USB keeps the daemon running and responsive.
- [ ] Unauthenticated probe (`printf "PING\n" | toybox nc -w 1 127.0.0.1 41973`) receives `CHAL ...` → `ERR_AUTH` without disrupting the active app session or triggering `auth-refresh` broadcasts while the app is connected.
- [ ] Rapidly tapping **Reconnect** (or sending repeated token broadcasts while disconnected/connected) settles cleanly on the green `V5 • Real-Time` state without dropping back to fallback mode.

## 3. Core Gestures & Overlays
- [ ] 1-finger move tracks smoothly with zero jump on initial touch; edge navigation gestures still work outside the margin.
- [ ] Left click, double-click (locked on cursor), and right-click (2-finger tap & optional long-press) hit the exact cursor tip through the 4-panel physical hole with zero self-click loops.
- [ ] Live drag (both *double-tap & hold* and *single-hold* modes) switches cursor to 4-way cross + halo and drags smoothly until lift.
- [ ] 2-finger vertical & horizontal scroll follows fingers continuously, respects speed slider and invert toggle, and re-anchors cleanly near screen edges.
- [ ] 3-finger tap disables touchpad mode and removes the persistent notification.

## 4. Rotation, Keyboard Pause, Notification & Quick Settings Tile
- [ ] Rotating through all 4 orientations (`0°`, `90°`, `180°`, `270°`) keeps cursor, border, hole, and evdev drag/scroll deltas properly aligned.
- [ ] **Auto-enable in landscape:** manually enabled portrait touchpad stays ON across `portrait → landscape → portrait`; auto-enabled landscape touchpad disables on return to portrait.
- [ ] Opening the soft keyboard auto-pauses and hides the cursor; closing the keyboard restores it.
- [ ] Persistent notification **Pause/Resume**, **Settings**, and **Exit** actions work reliably.
- [ ] Quick Settings **Touchpad** tile toggles touchpad ON/OFF and stays in sync with Settings, notification, and 3-finger deactivate.
- [ ] Light and Dark system themes switch cleanly (`DayNight`) with legible contrast on all cards and buttons.
