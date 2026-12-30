# Changelog

All notable changes to **Touchpad Cursor** are documented in this file.

## [3.7.2] - Build 14

### Added
- **Android 14 Emulator Smoke Test workflow (`.github/workflows/android-smoke.yml` + `scripts/android-smoke-test.sh`)**: automated `workflow_dispatch` + weekly emulator smoke pipeline that builds the APK, installs via `adb install -r -g`, grants `ACCESS_RESTRICTED_SETTINGS`, enables `TouchpadAccessibilityService` and verifies service bind via `dumpsys accessibility`, launches `SettingsActivity` and verifies expected inflated view IDs via `uiautomator dump`, starts `MouseBridgeDaemon V5`, verifies `Startup inject probe: OK`, token broadcast (`result=-1`), an `ESTABLISHED` mutual-HMAC TCP session on `127.0.0.1:41973` via `/proc/net/tcp`, and `CHAL` + `ERR_AUTH` rejection on an unauthenticated probe, and asserts zero crashes in `logcat` — keeping zero app dependencies.
- **Documentation link checker & dev-keystore verification in CI**: `.github/workflows/ci.yml` now tests `./build.sh --allow-dev-keystore` alongside the unset/default-password rejection guards and verifies all relative Markdown links and image paths across docs and READMEs.
- **Expanded pure-Java test suite to 54 tests** (35 unit + 12 daemon loopback + 7 client loopback): added direct tests for `BridgeProtocol`, `EvdevSessionController` (live drag + scroll edge re-anchoring), `BridgeAuthUtil.decideTokenAction`, deterministic client-setup `SocketException` recovery in `MouseBridgeDaemonTests`, concurrent valid+invalid auth race, and explicit generation-2 `CONNECTED` synchronization in `MouseBridgeClientTests`.

### Changed
- **Structural modularization**: extracted `BridgeProtocol` and `EvdevSessionController` from `MouseBridgeDaemon` (`1,220 → 796` lines), `MultiFingerGestureTracker` from `GestureEngine` (`1,046 → 820` lines), `SettingsCardBinder` from `SettingsActivity` (`710 → 411` lines), and `<include>` layout partials (`layout_settings_status_cards.xml`, `layout_settings_gestures_card.xml`) from `activity_settings.xml` (`1,161 → 663` lines).
- **Hardened `Diag` ring buffer**: sanitizes newlines and ASCII control characters in tags/messages/exception details and tracks evicted event counts (`getDroppedCount()`, inspired by PR #10).
- **Accept-loop & auth-refresh polish**: `MouseBridgeDaemon.runAcceptLoop()` now survives transient `accept()` errors with short backoff (`50 ms`), checks active client presence inside `tokenDeliverLock`, and `build.sh` prints only the clean 64-hex signing certificate SHA-256 fingerprint.

## [3.7.1] - Build 13

### Fixed
- **Generation-scoped reconnect isolation in `MouseBridgeClient`**: each `startOrReconnect()` / `shutdown()` increments a monotonic generation sequence (`connectionSeq`) with per-generation socket and command-queue ownership, preventing stale worker/reader threads from closing a newer generation's socket or overwriting `CONNECTED` with `DISCONNECTED` during rapid reconnects.
- **Accept-loop resilience & atomic slot reservation in `MouseBridgeDaemon`**: replaced TOCTOU pending-auth check/increment with atomic `incrementAndGet()` reservation and wrapped per-client socket configuration + thread start inside `try/catch/finally` so abrupt client TCP resets (`RST`) cannot kill the accept loop or leak pending-auth slots.
- **Eliminated unauthenticated auth-refresh broadcast churn**: `MouseBridgeDaemon` now suppresses unforced `auth-refresh` broadcasts whenever an authenticated client is already active and applies exponential backoff (`10 s → 60 s → 300 s`, reset on successful auth) when disconnected; `BridgeAuthReceiver` skips redundant `SharedPreferences.commit()` and reconnect calls when an unchanged token arrives while already connected, and debounces repeated unchanged-token reconnects (`500 ms`).

### Added
- **Client loopback integration test suite (`MouseBridgeClientTests`, 7 tests)**: pure-JVM loopback tests covering mutual HMAC-SHA256 handshake + click delivery, wrong-token `AUTH_FAILED`, rogue-server forged-HMAC rejection, legacy V4 `OUTDATED_DAEMON` detection, deterministic generation-scoped reconnect-race isolation, rapid 8× reconnect bursts, and incoming `P`/`E`/`SE` event validation.
- **Daemon loopback integration test suite (`MouseBridgeDaemonTests`, 10 tests)**: pure-JVM tests over real `127.0.0.1:0` sockets covering mutual HMAC-SHA256 handshake, wrong-HMAC rejection, >256-byte OOM framing rejection, 6-slot cap under 24-connection storm, TCP RST burst resilience, active-client suppression + exponential backoff for auth-refresh broadcasts, malformed argument rejection, `PING`/`QUIT`, and clean client replacement.
- **Extracted pure-Java UI & state models (`TouchpadSessionState`, `SettingsUiModel`)**: unit tests (32 total) covering overlay visibility, keyboard-pause rules, notification/Quick Settings tile states, slider conversions/clamping, drag-mode delay visibility, and all engine status card mappings, plus `docs/testing.md`, `docs/manual-test-checklist.md`, and `CONTRIBUTING.md`.
- **Local in-memory diagnostic ring buffer (`Diag`)**: 200-entry RAM-only diagnostic trail (zero network telemetry, verbose opt-in, no tokens/coordinates/window text) with a **Copy log** button in Settings' collapsible technical details panel.
- **Accessibility permission rationale** in `SECURITY.md` and `TouchpadAccessibilityService.checkKeyboardVisibility()` explaining why `canRetrieveWindowContent="true"` is required for `getWindows()` on API 26+ alongside an audit grep proving node text is never read.

### Changed
- **Hardened `build.sh` signing guard**: refuses to build when `KEY_PASS` is unset or matches the default development password unless `--allow-dev-keystore` is explicitly passed; prints the signing certificate's SHA-256 fingerprint on success; enforces `javac --release 11 -Xlint:all -Werror` without mutating tracked `AndroidManifest.xml` (verified in CI).
- **Extracted `AndroidInputBackend`** from `MouseBridgeDaemon` into its own class and standardized `build.sh` and `start-bridge.sh` comments/messages to English.
- Updated stale Protocol V4 javadoc references across `src/` and `test/` to Protocol V5 (`AUTH2` / 300 ms).
- Aligned refresh-rate wording across READMEs, app strings, and javadocs to accurate `up to ~120 Hz (8 ms injection cap)` (`MIN_MOVE_INJECT_INTERVAL_MS = 8 ms`).

## [3.7.0] - Build 12

### Added
- **Modern DayNight UI Redesign (zero third-party libraries):** automatic Light & Dark mode (`res/values-night/`), Material-3-inspired tonal palette, rounded cards (`18–20 dp`), custom header with version badge, interactive Hero Toggle card, vector section icons, pill buttons with ripple feedback, collapsible technical diagnostics, and visual gesture reference chips.
- **Adaptive Material You Launcher Icon:** `<adaptive-icon>` with layered foreground, gradient background, and Android 13+ `<monochrome>` themed icon.
- **Quick Settings Tile (`TouchpadTileService`):** native Android Quick Settings tile to toggle Touchpad Mode directly from the system shade with live state sync (API 24+, zero extra permissions, Android 14 `PendingIntent` safe).
- Updated trilingual strings (`EN`, `PT`, `ES`) and README screenshots showcasing both Light and Dark themes.

## [3.6.1] - Build 11

### Security
- Upgraded Protocol V5 loopback authentication from raw token transmission to **mutual HMAC-SHA256 challenge-response** (`CHAL` → `AUTH2` → `OK AUTH2`) with fresh 128-bit client/server nonces and domain separation (`C|...` / `S|...`). The raw 256-bit token never crosses the TCP socket, and rogue local servers on port `41973` are rejected.
- Added bounded `256-byte` protocol line framing (`BridgeAuthUtil.readBoundedLine`) on both daemon and client to prevent unbounded `readLine()` OOM DoS attacks.
- Isolated pending unauthenticated handshake slots (`MAX_PENDING_AUTH_HANDLERS = 6`, `300 ms` timeout) from the active authenticated client session and restricted rate-limited token re-delivery (`10 s`) to genuine `AUTH`/`AUTH2` attempts.
- Added `android:usesCleartextTraffic="false"`, `android:fullBackupContent="false"`, and `res/xml/data_extraction_rules.xml` (Android 12+ cloud & D2D transfer exclusion for `SharedPreferences`).
- Disabled per-gesture coordinate logging in `/data/local/tmp/touchpad-bridge.log` by default (opt-in via `--verbose`).

### Fixed
- Fixed `ServerSocket.setReuseAddress(true)` ordering (now called before `bind()`) to prevent `Address already in use` errors on rapid daemon restarts.
- Fixed thread-safety race on shared `MotionEvent` buffers in `MouseBridgeDaemon.injectTouchEvent()` with a dedicated `injectLock` and bounded concurrent async click/swipe threads.
- Added strict finite/bounds validation on all numeric protocol parameters (`NaN`/`Infinity` rejection).
- Improved `build.sh` to auto-detect `$HOME/Android/Sdk` and `$HOME/Library/Android/sdk`.

### Added
- Full trilingual localization in the Android app and documentation: **English** (default), **Português (BR)**, and **Español**.
- Added `SECURITY.md`, `CHANGELOG.md`, GitHub Actions CI workflow, and structured issue templates.
- Expanded pure-Java unit test suite to **29/29** tests (mutual HMAC-SHA256 verification, anti-reflection, replay/tampering rejection, and bounded line reader OOM protection).

## [3.6.0] - Build 10

### Added
- Protocol V5: 256-bit `SecureRandom` per-session authentication token delivered exclusively via `android.permission.DUMP`-protected explicit broadcast (`BridgeAuthReceiver`).
- `LandscapeAutoController`: preserves manually enabled portrait touchpad across `portrait → landscape → portrait` cycles while still auto-disabling landscape-activated sessions on return to portrait.
- Legacy V1–V4 daemon detection (`Status.OUTDATED_DAEMON`).

## [3.5.0] - Build 9

### Added
- Configurable double-tap-hold click delay (`0–350 ms`, default `180 ms`) to prevent accidental pre-clicks before dragging, while keeping `0 ms` instant clicks in single-hold mode.

## [3.4.0] - Build 8

### Added
- Protocol V4 *Kernel Evdev Real-Time*: direct `/dev/input/eventX` multi-touch Protocol B tracking (64-bit & 32-bit `struct input_event`) with rotation-aware transforms across all 4 `Surface.ROTATION_*` orientations.
- 120 FPS simultaneous live drag (4-way cross + translucent halo) and continuous pixel-exact 2-finger vertical/horizontal scrolling with infinite edge re-anchoring and speed regulator (`0.2×–3.0×`).
- 4-panel public `TYPE_ACCESSIBILITY_OVERLAY` physical hole (`SplitTouchpadOverlay`) compatible with Android 13/14 and HyperOS without hidden API reflection.
