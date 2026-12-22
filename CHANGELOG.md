# Changelog

All notable changes to **Touchpad Cursor** are documented in this file.

## [Unreleased]

### Added
- **Loopback integration test suite (`MouseBridgeDaemonTests`)**: 7 pure-JVM tests over real `127.0.0.1:0` sockets covering mutual HMAC-SHA256 handshake, wrong-HMAC rejection, >256-byte OOM framing rejection, 6-slot pending-auth cap without disrupting active sessions, malformed numeric argument rejection, `PING`/`QUIT`, and clean client replacement (#1).
- **Extracted service state machine (`TouchpadSessionState`) & testing docs**: unit tests covering overlay visibility, keyboard-pause rules, notification states, Quick Settings tile states, and injection mode transitions, plus `docs/testing.md` and `docs/manual-test-checklist.md` (#2).
- **Local in-memory diagnostic ring buffer (`Diag`)**: 200-entry RAM-only diagnostic trail (zero network telemetry, verbose opt-in, no tokens/coordinates/window text) with a **Copy log** button in Settings' collapsible technical details panel (#3).
- **Accessibility permission rationale** in `SECURITY.md` and `TouchpadAccessibilityService.checkKeyboardVisibility()` explaining why `canRetrieveWindowContent="true"` is required for `getWindows()` on API 26+ alongside an audit grep proving node text is never read (#5).

### Changed
- `build.sh` now enforces `javac --release 11 -Xlint:all -Werror` and no longer mutates tracked `AndroidManifest.xml` (version attributes injected cleanly at link time by `aapt2` from `version.properties`); CI verifies `git status --porcelain` stays clean after build (#7).
- Updated stale Protocol V4 javadoc references across `src/` and `test/` to Protocol V5 (`AUTH2` / 300 ms) (#4).
- Replaced unmeasured `120 FPS` marketing claims in READMEs, app strings, and repository description with accurate "up to your display's refresh rate" wording (#6).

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
