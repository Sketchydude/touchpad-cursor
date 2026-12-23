# Contributing to Touchpad Cursor

Thank you for your interest in contributing! Touchpad Cursor is intentionally minimal, auditable, and dependency-free. Please review the constraints below before opening a pull request.

## Engineering Constraints

- **Pure Java 11 only:** no Kotlin, no JNI, no Gradle, and **zero external/third-party libraries** (not even AndroidX).
- **SDK targets:** `minSdkVersion 26`, `targetSdkVersion 34`.
- **Strict permissions:** only `POST_NOTIFICATIONS` and `INTERNET` (loopback `127.0.0.1:41973` only). Do **not** add `SYSTEM_ALERT_WINDOW`, `WRITE_SETTINGS`, or any network/telemetry calls.
- **Compiler hygiene:** all production and test code must compile cleanly with `javac --release 11 -Xlint:all -Werror`.
- **Language:** keep source code comments, identifiers, scripts, and commit messages in English. User-facing UI strings live in `res/values/strings.xml` (EN), `res/values-pt/strings.xml` (PT-BR), and `res/values-es/strings.xml` (ES).
- **Security:** never log the 256-bit bridge session token or commit any keystore (`.jks`, `.p12`) or compiled `.apk` files.

## Local Development Workflow

1. **Run all 49 automated tests (unit + daemon loopback + client loopback):**
   See [`docs/testing.md`](docs/testing.md#running-all-automated-tests-locally-49-tests-total) for the exact `javac` / `java` command.
2. **Build a local development APK:**
   ```bash
   ./build.sh --allow-dev-keystore
   ```
   *(Public releases must supply explicit `KEYSTORE_FILE`, `KEY_ALIAS`, and `KEY_PASS` stored outside the repository.)*
3. **Verify clean working tree:**
   `build.sh` must not mutate tracked files (`git status --porcelain` should remain empty after a build without `--bump-*`).
4. **Device verification before release:**
   Follow [`docs/manual-test-checklist.md`](docs/manual-test-checklist.md) on a real Android device (ideally including Android 14 / HyperOS).

## Reporting Security Issues

Please do **not** open public issues for security vulnerabilities. Follow [`SECURITY.md`](SECURITY.md#reporting-a-vulnerability) to report privately via GitHub Security Advisories.
