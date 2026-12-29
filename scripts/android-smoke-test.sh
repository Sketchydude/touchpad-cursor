#!/usr/bin/env bash
set -euo pipefail

# End-to-end Android smoke test (runs in CI on Android 14 emulator or locally via ADB):
# 1. Installs the built APK
# 2. Enables TouchpadAccessibilityService
# 3. Launches SettingsActivity and asserts Accessibility active via uiautomator dump
# 4. Starts MouseBridgeDaemon V5 and asserts mutual-HMAC auth + V5 status in UI
# 5. Asserts zero AndroidRuntime crashes in logcat

echo "=== 1. Install APK ==="
adb install -r -g dist/touchpad-cursor-latest.apk
adb logcat -c

echo "=== 2. Allow restricted settings (Android 13+) and enable TouchpadAccessibilityService ==="
adb shell appops set com.touchpadcursor ACCESS_RESTRICTED_SETTINGS allow
SVC="com.touchpadcursor/com.touchpadcursor.TouchpadAccessibilityService"
adb shell settings put secure enabled_accessibility_services "${SVC}"
adb shell settings put secure accessibility_enabled 1
sleep 4

echo "=== 3. Launch SettingsActivity and verify Accessibility active in UI ==="
adb shell am start -W -n com.touchpadcursor/.SettingsActivity
sleep 3
adb shell uiautomator dump /sdcard/window_dump.xml
UI_XML="$(adb shell cat /sdcard/window_dump.xml)"
if ! grep -q "Accessibility service: active" <<<"${UI_XML}"; then
    echo "ERROR: SettingsActivity did not report active AccessibilityService!" >&2
    echo "${UI_XML}" >&2
    exit 1
fi
echo "OK: SettingsActivity rendered with active AccessibilityService."

echo "=== 4. Start MouseBridgeDaemon V5 and verify mutual HMAC auth handshake ==="
./start-bridge.sh
sleep 2
BRIDGE_LOG="$(adb shell cat /data/local/tmp/touchpad-bridge.log)"
if ! grep -q "MouseBridgeDaemon V5 listening on 127.0.0.1:41973" <<<"${BRIDGE_LOG}"; then
    echo "ERROR: MouseBridgeDaemon V5 did not bind 127.0.0.1:41973!" >&2
    echo "${BRIDGE_LOG}" >&2
    exit 1
fi
if ! grep -q "Broadcast completed: result=-1" <<<"${BRIDGE_LOG}"; then
    echo "ERROR: BridgeAuthReceiver did not acknowledge token broadcast (result=-1)!" >&2
    echo "${BRIDGE_LOG}" >&2
    exit 1
fi

# Re-open SettingsActivity to confirm V5 connection status in UI
adb shell am start -W -n com.touchpadcursor/.SettingsActivity
sleep 3
adb shell uiautomator dump /sdcard/window_dump_v5.xml
UI_V5="$(adb shell cat /sdcard/window_dump_v5.xml)"
if ! grep -qE "Evdev Real-Time V5|V5 engine connected" <<<"${UI_V5}"; then
    echo "ERROR: SettingsActivity did not show connected V5 engine after handshake!" >&2
    echo "${UI_V5}" >&2
    exit 1
fi
echo "OK: SettingsActivity confirmed V5 mutual-HMAC authenticated connection."

echo "=== 5. Verify zero crashes in logcat ==="
CRASHES="$(adb logcat -d -s AndroidRuntime:E | grep -E "FATAL EXCEPTION|com\.touchpadcursor" || true)"
if [[ -n "${CRASHES}" ]]; then
    echo "ERROR: Crash detected during Android smoke test:" >&2
    echo "${CRASHES}" >&2
    exit 1
fi
echo "ALL ANDROID EMULATOR SMOKE CHECKS PASSED."
