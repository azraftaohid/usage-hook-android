# Usage Hook

Minimal, client-only native Android app (`me.azraftaohid.usagehook`) that reads on-device screen-time metrics via `UsageStatsManager.queryEvents` and POSTs daily idempotent JSON snapshots to one or more user-configured HTTP/HTTPS webhooks.

## Screenshots

| Home | Webhooks | Webhook Editor | Settings |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/home.png" width="200" alt="Home tab" /> | <img src="docs/screenshots/webhooks.png" width="200" alt="Webhooks tab" /> | <img src="docs/screenshots/webhook-edit.png" width="200" alt="Webhook edit modal" /> | <img src="docs/screenshots/settings.png" width="200" alt="Settings tab" /> |

## Features & Architecture

- **4-tab adaptive Material 3 UI** (`NavigationSuiteScaffold` with `Home`, `Webhooks`, `Logs`, and `Settings`):
  - **Home:** Usage Access status banner (with Android 13+ Restricted Settings guidance), quick sync actions, global schedule status, recent delivery summary, native `Canvas` daily screen-time bar chart, and today's top-apps breakdown.
  - **Webhooks:** Manage multiple HTTP/HTTPS endpoints (display name, encrypted URL and custom headers, cleartext `http://` warning badge, independent per-webhook `lastFinalizedDate` watermarks, and per-webhook **Sync Now**, **Test**, **Backfill**, **Edit**, and **Delete** actions).
  - **Logs:** Bounded delivery history (latest 100 entries) filterable by webhook and outcome (`Success`, `RetryableFailure`, `PermanentFailure`, `UserLocked`).
  - **Settings:** Global periodic WorkManager sync schedule (interval and unmetered/Wi-Fi constraint), device label, permission shortcuts, fixed system-app exclusions info, and data maintenance actions.
- **Privacy & Security:** Webhook URLs and custom headers are encrypted as a single JSON blob using Android Keystore (`AES/GCM/NoPadding`), excluded from cloud backup and D2D transfers, and scrubbed from all error snippets and logs.

## Webhook Specification

Server-side webhook receiver documentation and machine-readable JSON Schema:
- [Webhook Request Specification](docs/webhook-spec.md)
- [Webhook Payload JSON Schema (Draft 2020-12)](docs/webhook-payload.schema.json)

## Verification

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug :app:assembleRelease
./gradlew :app:analyzeReleaseR8Config
./gradlew :app:lintDebug
./gradlew :app:compileDebugAndroidTestKotlin
```
