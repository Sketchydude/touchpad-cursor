**English** | [Português (BR)](README.pt-BR.md) | [Español](README.es.md)

# Touchpad Cursor

[![CI — Unit Tests & APK Build](https://github.com/Sketchydude/touchpad-cursor/actions/workflows/ci.yml/badge.svg)](https://github.com/Sketchydude/touchpad-cursor/actions/workflows/ci.yml)
[![Latest Release](https://img.shields.io/github/v/release/Sketchydude/touchpad-cursor)](https://github.com/Sketchydude/touchpad-cursor/releases/latest)
[![License: MIT](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)

Native Android application (**100% pure Java 11**, **zero third-party libraries**, **no Gradle**, **no JNI**, **no root**) that turns the inner area of your phone's screen into a laptop-style touchpad controlling a floating cursor — featuring **real-time simultaneous live dragging** and **continuous pixel-exact 2-finger scrolling** at up to ~120 Hz (`8 ms` injection cap).

Screen edges remain untouched so Android's system navigation gestures always keep working.

- **Languages built into the app:** English, Português, Español
- **Android support:** Android 8.0+ (API 26–34+, verified on Android 14 / HyperOS)
- **Privacy first:** zero telemetry, zero ads, zero external network access, 100% open-source and auditable

---

## Screenshots

| Dark Mode (Evdev V5 active) | Light Mode (DayNight) | Appearance & Gesture Chips |
| :---: | :---: | :---: |
| <img src="docs/screenshots/ui-dark-home.png" alt="Dark Mode with Evdev V5 authenticated status" width="240" /> | <img src="docs/screenshots/ui-light-home.png" alt="Light Mode Settings screen" width="240" /> | <img src="docs/screenshots/ui-dark-gestures.png" alt="Appearance settings and structured gesture reference" width="240" /> |

---

## Gesture Map

| Gesture | Action | Details |
|---|---|---|
| **1 finger, move** | Move cursor | Configurable sensitivity (`0.3×–5.0×`, default `1.6×`) |
| **1 finger, short tap** | Left click | Release `< 320 ms`, movement `< 14 dp` |
| **2 consecutive taps** | Double-click | Second tap within `320 ms`, locked on cursor position |
| **Double-tap & hold on 2nd** *(default)* | **Live simultaneous drag** | Hold `160 ms` on 2nd tap; cursor switches to 4-way cross + translucent halo; configurable click delay (`0–350 ms`, default `180 ms`) prevents pre-clicking before drag |
| **Touch & hold 1 finger** *(optional)* | **Live simultaneous drag** | Hold `300 ms` stationary (`≤ 12 dp`), with instant `0 ms` clicks |
| **2 fingers (vertical or horizontal)** | **Real-time live scrolling** | Continuous pixel-exact scroll (up to ~120 Hz / `8 ms` injection cap), speed regulator (`0.2×–3.0×`), optional invert |
| **2 stationary fingers** *(or long press)* | Right click / context menu | `< 320 ms` without movement (configurable in Settings) |
| **3 fingers tap** | Disable touchpad mode | Duration `< 450 ms`, movement `< 20 dp` |

### Additional Features

- **Automatic keyboard pause:** detects `TYPE_INPUT_METHOD` windows via `getWindows()` (without reading any text), hides the cursor, and returns 100% of the screen to the keyboard while open.
- **Auto-enable in landscape (90° / 270°):** automatically activates the touchpad when rotating to landscape and turns it off when returning to portrait. If the pointer was already enabled manually in portrait, it **stays enabled** upon returning from landscape.
- **Persistent notification & Quick Settings Tile:** quick actions to **Pause/Resume**, open **Settings**, or **Exit**, plus a native Android Quick Settings tile (`Touchpad`) for one-tap toggling from the system shade.
- **Modern DayNight UI & Material You icon:** automatic Light/Dark theme with adaptive monochrome launcher icon and zero third-party UI libraries.
- **Live appearance toggles:** thin `1 dp` translucent blue touchpad border and click confirmation ring toggleable without restarting the service.

---

## Download & Installation

Touchpad Cursor works in **two modes**:
1. **Standard Mode (No PC / No ADB needed):** clicks, double-clicks, right-click, 3-finger deactivate, and fallback scrolling work right after installing the APK and enabling Accessibility.
2. **Evdev Real-Time V5 Mode (Optional, 1 ADB command, no root):** unlocks **simultaneous live drag** and **continuous pixel-exact 2-finger scrolling** (up to ~120 Hz / `8 ms` injection cap) that survive unplugging USB until the phone reboots.

### Option A — Standard Android (Pixel, Samsung, Motorola, AOSP)

1. Download the latest `touchpad-cursor-vX.Y.Z-bN.apk` from [**GitHub Releases**](https://github.com/Sketchydude/touchpad-cursor/releases/latest) *(optionally verify its checksum against `SHA256SUMS.txt`)*.
2. Install the APK directly on your phone — **or** via ADB from a PC ([Download Android Platform Tools](https://developer.android.com/tools/releases/platform-tools)):
   ```bash
   adb install -r -g touchpad-cursor-vX.Y.Z-bN.apk
   ```
3. On **Android 13+**, if the Accessibility toggle is greyed out by *Restricted settings*:
   - Go to **Settings → Apps → Touchpad Cursor → ⋮ (top right) → Allow restricted settings** *(or run `adb shell appops set com.touchpadcursor ACCESS_RESTRICTED_SETTINGS allow`)*.
4. Enable **Touchpad Cursor** in **Settings → Accessibility**.
5. *(Optional, for simultaneous live drag & continuous scroll)* Start the **Evdev Real-Time V5 Engine** below.

### Option B — Xiaomi / HyperOS

Xiaomi / HyperOS enforces extra installation and injection guards. Follow this exact order before installing via ADB:

1. **Enable Developer options** (*Settings → About phone → tap OS version repeatedly*).
2. In **Settings → Additional settings → Developer options**, enable:
   - **USB debugging**
   - **Install via USB** *(avoids `INSTALL_FAILED_USER_RESTRICTED`)*
   - **USB debugging (Security settings)** *(required on HyperOS to permit input injection by the daemon — same toggle required by `scrcpy`)*
3. **Disable System Optimization (before installing via ADB):**
   - Scroll to the bottom of **Developer options**.
   - Repeatedly tap **Reset to default values** several times until the hidden toggle **Turn on system optimization** *(MIUI optimization)* appears.
   - **Turn it OFF**.
4. **Install (or update) the APK via ADB:**
   ```bash
   adb install -r -g touchpad-cursor-vX.Y.Z-bN.apk
   ```
   *(After updating, HyperOS may turn off the accessibility switch — simply re-enable it in step 5.)*
5. Open **Settings → Accessibility → Downloaded apps** and enable **Touchpad Cursor**.
6. Start the **Evdev Real-Time V5 Engine** below.

> [!WARNING]
> **HyperOS System Optimization side effect:** Disabling **Turn on system optimization** resets your wallpapers back to the system default. Once the APK installation is finished, you can safely turn **System optimization** back ON and re-apply your chosen wallpaper — your chosen icon pack will automatically be restored when you apply your wallpaper.

---

## Starting the Evdev Real-Time V5 Engine (Optional, ADB, No Root)

Run this once after installing (and again whenever you reboot your phone or update the APK). Once the status card in **Settings** turns green (**"Active engine: Evdev Real-Time V5 (authenticated)"**), you can unplug the USB cable — the daemon keeps running in the background until reboot.

### Linux / macOS

Use the included [`start-bridge.sh`](start-bridge.sh) script:

```bash
./start-bridge.sh
```

Or run the one-liner directly (also available via the **Copy ADB command** button inside the app):

```bash
adb shell 'pkill -f "[M]ouseBridgeDaemon" 2>/dev/null || true' && \
adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d "\r" | cut -d: -f2); setsid app_process -Djava.class.path="$APK" / com.touchpadcursor.MouseBridgeDaemon </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &' && \
sleep 1 && adb shell 'cat /data/local/tmp/touchpad-bridge.log'
```

### Windows (PowerShell)

```powershell
adb shell 'pkill -f "[M]ouseBridgeDaemon" 2>/dev/null || true'
adb shell 'APK=$(pm path com.touchpadcursor | head -n1 | tr -d "\r" | cut -d: -f2); setsid app_process -Djava.class.path="$APK" / com.touchpadcursor.MouseBridgeDaemon </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &'
Start-Sleep -Seconds 1
adb shell 'cat /data/local/tmp/touchpad-bridge.log'
```

### Windows (Command Prompt / CMD)

```cmd
adb shell "pkill -f '[M]ouseBridgeDaemon' 2>/dev/null || true"
adb shell "APK=$(pm path com.touchpadcursor | head -n1 | tr -d '\r' | cut -d: -f2); setsid app_process -Djava.class.path=\"$APK\" / com.touchpadcursor.MouseBridgeDaemon </dev/null >/data/local/tmp/touchpad-bridge.log 2>&1 &"
timeout /t 1 /nobreak >nul
adb shell "cat /data/local/tmp/touchpad-bridge.log"
```

---

## Privacy & Security Transparency

Because Accessibility Services have broad capabilities on Android, every permission in Touchpad Cursor is strictly minimized and documented (see [`SECURITY.md`](SECURITY.md) for the full threat model):

- **`INTERNET`**: used **exclusively** on loopback `127.0.0.1:41973` to talk to the local `MouseBridgeDaemon`. The app never connects to any external server, has `android:usesCleartextTraffic="false"`, and contains zero analytics/telemetry SDKs.
- **`POST_NOTIFICATIONS`**: used only for the persistent control notification (Pause / Settings / Exit).
- **No `SYSTEM_ALERT_WINDOW` or `WRITE_SETTINGS`**.
- **`canRetrieveWindowContent="true"` & `flagRetrieveInteractiveWindows`**: required by Android API 26+ solely so `getWindows()` can detect when the on-screen keyboard (`TYPE_INPUT_METHOD`) opens to auto-pause the touchpad, and so `LiveScrollHelper` can dispatch scroll actions in no-ADB fallback mode (see the full rationale and audit grep in [`SECURITY.md`](SECURITY.md#accessibility-permission-rationale)). **No screen text, passwords, or personal data are ever read, logged, or stored.** Users who prefer not to rely on keyboard window detection can turn off **Pause with keyboard** in Settings (or choose not to enable the accessibility service).
- **Backup excluded**: `android:allowBackup="false"`, `android:fullBackupContent="false"`, and `data_extraction_rules.xml` prevent preferences and session tokens from leaving the device via cloud backup or device-to-device transfer.

---

## Architecture (Protocol V5 — *Kernel Evdev Real-Time + Mutual HMAC-SHA256*)

1. **4-Panel Physical Hole (`SplitTouchpadOverlay`):**
   - 4 public `TYPE_ACCESSIBILITY_OVERLAY` panels (`TOP`, `BOTTOM`, `LEFT`, `RIGHT`) surround a physical `8×8 dp` hole directly under the cursor tip so injected touches pass straight through to the underlying app with zero self-click loops and zero private/hidden overlay APIs.
2. **Evdev Real-Time V5 Daemon (`MouseBridgeDaemon` + `EvdevTouchTracker`):**
   - Pure-Java daemon bundled inside the APK, launched as `shell` (UID `2000`, no root) via `setsid app_process`.
   - Auto-detects the physical touchscreen via `getevent -p` and reads Linux `struct input_event` packets directly from `/dev/input/eventX` (below Android 14's `InputDispatcher` / `InputVerifier`).
   - Streams clean single-pointer (`deviceId = -1`, `SOURCE_TOUCHSCREEN`) `ACTION_DOWN → ACTION_MOVE → ACTION_UP` events at up to ~120 Hz (`MIN_MOVE_INJECT_INTERVAL_MS = 8 ms`) across all 4 screen rotations (`0°`, `90°`, `180°`, `270°`) with seamless edge re-anchoring.
3. **Mutual HMAC-SHA256 Authentication (`BridgeAuthUtil` + `BridgeAuthReceiver`):**
   - On startup, the daemon generates a fresh 256-bit `SecureRandom` session token (never logged) and delivers it exclusively to `com.touchpadcursor/.BridgeAuthReceiver` via an explicit broadcast protected by `android.permission.DUMP` (held by `shell`/system, inaccessible to third-party apps).
   - Every TCP connection to `127.0.0.1:41973` performs a mutual HMAC-SHA256 challenge-response handshake (`CHAL <serverNonce>` → `AUTH2 <clientNonce> <clientMac>` → `OK AUTH2 <serverMac>`) verified in constant time (`MessageDigest.isEqual`). The raw token never crosses the socket, rogue local servers on port `41973` are rejected, and all socket line reads enforce a hard `256-byte` limit against OOM DoS attacks.

---

## Building from Source (No Gradle)

### Requirements

- **JDK 11+** (`javac`, `keytool`)
- **Android SDK** with `build-tools` (`aapt2`, `d8`, `zipalign`, `apksigner`) and `platforms/android-34/android.jar`
- `zip` and `bash`

### Build & Versioning

Versions are managed centrally in [`version.properties`](version.properties):

```bash
# Local development builds require explicit opt-in for the dev keystore password:
./build.sh --allow-dev-keystore                # Build current version from version.properties
./build.sh --allow-dev-keystore --bump-patch   # Increment PATCH and VERSION_CODE, then build
./build.sh --allow-dev-keystore --bump-minor   # Increment MINOR, reset PATCH, increment VERSION_CODE
./build.sh --allow-dev-keystore --bump-major   # Increment MAJOR, reset MINOR/PATCH, increment VERSION_CODE
```

Signed APKs are written to `dist/` (`dist/touchpad-cursor-vX.Y.Z-bN.apk` + `dist/touchpad-cursor-latest.apk`), and `build.sh` prints the signing certificate's SHA-256 fingerprint. Running `./build.sh` without `KEY_PASS` (or with the default dev password) fails unless `--allow-dev-keystore` is explicitly provided.

> **Public Release Signing:** never commit private keys (`keystore/` is gitignored). Sign public releases with your own dedicated keystore stored outside the repository:
> ```bash
> KEYSTORE_FILE=/secure/path/release.jks KEY_ALIAS=my_key KEY_PASS='strong_passphrase' ./build.sh
> sha256sum dist/touchpad-cursor-v*.apk > dist/SHA256SUMS.txt
> ```
> Keep a safe backup of your release keystore — it is required for all future updates.

### Running the Automated Tests (35 unit + 12 daemon + 7 client loopback tests, pure Java)

See [`docs/testing.md`](docs/testing.md), [`docs/manual-test-checklist.md`](docs/manual-test-checklist.md), and [`CONTRIBUTING.md`](CONTRIBUTING.md) for the full testing strategy (including the Android 14 emulator smoke workflow) and contribution guidelines.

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

---

## License

Distributed under the **MIT License**. See [`LICENSE`](LICENSE) for details.
