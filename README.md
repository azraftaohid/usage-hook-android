# Usage Hook

Minimal, client-only Android app (`me.azraftaohid.usagehook`) that reads on-device screen-time metrics via `UsageStatsManager.queryEvents` and POSTs daily idempotent JSON snapshots to a single user-configured HTTP webhook.

## Verification

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:assembleDebug :app:assembleRelease
./gradlew :app:lintDebug
./gradlew :app:compileDebugAndroidTestKotlin
```
