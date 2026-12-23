# Testing Strategy

Touchpad Cursor intentionally maintains **zero third-party dependencies** and **no Gradle** (pure Java 11 compiled directly with `javac` + Android SDK tools). Our testing strategy reflects that constraint without sacrificing regression coverage.

## Decision: Option A — Pure-Java Extraction + Loopback Integration + Manual Device Checklist

We evaluated three approaches for testing the Android layer:
1. **Option A — Extract decision logic into pure-Java collaborators + injectable seams (Chosen):**
   - Keeps zero external dependencies and sub-second plain-JVM execution in CI.
   - Decision-heavy logic lives in pure-Java classes tested directly on the host JVM (`test/com/touchpadcursor/TouchpadUnitTests.java`, **32 tests**):
     - `GestureEngine` (clicks, double-click, drag activation modes, `ACTION_CANCEL` immunity, 2-finger scroll, 3-finger deactivate, self-loop guard)
     - `GeometryState` (4-panel physical hole tiling, edges, margins)
     - `EvdevTouchTracker` (`getevent -p` parsing, 64-bit/32-bit binary `struct input_event` decoding, MT Protocol B slots, all 4 `Surface.ROTATION_*` transforms)
     - `LandscapeAutoController` (portrait retention + auto-landscape rules)
     - `TouchpadSessionState` (overlay visibility, keyboard pause transitions, notification state, Quick Settings tile state, injection mode transitions)
     - `SettingsUiModel` (seekbar scaling/clamping round-trips, drag-mode delay visibility, auto-reconnect-on-resume decision, and all engine status card mappings)
     - `BridgeAuthUtil` (256-bit tokens, mutual HMAC-SHA256 challenge-response, constant-time checks, 256-byte bounded framing)
     - `Diag` (in-memory diagnostic ring buffer cap and verbose opt-in gating)
   - `MouseBridgeDaemon` is tested end-to-end over **real loopback TCP sockets (`127.0.0.1:0`)** via its injectable `DaemonBackend` seam (`test/com/touchpadcursor/MouseBridgeDaemonTests.java`, **10 tests**): mutual HMAC handshake, wrong-HMAC rejection, >256-byte OOM framing protection, 6-slot cap under 24-connection storm, abrupt TCP RST burst resilience without slot leaks, active-client suppression + exponential backoff for auth-refresh broadcasts, malformed numeric argument rejection, `PING`/`QUIT`, and clean client replacement.
   - `MouseBridgeClient` is tested end-to-end over **real loopback TCP sockets** via its injectable `CallbackDispatcher` and host/port seam (`test/com/touchpadcursor/MouseBridgeClientTests.java`, **7 tests**): mutual HMAC handshake + click delivery, wrong-token `AUTH_FAILED`, rogue-server forged-HMAC rejection, legacy V4 `OUTDATED_DAEMON` detection, deterministic generation-scoped reconnect-race isolation (proving stale worker/reader cleanup never closes a newer socket or clobbers `CONNECTED`), rapid 8× reconnect bursts, and incoming `P`/`E`/`SE` event parsing + malformed float rejection.
2. **Option B — Robolectric (Rejected):** requires Gradle and pulls dozens of third-party JARs, contradicting the project's auditable zero-dependency architecture.
3. **Option C — Emulator/Device `androidTest` in CI (Deferred):** hardware-specific paths (`WindowManager` 4-panel overlays, real `/dev/input/eventX`, HyperOS restrictions, Quick Settings tile binder, accessibility grant flow, `SettingsActivity` View wiring) cannot be faithfully emulated on stock AOSP emulators anyway; they are verified on a real device via [`docs/manual-test-checklist.md`](manual-test-checklist.md) before each release.

## Running All Automated Tests Locally (49 tests total)

```bash
ANDROID_JAR="${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-34/android.jar"
mkdir -p build/test-classes
javac --release 11 -Xlint:all -Werror -cp "$ANDROID_JAR" -d build/test-classes \
  src/com/touchpadcursor/GeometryState.java \
  src/com/touchpadcursor/TouchpadPrefs.java \
  src/com/touchpadcursor/InjectionMode.java \
  src/com/touchpadcursor/Diag.java \
  src/com/touchpadcursor/TouchpadSessionState.java \
  src/com/touchpadcursor/GestureEngine.java \
  src/com/touchpadcursor/EvdevTouchTracker.java \
  src/com/touchpadcursor/LandscapeAutoController.java \
  src/com/touchpadcursor/BridgeAuthUtil.java \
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
