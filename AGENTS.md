# Usage Hook — Agent Guardrails

## Identity & Scope
- App Name: **Usage Hook**
- Application ID / Namespace / Root Package: `me.azraftaohid.usagehook`
- Purpose: Minimal, lightweight, client-only native Android app that reads on-device screen-time metrics (`UsageStatsManager.queryEvents`) and POSTs daily idempotent JSON snapshots to a single user-configured HTTP webhook.
- Distribution target (v1): Sideload / GitHub Releases / F-Droid (not Google Play).

## Platform Targets & Toolchain (Pinned)
- `compileSdk = 37`
- `targetSdk = 36` — **DO NOT raise `targetSdk` to 37**; Android 17 gates LAN access behind `ACCESS_LOCAL_NETWORK`, which breaks self-hosted LAN webhooks (`192.168.x.x`).
- `minSdk = 29`
- Compose BOM: `2026.08.00` (Compose 1.12), AGP `9.2+`, Kotlin `2.2+`.
- Release builds MUST enable R8 (`isMinifyEnabled = true`, `isShrinkResources = true`).

## Strict Dependency Policy
- **Allowed (main):** `core-ktx`, `activity-compose`, `lifecycle-runtime-compose`, `lifecycle-viewmodel-compose`, Compose BOM (`ui`, `material3`, `material-icons-core`), `datastore-preferences`, `work-runtime-ktx`, `okhttp`, `kotlinx-serialization-json`.
- **Allowed (test):** `junit`, `kotlinx-coroutines-test`, `okhttp3:mockwebserver`.
- **Allowed (androidTest):** `androidx.test.ext:junit`, `androidx.test:runner`.
- **FORBIDDEN — never add:** Hilt, Dagger, Koin, Room, SQLite, Retrofit, Moshi, Gson, Navigation Compose, `material-icons-extended`, Firebase, Robolectric, `work-testing`, `androidx.security:security-crypto`, Tink.

## Non-Negotiable Architecture Invariants
1. **UI:** Single Activity (`MainActivity`), single vertically scrollable Material 3 screen, 2 modal bottom sheets (`HeadersBottomSheet`, `LogsBottomSheet`). Zero tabs, zero charts, zero auth/login/onboarding screens.
2. **DI:** Manual `AppContainer` in `UsageHookApp : Application()`.
3. **Pure-Kotlin Aggregator:** `usage/UsageEventAggregator.kt` MUST have **zero `android.*` imports**.
   - Half-open DST-safe windows `[atStartOfDay, nextMidnight)` clamped to `windowEnd = min(nextMidnight, now)`.
   - Per-`(packageName, className)` open activity tracking; package closes only when its open set is empty; cross-package `ACTIVITY_RESUMED` flushes other open packages.
   - `SCREEN_NON_INTERACTIVE`, `KEYGUARD_SHOWN`, `DEVICE_SHUTDOWN` close all open sessions; `DEVICE_STARTUP` clears dangling sessions without crediting time; always close remaining open sessions at `windowEnd`.
   - Exclude `"android"`, `"com.android.systemui"`, and default `CATEGORY_HOME` launcher; discard `< 1000ms` apps; `totalAppForegroundMs == apps.sumOf { it.foregroundMs }` post-filter.
4. **Retention & Watermarks:**
   - Check `UserManager.isUserUnlocked` before querying (return retryable `UserLocked` if locked/null).
   - Never emit a past `isFinal = true` day with `hadObservedData == false` (zero-overwrite protection).
   - First run syncs today only; `lastFinalizedDate` advances ONLY on `2xx` (never on errors or `TEST` pings) and resets to `null` when webhook URL changes.
   - Process-wide `Mutex` in `SyncCoordinator`; commit `lastFinalizedDate` + 20-entry delivery log in a **single atomic `dataStore.edit {}`**.
5. **Security & Secrets:**
   - Encrypt `{webhookUrl, headers}` as one JSON blob behind `CredentialCipher` (`AndroidKeystoreCipher`, AES/GCM/NoPadding, alias `"usage_hook_credentials_key"`). Set `android:allowBackup="false"`.
   - OkHttp MUST set `followRedirects(false)` and `followSslRedirects(false)`. Classify `3xx` as `PermanentFailure`.
   - Scrub configured webhook URL from error snippets (<=256 chars). Never log webhook URLs or header values.
6. **Scheduling & Manifest:**
   - Manual Sync/Test/History run in `AppContainer.applicationScope` — NEVER use `setExpedited()` or `setForeground()`.
   - App `AndroidManifest.xml` declares ONLY 3 permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `PACKAGE_USAGE_STATS`) and removes WorkManager's unused `FOREGROUND_SERVICE` + `SystemForegroundService` via `tools:node="remove"`.
   - Never declare `QUERY_ALL_PACKAGES`, `POST_NOTIFICATIONS`, or `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`.

## Standard Verification Commands
- Unit tests: `./gradlew :app:testDebugUnitTest`
- Debug & Release builds: `./gradlew :app:assembleDebug :app:assembleRelease`
- Lint: `./gradlew :app:lintDebug`
- AndroidTest compile: `./gradlew :app:compileDebugAndroidTestKotlin`