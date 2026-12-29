#!/usr/bin/env bash
set -euo pipefail

# End-to-end Android smoke test (runs in CI on Android 14 emulator or locally via ADB):
# 1. Installs the built APK
# 2. Allows restricted settings (Android 13+) and enables TouchpadAccessibilityService
# 3. Verifies TouchpadAccessibilityService binds via `dumpsys accessibility`
# 4. Launches SettingsActivity and verifies inflated layout + views via `uiautomator dump`
# 5. Starts MouseBridgeDaemon V5, verifies token broadcast (`result=-1`), mutual HMAC-SHA256
#    ESTABLISHED TCP session on 127.0.0.1:41973 (0100007F:A3F5), and unauthenticated rejection
# 6. Asserts zero AndroidRuntime crashes in logcat

echo "=== 1. Install APK ==="
adb install -r -g dist/touchpad-cursor-latest.apk
adb logcat -c

echo "=== 2. Allow restricted settings (Android 13+) and enable TouchpadAccessibilityService ==="
adb shell appops set com.touchpadcursor ACCESS_RESTRICTED_SETTINGS allow
SVC="com.touchpadcursor/com.touchpadcursor.TouchpadAccessibilityService"
adb shell settings put secure enabled_accessibility_services "${SVC}"
adb shell settings put secure accessibility_enabled 1

BOUND_OK=0
for i in $(seq 1 10); do
    if adb shell dumpsys accessibility | grep -q "Bound services:.*label=Touchpad Cursor"; then
        BOUND_OK=1
        break
    fi
    sleep 1
done
if [[ "${BOUND_OK}" -ne 1 ]]; then
    echo "ERROR: TouchpadAccessibilityService did not bind!" >&2
    adb shell dumpsys accessibility | head -n 60 >&2
    exit 1
fi
echo "OK: TouchpadAccessibilityService is bound by AccessibilityManagerService."

echo "=== 3. Launch SettingsActivity and verify inflated UI hierarchy ==="
adb shell am start -W -n com.touchpadcursor/.SettingsActivity
sleep 2
# Note: `uiautomator dump` attaches UiAutomation (which temporarily suppresses other
# accessibility services during the dump), so we assert the inflated SettingsActivity UI
# structure here and re-verify the bound accessibility service right after dump exits.
adb shell uiautomator dump /sdcard/window_dump.xml
UI_XML="$(adb shell cat /sdcard/window_dump.xml)"
for expected in \
    "com.touchpadcursor:id/tv_version_badge" \
    "com.touchpadcursor:id/card_hero_toggle" \
    "com.touchpadcursor:id/card_service_status" \
    "com.touchpadcursor:id/card_injection_mode" \
    "com.touchpadcursor:id/seek_sensitivity" \
    "Touchpad Cursor"; do
    if ! grep -q "${expected}" <<<"${UI_XML}"; then
        echo "ERROR: SettingsActivity UI missing expected node: ${expected}" >&2
        echo "${UI_XML}" >&2
        exit 1
    fi
done
echo "OK: SettingsActivity inflated all expected cards and controls cleanly."

# Wait for AccessibilityManagerService to re-bind after uiautomator releases UiAutomation
REBOUND_OK=0
for i in $(seq 1 10); do
    if adb shell dumpsys accessibility | grep -q "Bound services:.*label=Touchpad Cursor"; then
        REBOUND_OK=1
        break
    fi
    sleep 1
done
if [[ "${REBOUND_OK}" -ne 1 ]]; then
    echo "ERROR: TouchpadAccessibilityService did not re-bind after uiautomator!" >&2
    exit 1
fi

echo "=== 4. Start MouseBridgeDaemon V5 and verify mutual HMAC-SHA256 connection ==="
./start-bridge.sh
sleep 2
# Trigger SettingsActivity onResume -> auto-reconnect if needed
adb shell am start -W -n com.touchpadcursor/.SettingsActivity
sleep 3

BRIDGE_LOG="$(adb shell cat /data/local/tmp/touchpad-bridge.log)"
if ! grep -q "Startup inject probe: OK" <<<"${BRIDGE_LOG}"; then
    echo "ERROR: MouseBridgeDaemon V5 startup inject probe failed!" >&2
    echo "${BRIDGE_LOG}" >&2
    exit 1
fi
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

# Verify an ESTABLISHED (state 01) TCP session exists on 127.0.0.1:41973 (0100007F:A3F5).
# Unauthenticated sockets are dropped within 300 ms, so an ESTABLISHED connection proves
# MouseBridgeClient completed the mutual HMAC-SHA256 handshake and PING probe!
CONN_OK=0
for i in $(seq 1 8); do
    if adb shell "grep -qiE '0100007F:A3F5 .* 01 ' /proc/net/tcp /proc/net/tcp6 2>/dev/null"; then
        CONN_OK=1
        break
    fi
    sleep 1
done
if [[ "${CONN_OK}" -ne 1 ]]; then
    echo "ERROR: No ESTABLISHED authenticated TCP session found on 127.0.0.1:41973!" >&2
    adb shell "cat /proc/net/tcp /proc/net/tcp6 2>/dev/null" >&2
    echo "${BRIDGE_LOG}" >&2
    exit 1
fi
echo "OK: Mutual HMAC-SHA256 authenticated session ESTABLISHED on 127.0.0.1:41973."

# Verify unauthenticated probe gets CHAL -> ERR_AUTH and does not disrupt the active session
PROBE_OUT="$(adb shell 'printf "PING\n" | toybox nc -w 1 127.0.0.1 41973 || true')"
if ! grep -q "CHAL " <<<"${PROBE_OUT}" || ! grep -q "ERR_AUTH" <<<"${PROBE_OUT}"; then
    echo "ERROR: Unauthenticated probe did not receive CHAL + ERR_AUTH!" >&2
    echo "${PROBE_OUT}" >&2
    exit 1
fi
echo "OK: Unauthenticated probe rejected with CHAL + ERR_AUTH."

echo "=== 5. Verify zero crashes in logcat ==="
CRASHES="$(adb logcat -d -s AndroidRuntime:E | grep -E "FATAL EXCEPTION|com\.touchpadcursor" || true)"
if [[ -n "${CRASHES}" ]]; then
    echo "ERROR: Crash detected during Android smoke test:" >&2
    echo "${CRASHES}" >&2
    exit 1
fi
echo "ALL ANDROID EMULATOR SMOKE CHECKS PASSED."
