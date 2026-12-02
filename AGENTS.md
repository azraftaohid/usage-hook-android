# Usage Hook — Agent Guardrails

## Identity & Scope
- App Name: **Usage Hook**
- Application ID / Namespace / Root Package: `me.azraftaohid.usagehook`
- Purpose: Minimal, lightweight, client-only native Android app that reads on-device screen-time metrics (`UsageStatsManager.queryEvents`), shows an at-a-glance usage and sync overview, and POSTs daily idempotent JSON snapshots to **one or more user-configured HTTP/HTTPS webhooks**.
- Distribution target (v1): Sideload / GitHub Releases / F-Droid (not Google Play).

## Platform Targets & Toolchain (Pinned — Validated Nov 2026)
- `compileSdk`: API `37` with `minorApiLevel = 1` (`37.1`) using AGP 9 block DSL (`compileSdk { version = release(37) { minorApiLevel = 1 } }`) — required by Compose BOM `2026.11.01`.
- `targetSdk = 36` — **DO NOT raise `targetSdk` to 37**; Android 17 gates LAN access behind the runtime `ACCESS_LOCAL_NETWORK` permission (`NEARBY_DEVICES` group) for apps targeting 37+, whereas `targetSdk = 36` retains implicit LAN access via `INTERNET` without an extra runtime prompt.
- `minSdk = 29` — natively supports `UsageEvents.Event.ACTIVITY_RESUMED`/`ACTIVITY_PAUSED`/`ACTIVITY_STOPPED`, `event.instanceId`, `DEVICE_SHUTDOWN`/`DEVICE_STARTUP`, `KEYGUARD_SHOWN`, `SCREEN_NON_INTERACTIVE`, `UserManager.isUserUnlocked`, `AppOpsManager.unsafeCheckOpNoThrow`, and `java.time` without core library desugaring.
- **Toolchain:**
  - Android Gradle Plugin (AGP): `9.5.0` (built-in Kotlin, modern Variant DSL only, Gradle `9.6+`, JDK `17+`).
  - Kotlin: `2.4.21` (minimum `2.2+` required by Compose BOM `2026.11.01`).
  - Compose BOM: `2026.11.01` (Compose `1.13.0`, Material 3 `1.5.0`).
- **Release & F-Droid Reproducible Build Requirements:**
  - Release builds MUST enable R8 (`isMinifyEnabled = true`, `isShrinkResources = true`).
  - MUST disable Google's proprietary dependency metadata block in `android {}` so F-Droid reproducible builds succeed:
    ```kotlin
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    ```
  - Pin all plugin and dependency versions strictly (no dynamic `+` ranges) and avoid non-deterministic build-time timestamps in APK assets or resources.

## Strict Dependency Policy
- **Allowed (main):**
  - `androidx.core:core` (or `core-ktx`): `1.19.1` (Kotlin extensions merged into `core` in `1.19.0`)
  - `androidx.activity:activity-compose`: `1.13.0`
  - `androidx.lifecycle:lifecycle-runtime-compose`, `androidx.lifecycle:lifecycle-viewmodel-compose`: `2.11.1`
  - Compose BOM `2026.11.01`: `androidx.compose.ui:ui`, `androidx.compose.material3:material3`, `androidx.compose.material3:material3-adaptive-navigation-suite` (`ui-tooling-preview` / debug `ui-tooling` allowed for previews)
  - `androidx.datastore:datastore-preferences`: `1.3.0`
  - `androidx.work:work-runtime-ktx`: `2.12.0`
  - `com.squareup.okhttp3:okhttp`: `5.5.1`
  - `org.jetbrains.kotlinx:kotlinx-serialization-json`: `1.13.0`
- **Icons:** Bundle only the needed **Material Symbols as local XML Vector Drawables** in `res/drawable/` (`painterResource`). Do NOT depend on `material-icons-core` or `material-icons-extended` (frozen at `1.7.8` and no longer recommended by Google).
- **Allowed (test):**
  - `junit:junit`: `4.13.2`
  - `org.jetbrains.kotlinx:kotlinx-coroutines-test`: `1.11.0`
  - `com.squareup.okhttp3:mockwebserver3`: `5.5.1` (OkHttp 5 decoupled artifact; replaces legacy `okhttp3:mockwebserver`)
- **Allowed (androidTest):**
  - `androidx.test.ext:junit`: `1.3.0`
  - `androidx.test:runner`: `1.7.0`
- **FORBIDDEN — never add:** Hilt, Dagger, Koin, Room, SQLite, Retrofit, Moshi, Gson, Navigation Compose (`navigation-compose`), Navigation 3 (`navigation3-*`), third-party charting libraries (Vico, MPAndroidChart, YCharts, etc.), `material-icons-core`, `material-icons-extended`, Firebase, Google Play Services, Robolectric, `work-testing`, `androidx.security:security-crypto` (officially deprecated), Tink.

## Non-Negotiable Architecture Invariants

### 1. Multi-Tab Adaptive UI & Permission UX
- **Shell & Navigation:** Single Activity (`MainActivity`) hosting a **4-tab adaptive Material 3 shell** using Compose BOM's `NavigationSuiteScaffold` (`material3-adaptive-navigation-suite`) driven by a `rememberSaveable` `AppTab` enum (`HOME`, `WEBHOOKS`, `LOGS`, `SETTINGS`). Automatically adapts between a bottom `NavigationBar` on compact screens and a `NavigationRail` on medium/expanded screens with zero navigation-library overhead. Zero auth/login/onboarding screens.
- **Tab Responsibilities:**
  - **`Home`:**
    - Permission status banner when Usage Access is missing.
    - Quick actions ("Sync All Now", quick links to `Webhooks` / `Logs`) and active global sync schedule summary (enabled state, active schedule mode — custom interval or daily scheduled times, network constraint, next/last run status).
    - Recent sync history summary (latest delivery outcomes across webhooks).
    - Today's screen-time summary + top apps breakdown with native Compose progress bars, plus a recent daily screen-time bar graph (spanning available ~3–7 day `queryEvents` retention) drawn using native Compose `Canvas` (zero external charting libraries).
  - **`Webhooks`:**
    - Manage multiple configured webhooks in a clean grouped Material 3 list (name, quiet masked URL, concise delivery/watermark status, enabled switch, and top-bar **Sync All**); tapping a webhook opens a per-webhook action sheet with full details and actions (**Sync Now**, **Test**, **Backfill**, **Edit**, **Delete**). Do not display persistent `http://` warning badges on the list.
    - Create and edit a webhook (display name, URL, custom HTTP headers key/value list, enabled toggle) in a modal bottom sheet (`WebhookEditorSheet`).
  - **`Logs`:**
    - Chronological delivery history (bounded ring buffer, e.g., latest 100 entries across all webhooks) filterable by webhook and outcome (`Success`, `RetryableFailure`, `PermanentFailure`, `UserLocked`), displaying timestamp, webhook name, target date, trigger (`AUTO`, `MANUAL`, `TEST`, `BACKFILL`), HTTP status, and URL-scrubbed error snippet (`<= 256` chars), plus a clear-logs action.
    - Tapping any log entry (from `Logs` or `Home`'s recent deliveries) opens a detail bottom sheet (`DeliveryLogDetailSheet`) showing full delivery metadata and, when retained, the lazily formatted sent JSON payload with a **Copy JSON** action.
  - **`Settings`:**
    - Global background sync schedule settings (enable/disable automatic sync, mutually exclusive schedule mode — custom interval `15m–24h` with quick presets or daily scheduled times via Material 3 `TimePicker`, and network constraint e.g. any connected network vs unmetered/Wi-Fi).
    - Usage Access and App Info permission shortcuts, data maintenance actions (reset watermarks, toggle **Retain sent payloads** ON by default, clear logs & retained payloads), and app version / FOSS info.
    - Excluded apps remain fixed in v1 (`"android"`, `"com.android.systemui"`, default `CATEGORY_HOME` launcher — no user-configurable exclusion list in v1).
- **Permission Check & Sideload Restricted Settings (API 33+):**
  - Check Usage Access via `AppOpsManager.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, ...)` (do not use deprecated `checkOpNoThrow`).
  - Sideloaded APKs hit Android's *Restricted Settings* block when enabling Usage Access. When permission is missing on API 33+, surface concise inline instructions and a direct button to App Info (`ACTION_APPLICATION_DETAILS_SETTINGS`) alongside Usage Access (`ACTION_USAGE_ACCESS_SETTINGS`).
- **Cleartext HTTP Warning:** Display a clear, non-blocking inline UI warning in `WebhookEditorSheet` when creating a new `http://` webhook or changing an existing webhook's URL to `http://`. Do not show persistent `http://` warning badges on the `Webhooks` list or re-warn when editing non-URL fields of an already-saved `http://` webhook.

### 2. DI & State Management
- Manual `AppContainer` in `UsageHookApp : Application()`.
- Focused per-tab `ViewModel`s (`HomeViewModel`, `WebhooksViewModel`, `LogsViewModel`, `SettingsViewModel`) created via lightweight `ViewModelProvider.Factory` helpers backed by shared repositories and `SyncCoordinator` from `AppContainer`.

### 3. Pure-Kotlin Aggregator (`usage/UsageEventAggregator.kt`)
- MUST have **zero `android.*` imports**.
- Half-open DST-safe local windows `[atStartOfDay, nextMidnight)` clamped to `windowEnd = min(nextMidnight, now)` via `java.time.LocalDate.atStartOfDay(zoneId)`.
- Track open activities per `(packageName, instanceId)` (falling back to `(packageName, className)` only when `instanceId == 0`). Close a matching activity on `ACTIVITY_PAUSED` or `ACTIVITY_STOPPED`; a package closes only when its open set is empty.
- Cross-package `ACTIVITY_RESUMED` flushes other open packages (intentional single-focus attribution: avoids >24h split-screen double-counting and recovers from missing `ACTIVITY_PAUSED` after crashes/LMK kills).
- `SCREEN_NON_INTERACTIVE`, `KEYGUARD_SHOWN`, and `DEVICE_SHUTDOWN` close all open sessions; `DEVICE_STARTUP` clears dangling sessions without crediting time; always close remaining open sessions at `windowEnd`.
- **Midnight-crossing lookback:** Query a bounded lookback window before `windowStart` (e.g., 2 hours, or carry open state across contiguous queried days) so sessions straddling midnight are reconstructed, while clamping all credited time strictly to `[windowStart, windowEnd)`.
- Exclude `"android"`, `"com.android.systemui"`, and the resolved default `CATEGORY_HOME` launcher; discard `< 1000ms` apps; guarantee `totalAppForegroundMs == apps.sumOf { it.foregroundMs }` post-filter.
- **App Labels:** Include human-readable app labels alongside package names in the snapshot payload and Home breakdown (resolved via `PackageManager` using `<queries>`), gracefully falling back to `packageName` if unavailable/uninstalled.
- **Compute Once, Deliver Many:** During multi-webhook syncs, compute the union of needed calendar dates across all enabled webhooks and query/aggregate each date **once** via `UsageEventAggregator`, then reuse the resulting daily snapshots across target webhooks. Reuse the same aggregation pipeline to power Home's today breakdown and recent-days bar graph.

### 4. Multi-Webhook Watermarks, Retention & Fault Isolation
- Check `UserManager.isUserUnlocked` before querying (on Android 11+ / API 30+, `queryEvents()` returns `null` while locked). Return retryable `UserLocked` if locked or if `queryEvents()` returns `null`.
- Respect Android's ~3–7 day OEM-dependent raw event retention: never emit a past `isFinal = true` day with `hadObservedData == false` (zero-overwrite protection).
- **Per-Webhook Watermarks:** Each webhook has a stable `id` (UUID) and its own independent `lastFinalizedDate: LocalDate?`.
  - First sync for a newly added webhook syncs today only (historical days require explicit per-webhook **Backfill**).
  - A webhook's `lastFinalizedDate` advances ONLY on `2xx` for that webhook (never on errors or `TEST` pings), resets to `null` only for that webhook when its URL changes, and is removed when that webhook is deleted.
- **Fault Isolation:** A failure on one webhook MUST NOT prevent other enabled webhooks from syncing or advancing their watermarks. In `SyncWorker`, commit each webhook's updated `lastFinalizedDate` + log entries as it completes; return `Result.retry()` if *any* enabled webhook encountered a retryable error (so WorkManager retries only pending/failed webhooks), and return `Result.success()` if all enabled webhooks succeeded or only encountered permanent errors.
- Process-wide `Mutex` in `SyncCoordinator`; commit per-webhook `lastFinalizedDate` + bounded delivery log entries (latest 100 entries) in a **single atomic `dataStore.edit {}`** per webhook delivery pass.

### 5. Security, Secrets & Network Policy
- Encrypt all webhook credentials (`Map<webhookId, {url, headers}>`) as a **single JSON blob** behind `CredentialCipher` (`AndroidKeystoreCipher`, `AES/GCM/NoPadding`, 256-bit key, fresh random IV per encryption, alias `"usage_hook_credentials_key"`). Store non-secret metadata (`webhookId`, display `name`, `enabled`, `lastFinalizedDate`, delivery logs, global schedule config) in Preferences DataStore; NEVER store raw URLs or header values in plaintext preferences or logs.
- **Backup & D2D Transfer Hardening:** Set `android:allowBackup="false"`, `android:fullBackupContent="false"`, AND `android:dataExtractionRules="@xml/data_extraction_rules"` excluding both `datastore/` and `delivery_payloads/` from both `<cloud-backup>` and `<device-transfer>` (on Android 12+, `allowBackup="false"` alone does not prevent D2D transfer from copying ciphertext without the hardware-bound Keystore key). Catch `GeneralSecurityException` / `AEADBadTagException` on decryption failure and reset corrupted encrypted credentials gracefully instead of crash-looping.
- **Sent Payload Retention:** When `retainSentPayloads` is enabled (ON by default), store each attempted HTTP request's serialized JSON body (never URLs or custom header values) as a gzipped UTF-8 file in `filesDir/delivery_payloads/<entryId>.json.gz` via `PayloadStore`, pruned to the 100-entry log ring buffer and cleared by `clearDeliveryLogs()`. Toggling retention OFF stops new saves without deleting existing stored payloads.
- **Cleartext HTTP Policy:** Configure `android:networkSecurityConfig="@xml/network_security_config"` with `<base-config cleartextTrafficPermitted="true" />` (do NOT use deprecated `android:usesCleartextTraffic`) so `http://` webhooks work for any user-specified host; enforce the inline UI warning in `WebhookEditorSheet` when creating or switching to a non-HTTPS URL.
- OkHttp MUST set `followRedirects(false)` and `followSslRedirects(false)` to prevent header leakage and redirect-based SSRF. Classify `3xx` as `PermanentFailure`.
- Scrub **all** configured webhook URLs (host, path, and query parameters) from error snippets (`<= 256` chars). Never log webhook URLs or header values.

### 6. Scheduling & Manifest
- **Single Active Global Schedule:** At most one active WorkManager background job runs at any time, syncing all enabled webhooks on the user's configured schedule and network constraint (battery/Doze friendly and computes usage once per run):
  - **`INTERVAL` mode (`15m–24h`):** One unique `PeriodicWorkRequest` (`usage_hook_periodic_sync`, `TimeUnit.MINUTES`, `ExistingPeriodicWorkPolicy.UPDATE` when settings change). Cancels `usage_hook_scheduled_sync`.
  - **`DAILY_TIMES` mode (daily `HH:mm` slots, best-effort `~HH:mm`):** One unique self-chaining `OneTimeWorkRequest` (`usage_hook_scheduled_sync`) with `initialDelay` computed in pure Kotlin (`ScheduleCalculator`) from `ZoneId.systemDefault()`. Cancels `usage_hook_periodic_sync`. UI/receiver updates use `ExistingWorkPolicy.REPLACE`; `UsageSyncWorker` chains the next strictly future slot using `ExistingWorkPolicy.APPEND_OR_REPLACE` only when **not** returning `Result.retry()`. Reconcile missing chains on app startup (`UsageHookApp.onCreate()`).
  - **Timezone & Clock Change Handling:** Declare a non-exported static `BroadcastReceiver` (`SyncTimeChangeReceiver`, `android:exported="false"`) for `android.intent.action.TIME_SET` and `android.intent.action.TIMEZONE_CHANGED` (protected system broadcasts; requires zero extra permissions) to recalculate and reschedule `DAILY_TIMES` delays without opening the app. Never use `AlarmManager` or `SCHEDULE_EXACT_ALARM`.
- Manual Sync All and per-webhook Sync/Test/Backfill run in `AppContainer.applicationScope` — NEVER use WorkManager `setExpedited()` or `setForeground()`.
- App `AndroidManifest.xml` declares ONLY 3 permissions: `INTERNET`, `ACCESS_NETWORK_STATE`, `PACKAGE_USAGE_STATS`.
- Declare a narrow `<queries>` block with `ACTION_MAIN` + `CATEGORY_HOME` (default launcher exclusion) and `ACTION_MAIN` + `CATEGORY_LAUNCHER` (app label resolution).
- Remove WorkManager's unused foreground service and permissions via `tools:node="remove"` (`androidx.work.impl.foreground.SystemForegroundService`, `FOREGROUND_SERVICE`, and if merged by WorkManager `2.12+`, `FOREGROUND_SERVICE_DATA_SYNC` / `FOREGROUND_SERVICE_SHORT_SERVICE`). Retain WorkManager's merged `WAKE_LOCK` and `RECEIVE_BOOT_COMPLETED` so periodic sync survives reboots and Doze.
- Never declare `QUERY_ALL_PACKAGES`, `POST_NOTIFICATIONS`, `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, or `ACCESS_LOCAL_NETWORK` (while `targetSdk = 36`).

## Standard Verification Commands
- Unit tests: `./gradlew :app:testDebugUnitTest`
- Debug & Release builds: `./gradlew :app:assembleDebug :app:assembleRelease`
- R8 config analysis (AGP 9.3+): `./gradlew :app:analyzeReleaseR8Config`
- Lint: `./gradlew :app:lintDebug`
- AndroidTest compile: `./gradlew :app:compileDebugAndroidTestKotlin`
- Merged manifest audit: verify `app/build/intermediates/merged_manifest/release/processReleaseMainManifest/AndroidManifest.xml` contains no `FOREGROUND_SERVICE*` permissions or `SystemForegroundService`.
