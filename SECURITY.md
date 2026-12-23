# Security Policy

## Supported Versions

| Version | Supported |
|---|---|
| `3.6.x – 3.7.x` (Protocol V5 — Mutual HMAC-SHA256) | Yes |
| `< 3.6.0` (Legacy unauthenticated V1–V4 bridge) | No — please upgrade and restart the daemon |

## Security Architecture & Threat Model

Touchpad Cursor is designed with strict least privilege and defense-in-depth:

1. **Zero External Network Activity**
   - `android.permission.INTERNET` is used **exclusively** on loopback `127.0.0.1:41973` to communicate with the local `MouseBridgeDaemon`.
   - `android:usesCleartextTraffic="false"` is enforced in `AndroidManifest.xml`.
   - Zero third-party libraries, zero analytics, zero telemetry, zero ads.

2. **Mutual HMAC-SHA256 Authentication (Protocol V5)**
   - On startup, `MouseBridgeDaemon` (UID `2000`, `shell`) generates a fresh 256-bit cryptographically random session token (`SecureRandom`) and **never logs it** to stdout, logcat, or `/data/local/tmp/touchpad-bridge.log`.
   - The token is delivered exclusively to `com.touchpadcursor/.BridgeAuthReceiver` via an explicit broadcast protected in `AndroidManifest.xml` by `android.permission.DUMP` (restricted to `shell`/system; inaccessible to third-party apps).
   - Every TCP connection on `127.0.0.1:41973` performs a mutual challenge-response handshake (`CHAL <128-bit serverNonce>` → `AUTH2 <128-bit clientNonce> <clientHmac>` → `OK AUTH2 <serverHmac>`) using `HMAC-SHA256` with domain separation (`C|...` vs `S|...`) and constant-time verification (`MessageDigest.isEqual`).
   - The raw 256-bit token never crosses the TCP socket, preventing rogue local servers bound to port `41973` from impersonating the daemon or harvesting credentials.

3. **Local DoS & Input Hardening**
   - All socket reads enforce a strict `256-byte` maximum line cap (`BridgeAuthUtil.readBoundedLine`), preventing unbounded `readLine()` OOM DoS attacks.
   - Pending unauthenticated handshake slots are atomically reserved and capped (`MAX_PENDING_AUTH_HANDLERS = 6`, `300 ms` timeout) and isolated from the authenticated client session; abrupt client TCP resets cannot tear down the accept loop.
   - Token re-delivery via `am broadcast` on failed `AUTH`/`AUTH2` attempts is **suppressed entirely while a legitimate authenticated client is connected**, and when disconnected uses exponential backoff (`10 s → 60 s → 300 s`, reset upon successful authentication). On the app side, `BridgeAuthReceiver` skips `SharedPreferences.commit()` and reconnect churn when an unchanged token arrives while already connected, and debounces repeated unchanged-token reconnects (`500 ms`).
   - All numeric coordinates, display dimensions, rotations, and speed parameters are strictly validated against `NaN`/`Infinity` and sane bounds.
   - Per-gesture coordinate logging is disabled by default (`--verbose` opt-in only).

4. **Accessibility & Data Protection**
   - `android:allowBackup="false"`, `android:fullBackupContent="false"`, and `res/xml/data_extraction_rules.xml` exclude app `SharedPreferences` (including the session token) from both cloud backups and device-to-device transfers.
   - `TouchpadActionReceiver` is `android:exported="false"`, and notification `PendingIntent`s use `FLAG_IMMUTABLE`.

## Accessibility Permission Rationale

`res/xml/accessibility_service_config.xml` declares both `android:accessibilityFlags="flagRetrieveInteractiveWindows"` and `android:canRetrieveWindowContent="true"`.

**Why `canRetrieveWindowContent="true"` cannot simply be set to `false`:**
- On Android API 26+, `AccessibilityService.getWindows()` requires **both** `flagRetrieveInteractiveWindows` and `canRetrieveWindowContent="true"` — setting `canRetrieveWindowContent="false"` causes `getWindows()` to return an empty list and breaks automatic keyboard pause.
- There are **only two** `getWindows()` call sites in the entire codebase:
  1. `src/com/touchpadcursor/TouchpadAccessibilityService.java` (`checkKeyboardVisibility()`): iterates windows **solely** to check `w.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD` and non-empty `getBoundsInScreen(...)` so the touchpad auto-pauses while the soft keyboard is visible. It never accesses `getRoot()` or any `AccessibilityNodeInfo`.
  2. `src/com/touchpadcursor/LiveScrollHelper.java` (`performLiveScroll()`): used **only** when the user selects the no-ADB fallback "Stepwise live" scroll mode; traverses `targetWindow.getRoot()` **solely** for `isVisibleToUser()`, `getBoundsInScreen()`, `isScrollable()`, `getActionList()`, and `performAction(ACTION_SCROLL_*)`.
- **Node text, content descriptions, view IDs, passwords, and personal content are NEVER read, logged, or stored.** Any auditor can verify this with one grep:
  ```bash
  grep -rnE "getText|getContentDescription|getViewIdResourceName|getHintText|getStateDescription|getPaneTitle" src/
  # Expected output: empty (0 matches)
  ```
- **User trade-off:** Users who prefer not to rely on keyboard window detection can disable **Pause with keyboard** in Settings (or choose not to enable the accessibility service).

## Reporting a Vulnerability

If you discover a security vulnerability, **please do not open a public GitHub issue** with exploit details.

Instead, use GitHub's **Private Vulnerability Reporting** feature under the repository's **Security → Advisories → Report a vulnerability** tab, and include:
- A clear description of the vulnerability and affected component
- Steps to reproduce (device model, Android version, app version)
- Potential impact and any suggested remediation

We aim to acknowledge reports within 72 hours and coordinate a fix before public disclosure.
