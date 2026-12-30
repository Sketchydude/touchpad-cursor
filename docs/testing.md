# Testing Strategy

Touchpad Cursor intentionally maintains **zero third-party dependencies** and **no Gradle** (pure Java 11 compiled directly with `javac` + Android SDK tools). Our testing strategy combines fast pure-JVM unit/loopback suites on every push with a dedicated Android 14 emulator smoke workflow and a real-device checklist.

## Multi-Layer Test Coverage

1. **Pure-Java Unit Suite (`test/com/touchpadcursor/TouchpadUnitTests.java`, 35 tests — runs on every push/PR):**
   - `GestureEngine` + `MultiFingerGestureTracker` (clicks, double-click, drag activation modes, `ACTION_CANCEL` immunity, 2-finger scroll, 3-finger deactivate, self-loop guard)
   - `GeometryState` (4-panel physical hole tiling, edges, margins)
   - `EvdevTouchTracker` (`getevent -p` parsing, 64-bit/32-bit binary `struct input_event` decoding, MT Protocol B slots, all 4 `Surface.ROTATION_*` transforms)
   - `EvdevSessionController` (live drag `ACTION_DOWN/MOVE/UP` + `P`/`E` updates and 2-finger scroll seamless edge re-anchoring + `SE`)
   - `BridgeProtocol` (numeric coordinate/dimension/rotation/duration parsing, clamping, and `NaN`/`Infinity`/bounds rejection)
   - `LandscapeAutoController` (portrait retention + auto-landscape rules)
   - `TouchpadSessionState` (overlay visibility, keyboard pause transitions, notification state, Quick Settings tile state, injection mode transitions)
   - `SettingsUiModel` (seekbar scaling/clamping round-trips, drag-mode delay visibility, auto-reconnect-on-resume decision, and all engine status card mappings)
   - `BridgeAuthUtil` (256-bit tokens, mutual HMAC-SHA256 challenge-response, constant-time checks, 256-byte bounded framing, and `BridgeAuthReceiver` token/debounce decision logic)
   - `Diag` (in-memory diagnostic ring buffer cap, newline/control-character sanitization, eviction counter, and verbose opt-in gating)
2. **Daemon Loopback Integration Suite (`test/com/touchpadcursor/MouseBridgeDaemonTests.java`, 12 tests — runs on every push/PR):**
   - Exercises real loopback TCP sockets (`127.0.0.1:0`) via `DaemonBackend` and `ClientSocketConfigurer` seams: mutual HMAC handshake, wrong-HMAC rejection, >256-byte OOM framing protection, 6-slot cap under 24-connection storm, TCP RST burst resilience, deterministic client-setup `SocketException` recovery without slot leaks, active-client suppression + exponential backoff for `auth-refresh`, concurrent valid+invalid auth race, malformed command rejection, `PING`/`QUIT`, and clean client replacement.
3. **Client Loopback Integration Suite (`test/com/touchpadcursor/MouseBridgeClientTests.java`, 7 tests — runs on every push/PR):**
   - Exercises `MouseBridgeClient` end-to-end over real loopback TCP sockets: mutual HMAC handshake + click delivery, wrong-token `AUTH_FAILED`, rogue-server forged-HMAC rejection, legacy V4 `OUTDATED_DAEMON` detection, deterministic generation-scoped reconnect-race isolation (waiting explicitly on generation 2 `CONNECTED` before releasing stale generation 1 cleanup), rapid 8× reconnect bursts, and incoming `P`/`E`/`SE` event validation.
4. **Android 14 Emulator Smoke Workflow (`.github/workflows/android-smoke.yml` + `scripts/android-smoke-test.sh`, manual `workflow_dispatch` + weekly schedule):**
   - Builds the APK with `./build.sh`, boots an Android 14 (API 34, `aosp_atd` with KVM) emulator, installs via `adb install -r -g`, grants `ACCESS_RESTRICTED_SETTINGS`, enables `TouchpadAccessibilityService` and verifies it is bound via `dumpsys accessibility`, launches `SettingsActivity` and verifies the inflated layout IDs (`tv_version_badge`, `card_hero_toggle`, `card_service_status`, `card_injection_mode`, `seek_sensitivity`) via `uiautomator dump`, confirms service re-bind, starts `MouseBridgeDaemon V5` via `./start-bridge.sh`, verifies `Startup inject probe: OK`, `Broadcast completed: result=-1`, an `ESTABLISHED` mutual HMAC-SHA256 TCP session on `127.0.0.1:41973` via `/proc/net/tcp`, and `CHAL` + `ERR_AUTH` rejection on an unauthenticated probe, and asserts zero `AndroidRuntime` crashes in `logcat` — all with zero app dependencies.
5. **Real-Device Hardware Checklist ([`docs/manual-test-checklist.md`](manual-test-checklist.md)):**
   - Covers OEM-specific behavior (HyperOS `WindowManager` overlays, real `/dev/input/eventX` digitizer, Quick Settings tile, rotation, soft keyboard pause) before cutting each release.

## Running All 54 Automated Tests Locally

```bash
ANDROID_JAR="${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-34/android.jar"
mkdir -p build/test-classes
javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JAR" -d build/test-classes \
  src/com/touchpadcursor/GeometryState.java \
  src/com/touchpadcursor/TouchpadPrefs.java \
  src/com/touchpadcursor/InjectionMode.java \
  src/com/touchpadcursor/Diag.java \
  src/com/touchpadcursor/TouchpadSessionState.java \
  src/com/touchpadcursor/MultiFingerGestureTracker.java \
  src/com/touchpadcursor/GestureEngine.java \
  src/com/touchpadcursor/EvdevTouchTracker.java \
  src/com/touchpadcursor/LandscapeAutoController.java \
  src/com/touchpadcursor/BridgeAuthUtil.java \
  src/com/touchpadcursor/BridgeProtocol.java \
  src/com/touchpadcursor/EvdevSessionController.java \
  src/com/touchpadcursor/AndroidInputBackend.java \
  src/com/touchpadcursor/MouseBridgeDaemon.java \
  src/com/touchpadcursor/MouseBridgeClient.java \
  src/com/touchpadcursor/SettingsUiModel.java \
  test/com/touchpadcursor/TouchpadUnitTests.java \
  test/com/touchpadcursor/MouseBridgeDaemonTests.java \
  test/com/touchpadcursor/MouseBridgeClientTests.java

java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.TouchpadUnitTests
java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.MouseBridgeDaemonTests
java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.MouseBridgeClientTests
```
