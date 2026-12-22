# Testing Strategy

Touchpad Cursor intentionally maintains **zero third-party dependencies** and **no Gradle** (pure Java 11 compiled directly with `javac` + Android SDK tools). Our testing strategy reflects that constraint without sacrificing regression coverage.

## Decision: Option A — Pure-Java Extraction + Loopback Integration + Manual Device Checklist

We evaluated three approaches for testing the Android layer:
1. **Option A — Extract decision logic into pure-Java collaborators + injectable daemon backend (Chosen):**
   - Keeps zero external dependencies and sub-second plain-JVM execution in CI.
   - Decision-heavy logic lives in pure-Java classes tested directly on the JVM:
     - `GestureEngine` (clicks, double-click, drag activation modes, `ACTION_CANCEL` immunity, 2-finger scroll, 3-finger deactivate, self-loop guard)
     - `GeometryState` (4-panel physical hole tiling, edges, margins)
     - `EvdevTouchTracker` (`getevent -p` parsing, 64-bit/32-bit binary `struct input_event` decoding, MT Protocol B slots, all 4 `Surface.ROTATION_*` transforms)
     - `LandscapeAutoController` (portrait retention + auto-landscape rules)
     - `TouchpadSessionState` (overlay visibility, keyboard pause transitions, notification state, Quick Settings tile state, injection mode transitions)
     - `BridgeAuthUtil` (256-bit tokens, mutual HMAC-SHA256 challenge-response, constant-time checks, 256-byte bounded framing)
     - `Diag` (in-memory diagnostic ring buffer cap and verbose opt-in gating)
   - `MouseBridgeDaemon` is tested end-to-end over **real loopback TCP sockets (`127.0.0.1:0`)** via its injectable `DaemonBackend` seam (`test/com/touchpadcursor/MouseBridgeDaemonTests.java`), proving handshake, framing, slot limits, input validation, and client replacement in CI.
2. **Option B — Robolectric (Rejected):** requires Gradle and pulls dozens of third-party JARs, contradicting the project's auditable zero-dependency architecture.
3. **Option C — Emulator/Device `androidTest` in CI (Deferred):** hardware-specific paths (HyperOS `WindowManager` overlays, real `/dev/input/eventX`, Quick Settings tile, accessibility grant flow) cannot be faithfully emulated on stock AOSP emulators anyway; they are verified via [`docs/manual-test-checklist.md`](manual-test-checklist.md) before each release.

## Running All Automated Tests Locally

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
  src/com/touchpadcursor/MouseBridgeDaemon.java \
  test/com/touchpadcursor/TouchpadUnitTests.java \
  test/com/touchpadcursor/MouseBridgeDaemonTests.java

java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.TouchpadUnitTests
java -cp "build/test-classes:$ANDROID_JAR" com.touchpadcursor.MouseBridgeDaemonTests
```
