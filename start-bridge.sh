#!/usr/bin/env bash
set -euo pipefail

# Starts MouseBridgeDaemon V5 (shell UID 2000, no root) on a connected Android device via ADB.
# Uses setsid with full stdio redirection so the daemon survives closing adb shell and
# unplugging the USB cable (until the device reboots).

LOG_REMOTE="/data/local/tmp/touchpad-bridge.log"

echo "Locating com.touchpadcursor APK on device..."
APK_PATH="$(adb shell pm path com.touchpadcursor | awk 'NR==1{sub(/\r$/, ""); sub(/^package:/, ""); print}')"
if [[ -z "${APK_PATH}" ]]; then
    echo "ERROR: com.touchpadcursor is not installed on the device." >&2
    echo "Install it first with: adb install -r -g dist/touchpad-cursor-latest.apk" >&2
    exit 1
fi

echo "Stopping any previous daemon instance..."
adb shell 'pkill -f "[M]ouseBridgeDaemon" 2>/dev/null || true'
sleep 0.3

echo "Starting MouseBridgeDaemon V5 with setsid (${APK_PATH})..."
adb shell "setsid app_process -Djava.class.path='${APK_PATH}' / com.touchpadcursor.MouseBridgeDaemon </dev/null >${LOG_REMOTE} 2>&1 &"
sleep 1.2

echo "--- Daemon log (${LOG_REMOTE}) ---"
adb shell "cat ${LOG_REMOTE} 2>/dev/null || true"
echo "----------------------------------"

if adb shell "ps -ef | grep -v grep | grep -q MouseBridgeDaemon"; then
    echo "OK! MouseBridgeDaemon V5 is running in the background (127.0.0.1:41973, authenticated)."
    echo "Open Touchpad Cursor -> Settings (or tap 'Reconnect') to confirm the green status card."
else
    echo "ERROR: daemon exited immediately! Check the log output above." >&2
    exit 1
fi
