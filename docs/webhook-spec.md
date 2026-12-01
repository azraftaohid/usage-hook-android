# Usage Hook Webhook Specification

- **Schema Version:** `1`
- **Client Application:** Usage Hook (`me.azraftaohid.usagehook`)
- **Machine-Readable Schema:** [`webhook-payload.schema.json`](./webhook-payload.schema.json)

This specification defines the exact HTTP requests sent by the **Usage Hook** Android client to user-configured webhook endpoints. Server-side receivers implementing this contract can safely ingest daily Android screen-time snapshots from one or more devices.

---

## 1. Transport & HTTP Contract

### 1.1 Request Line & Endpoint Requirements
- **Method:** `POST`
- **URL:** Any user-configured `https://` or `http://` URL (including custom ports, paths, query parameters, IPv4/IPv6 literals, and LAN/VPN hosts).
- **Protocol:** HTTP/2 (over TLS ALPN) or HTTP/1.1 (`Connection: Keep-Alive`) via OkHttp.
- **Request Body Encoding:** Compact (non-pretty-printed) UTF-8 JSON. The request body is **not** compressed.
- **Redirects:** **Strictly disabled** (`followRedirects = false`, `followSslRedirects = false`).
  - Any `3xx` response is treated as a **permanent failure**; the client will never follow `Location` headers or forward custom headers to another URL.
  - Reverse proxies (Nginx, Caddy, Traefik, Cloudflare, etc.) MUST serve the configured URL directly without `http -> https` redirects or trailing-slash redirects.

### 1.2 Client Timeouts
| Timeout | Duration |
| :--- | :--- |
| Connect | `10s` |
| Write | `15s` |
| Read | `15s` |
| Overall Call | `30s` |

Receivers should acknowledge valid requests well within `15s` (ideally `< 1–2s`, or accept asynchronously with `202 Accepted`).

### 1.3 HTTP Headers

#### Standard Request Headers
Sent on every webhook request:

| Header | Value | Notes |
| :--- | :--- | :--- |
| `Content-Type` | `application/json; charset=utf-8` | Reserved; cannot be overridden by user custom headers. |
| `Accept` | `application/json` | Default value (can be overridden by a user custom header). |
| `User-Agent` | `UsageHook/<appVersion>` | e.g., `UsageHook/1.0.0` (can be overridden by a user custom header). |
| `X-UsageHook-Delivery-Id` | `<uuid>` | Fresh random UUID v4 per HTTP request attempt. Always matches the JSON body's `syncId`. Reserved; cannot be overridden. |
| `Host`, `Content-Length`, `Connection`, `Accept-Encoding` | Standard OkHttp transport headers | `Accept-Encoding: gzip` is sent automatically for responses. |

#### User-Configured Custom Headers
Users may attach up to **5** unique (case-insensitive) custom headers per webhook (commonly `Authorization` or `X-API-Key`):
- **Name constraints:** `1..128` characters matching RFC 9110 token characters (`^[!#$%&'*+\-.^_`|~0-9A-Za-z]+$`).
- **Value constraints:** `1..4096` characters; no CR, LF, NUL, or ASCII control characters (except horizontal tab `\t`). Leading/trailing whitespace is trimmed.
- **Reserved headers (blocked by client):** `host`, `content-length`, `content-type`, `transfer-encoding`, `connection`, `x-usagehook-delivery-id`.

#### Example HTTP Request Headers
```http
POST /ingest/usage HTTP/1.1
Host: hooks.example.com
Accept: application/json
User-Agent: UsageHook/1.0.0
X-UsageHook-Delivery-Id: 3b9b63d7-437a-461f-98fe-9fe6a91ec6c8
Content-Type: application/json; charset=utf-8
Content-Length: 14837
Authorization: Bearer <user-configured-token>
Connection: Keep-Alive
Accept-Encoding: gzip
```

---

## 2. Serialization & Timestamp Formatting

### 2.1 JSON Serialization Rules
The client serializes payloads with `kotlinx.serialization.json.Json` (`encodeDefaults = true`, `explicitNulls = false`):
- All fields defined for an event type are **always emitted** (including fields with default values such as `schemaVersion`, `event`, `trigger`, and `dataSource`).
- No fields are nullable in schema version `1`.

### 2.2 Timestamp & Date Formats (Important Parsing Note)
- **Calendar Dates (`days[].date`):** ISO-8601 local date `YYYY-MM-DD` (e.g., `"2026-11-29"`), interpreted in the payload's top-level `timezone`.
- **Offset Timestamps (`sentAt`, `windowStart`, `windowEnd`, `lastUsedAt`):** Formatted via Java's `OffsetDateTime.ofInstant(Instant.ofEpochMilli(epochMs), zoneId).toString()`.

> **Critical Receiver Parsing Note:** `java.time.OffsetDateTime.toString()` uses shortest-form ISO-8601 output:
> - **Seconds are omitted** when both seconds and milliseconds are zero: e.g., `"2026-11-29T00:00+06:00"` (common for `windowStart` and finalized `windowEnd`).
> - **Fractional milliseconds are included only when non-zero**: e.g., `"2026-11-29T23:28:32.230+06:00"` vs `"2026-11-29T23:28:32+06:00"`.
> - **UTC offsets are rendered as `Z`** instead of `+00:00`: e.g., `"2026-11-29T00:00Z"`.
>
> Strict RFC 3339 parsers that require `:SS` will reject `"2026-11-29T00:00+06:00"`. Receivers MUST use an ISO-8601 parser that accepts optional `:SS`, optional fractional seconds, and both `Z` and `±HH:MM` offsets.

---

## 3. Event Types & Payload Schemas

All requests share a common envelope (`schemaVersion`, `event`, `syncId`, `trigger`, `sentAt`, `device`) and are routed to the same configured webhook URL. Receivers MUST dispatch on `event`:

| `event` | Purpose | Contains `timezone` & `days`? |
| :--- | :--- | :--- |
| `"usage_hook.sync"` | Daily screen-time snapshot delivery (1–7 days per batch) | Yes |
| `"usage_hook.test"` | Connectivity and auth test ping triggered by user | No |

---

### 3.1 Common Object: `device`

| Field | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `id` | `string` | UUID v4, non-empty | Persistent app-installation-scoped random UUID generated on first launch. Survives app updates; resets if app data is cleared or the app is uninstalled. Contains no hardware identifiers. |
| `label` | `string` | Non-blank UTF-8 string | User-editable display label configured in Settings (defaults to `Build.MODEL`, fallback `"Android Device"`). Mutable over time; do **not** use as a primary key. |
| `androidSdk` | `integer` | `>= 29` | Android API level (`Build.VERSION.SDK_INT`, e.g., `36`, `37`). |
| `appVersion` | `string` | Non-empty string | Client version string (`BuildConfig.VERSION_NAME`, e.g., `"1.0.0"`). |

---

### 3.2 Event: `usage_hook.sync`

Delivers a chronological batch of daily screen-time snapshots for a single device.

#### Top-Level Fields
| Field | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `schemaVersion` | `integer` | `1` | Payload contract version. |
| `event` | `string` | `"usage_hook.sync"` | Event type discriminator. |
| `syncId` | `string` | UUID v4 | Unique delivery attempt ID. Identical to `X-UsageHook-Delivery-Id`. |
| `trigger` | `string` | `"AUTO"` \| `"MANUAL"` \| `"BACKFILL"` | What initiated the sync (see Section 4). |
| `sentAt` | `string` | ISO-8601 offset datetime | Wall-clock time when this batch request was created, rendered in `timezone`. |
| `device` | `object` | Required (`DevicePayload`) | Device identity and environment metadata. |
| `timezone` | `string` | IANA TZ ID | Device system time zone at sync time (e.g., `"Asia/Dhaka"`, `"America/Los_Angeles"`, `"UTC"`). |
| `days` | `array<DayUsagePayload>` | `0..7` items (`1..7` in practice) | Daily usage snapshots ordered chronologically ascending by `date`. Maximum `7` days per HTTP request. The client always includes the current day (partial, `isFinal: false`), so a delivered sync normally carries at least one day. |

#### `days[]` (`DayUsagePayload`)
| Field | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `date` | `string` | `YYYY-MM-DD` | Local calendar date in `timezone`. Unique within `days[]`. |
| `windowStart` | `string` | ISO-8601 offset datetime | Inclusive lower bound `[windowStart, windowEnd)` — local midnight of `date` in `timezone` (DST-safe). |
| `windowEnd` | `string` | ISO-8601 offset datetime | Exclusive upper bound. When `isFinal: true`, equals local midnight of `date + 1 day` (may span 23h or 25h on DST transitions). When `isFinal: false`, equals `min(nextMidnight, now)`. |
| `isFinal` | `boolean` | `true` \| `false` | `true` for completed past local days (`date < today` and `nextMidnight <= now`). `false` for the current in-progress local day (`today`). |
| `totalScreenOnMs` | `integer` (int64) | `>= 0` | Total milliseconds the screen was interactive in `[windowStart, windowEnd)`. **Always `0` when `dataSource == "daily_stats"`.** |
| `totalAppForegroundMs` | `integer` (int64) | `>= 0` | Sum of `apps[].foregroundMs`. Guaranteed to equal `sum(app.foregroundMs)` post-filtering. |
| `screenOnCount` | `integer` (int32) | `>= 0` | Number of `SCREEN_INTERACTIVE` events inside `[windowStart, windowEnd)`. **Always `0` when `dataSource == "daily_stats"`.** |
| `unlockCount` | `integer` (int32) | `>= 0` | Number of `KEYGUARD_HIDDEN` events inside `[windowStart, windowEnd)`. **Always `0` when `dataSource == "daily_stats"`.** |
| `apps` | `array<AppUsagePayload>` | `>= 0` items | Per-package usage breakdown, sorted by `foregroundMs DESC`, then `packageName ASC`. May be empty (`[]`) on a partial day with no qualifying app usage yet. |
| `dataSource` | `string` | `"events"` \| `"daily_stats"` | Underlying Android `UsageStatsManager` source used to construct this day (see Section 3.2.1). |

#### `days[].apps[]` (`AppUsagePayload`)
| Field | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `packageName` | `string` | Non-empty | Android application package name (e.g., `"com.google.android.youtube"`). Unique within a day's `apps[]`. |
| `appName` | `string` | Non-empty | Human-readable label resolved via `PackageManager` at sync time. Falls back to `packageName` if uninstalled, blank, or not visible. |
| `foregroundMs` | `integer` (int64) | `>= 1000` | Foreground duration in milliseconds within the day window. Apps with `< 1000ms` are filtered out. |
| `launchCount` | `integer` (int32) | `>= 0` | Number of distinct foreground sessions started inside `[windowStart, windowEnd)`. May be `0` under `"events"` if a session began before midnight and continued into the day without restarting. **Always `0` when `dataSource == "daily_stats"`.** |
| `lastUsedAt` | `string` | ISO-8601 offset datetime | Timestamp of the end of the package's last observed foreground interval in `[windowStart, windowEnd]`, formatted in `timezone`. |
| `isLaunchable` | `boolean` | `true` \| `false` | Whether the package currently exposes a `MAIN`/`LAUNCHER` activity at sync time (`false` for system utilities such as Digital Wellbeing, Permission Controller, Play Services, or uninstalled packages). |

#### 3.2.1 Data Source Semantics (`"events"` vs `"daily_stats"`)
Android retains fine-grained raw events (`UsageStatsManager.queryEvents`) for roughly 3–7+ days (OEM-dependent) and retains coarse daily buckets (`UsageStatsManager.INTERVAL_DAILY`) much longer (up to ~365 days depending on OEM):

| Aspect | `"events"` | `"daily_stats"` |
| :--- | :--- | :--- |
| Android API | `queryEvents()` | `queryUsageStats(INTERVAL_DAILY, ...)` |
| When used | Always for `today` (`isFinal: false`) and any past day with retained raw events. | Fallback **only** for finalized past days (`isFinal: true`) whose raw events were pruned by Android (primarily seen during `BACKFILL` or long offline catch-ups). |
| `isFinal` | `false` (today) or `true` (past) | Always `true` |
| `totalScreenOnMs`, `screenOnCount`, `unlockCount` | Populated from system events | Always `0` |
| `apps[].launchCount` | Populated from session starts | Always `0` |
| `apps[].foregroundMs` | Exact single-focus attribution clamped to `[windowStart, windowEnd)` | Sum of coarse daily buckets mapped to the local date with maximum time overlap (may slightly cross local midnight on OEM/UTC buckets) |
| `apps[].lastUsedAt` | Exact end of last foreground interval | Clamped to `[windowStart, windowEnd]` (falls back to bucket end if OS reports `0`) |

#### 3.2.2 Aggregation Invariants & Exclusions
- **Excluded packages:** `"android"`, `"com.android.systemui"`, and the device's default `CATEGORY_HOME` launcher package are always excluded from `apps[]` and `totalAppForegroundMs`.
- **Noise threshold:** Any package with `foregroundMs < 1000` (1 second) is discarded before computing `totalAppForegroundMs`.
- **Exact sum invariant:** `day.totalAppForegroundMs == sum(app.foregroundMs for app in day.apps)`.
- **Single-focus attribution (`"events"`):** Only one app package is credited at any instant (a new `ACTIVITY_RESUMED` flushes other open packages), preventing split-screen double-counting beyond 24h and recovering from missing `ACTIVITY_PAUSED` events.
- **Screen-on vs. foreground:** Under `"events"`, `totalScreenOnMs` typically exceeds `totalAppForegroundMs` (because launcher, lockscreen, system UI, and `< 1s` app flashes count toward screen-on time but not `apps[]`).

---

### 3.3 Event: `usage_hook.test`

Sent when the user taps **Test** for a specific webhook. Does not require Usage Access permission, does not query `UsageStatsManager`, and never modifies the webhook's watermark.

| Field | Type | Constraints | Description |
| :--- | :--- | :--- | :--- |
| `schemaVersion` | `integer` | `1` | Payload contract version. |
| `event` | `string` | `"usage_hook.test"` | Event type discriminator. |
| `syncId` | `string` | UUID v4 | Unique delivery attempt ID. Identical to `X-UsageHook-Delivery-Id`. |
| `trigger` | `string` | `"TEST"` | Always `"TEST"`. |
| `sentAt` | `string` | ISO-8601 offset datetime | Wall-clock time when the test request was sent, in the device's system timezone. |
| `device` | `object` | Required (`DevicePayload`) | Device identity and environment metadata. |

> `timezone` and `days` are **not present** in `usage_hook.test`.

---

## 4. Delivery Lifecycle, Batching & Triggers

### 4.1 Triggers
| `trigger` | Initiated By | Days Included |
| :--- | :--- | :--- |
| `"AUTO"` | Periodic WorkManager job (`1h`, `3h`, `6h`, `12h`, or `24h` interval; optionally Wi-Fi/unmetered only) | Unfinalized past days after webhook's `lastFinalizedDate` (with observed data) + `today` (`isFinal: false`). First sync sends `today` only. |
| `"MANUAL"` | User taps **Sync All Now** or per-webhook **Sync Now** | Same date selection rules as `"AUTO"`. May be invoked repeatedly within seconds. |
| `"BACKFILL"` | User taps per-webhook **Backfill** | Probes OS retention up to `365` past days; sends all retained past days that have observed data (`"events"` preferred, `"daily_stats"` fallback) + `today` (`isFinal: false`). |
| `"TEST"` | User taps per-webhook **Test** | Sends `usage_hook.test` (no `days`). |

### 4.2 Batching & Ordering
- Days for a webhook are sorted chronologically ascending (`oldest -> newest`) and chunked into **sequential** HTTP requests of at most **`7` days per request** (`MAX_DAYS_PER_PAYLOAD = 7`).
- Each batch gets its own fresh `syncId` (`X-UsageHook-Delivery-Id`) and `sentAt`.
- After each batch receives `2xx`, the client atomically persists that batch's `lastFinalizedDate` watermark before sending the next batch.
- If a batch fails, remaining batches for that webhook stop immediately so the watermark stays contiguous. Other configured webhooks continue independently.

### 4.3 Watermark & Zero-Overwrite Protection
- Each configured webhook maintains its own independent `lastFinalizedDate` watermark.
- **First sync for a new webhook (`lastFinalizedDate == null`):** Sends `today` (`isFinal: false`) only (`BACKFILL` is the exception: it ignores the watermark and replays all retained history). On `2xx`, `lastFinalizedDate` is set to `yesterday` (`today - 1 day`) so subsequent days catch up automatically without unexpectedly pushing historical data unless the user requests `BACKFILL`.
- **Past days without data are omitted:** A completed past day (`isFinal: true`) with no observed data (pruned by OS or device powered off all day) is **omitted** from `days[]`. Date gaps between delivered snapshots are expected and normal.
- **Repeated partial snapshots for `today`:** Throughout the day, `today` is sent repeatedly with `isFinal: false` and an advancing `windowEnd` until midnight passes and a subsequent sync finalizes it with `isFinal: true`.
- **Watermark resets:** Editing a webhook's URL resets that webhook's `lastFinalizedDate` to `null`. Users can also reset all watermarks from Settings.

---

## 5. HTTP Response Contract & Client Retry Behavior

### 5.1 Status Code Classification
| HTTP Status / Condition | Client Classification | Watermark Updated? | Automatic Retry (`AUTO` only) |
| :--- | :--- | :--- | :--- |
| `200..299` (`2xx`) | **Success** | Yes (for `usage_hook.sync`) | No |
| `300..399` (`3xx`) | **Permanent Failure** (redirects disabled) | No | No |
| `408`, `429`, `500..599` | **Retryable Failure** | No | Yes (WorkManager exponential backoff) |
| Other `4xx` (`400`, `401`, `403`, `404`, `405`, `413`, `415`, `422`, etc.) | **Permanent Failure** | No | No |
| DNS / connect / timeout / TLS / network I/O error | **Retryable Failure** | No | Yes (WorkManager exponential backoff) |

> **Deferred runs (no HTTP request is sent):** If the device is still locked at read time (`UsageStatsManager.queryEvents()` / `queryUsageStats()` return `null`, typically before first unlock after boot), the client sends **no request at all**, leaves every watermark untouched, and records a `UserLocked` log entry. If Usage Access has been revoked, no request is sent either: manual runs record a `PermanentFailure` entry, while `AUTO` runs skip quietly. `UserLocked` sets `shouldRetry`, so an `AUTO` run returns `Result.retry()` and WorkManager retries with the backoff above; a missing permission does not retry.

### 5.2 Retry Schedule & Response Bodies
- **WorkManager retry policy (`AUTO` only):** Exponential backoff starting at `15 minutes`, up to `3` retries per scheduled run (`runAttemptCount < 3`, i.e., up to 4 total attempts). Retried requests generate a **new** `syncId` / `X-UsageHook-Delivery-Id`.
- **`MANUAL`, `BACKFILL`, and `TEST`:** Never automatically retried by the client; failures are surfaced in the UI and Logs tab.
- **OkHttp transport-level retry note:** For `408 Request Timeout` (without `Retry-After`) or `503 Service Unavailable` (with `Retry-After: 0`), OkHttp's internal interceptor may perform an immediate retry reusing the **same** `X-UsageHook-Delivery-Id`.
- **Success response body:** Ignored by the client. Returning `200 OK` (e.g., `{"ok":true}`), `202 Accepted`, or `204 No Content` are all equally valid.
- **Error response body:** The client reads up to `2048` bytes of any non-`2xx` response, but only `4xx`/`5xx` bodies are surfaced: the client collapses whitespace, scrubs all configured webhook URLs/hosts/paths/queries/userinfo, truncates to `256` characters, and records the snippet in the in-app Logs tab. For `3xx` responses the body is discarded and a fixed `Unexpected redirect (HTTP <code>) — update webhook URL to the final endpoint` message is logged instead. Returning a concise, non-sensitive error message on `4xx`/`5xx` aids user troubleshooting.

---

## 6. Payload Examples

### 6.1 `usage_hook.sync` — Partial Current Day (`MANUAL`, `isFinal: false`)
```json
{
  "schemaVersion": 1,
  "event": "usage_hook.sync",
  "syncId": "580de7b6-7d86-4af4-bc6b-4005fda7d189",
  "trigger": "MANUAL",
  "sentAt": "2026-12-01T21:33:42.824+06:00",
  "device": {
    "id": "7ac7d348-ab68-4240-a7ae-d0311df64fca",
    "label": "atlas-4",
    "androidSdk": 37,
    "appVersion": "1.0.0"
  },
  "timezone": "Asia/Dhaka",
  "days": [
    {
      "date": "2026-12-01",
      "windowStart": "2026-12-01T00:00+06:00",
      "windowEnd": "2026-12-01T21:33:42.791+06:00",
      "isFinal": false,
      "totalScreenOnMs": 12489841,
      "totalAppForegroundMs": 10289646,
      "screenOnCount": 83,
      "unlockCount": 60,
      "apps": [
        {
          "packageName": "com.google.android.youtube",
          "appName": "YouTube",
          "foregroundMs": 2602912,
          "launchCount": 6,
          "lastUsedAt": "2026-12-01T20:22:42.502+06:00",
          "isLaunchable": true
        },
        {
          "packageName": "com.google.android.apps.wellbeing",
          "appName": "Digital Wellbeing",
          "foregroundMs": 159781,
          "launchCount": 17,
          "lastUsedAt": "2026-12-01T20:15:30.899+06:00",
          "isLaunchable": false
        },
        {
          "packageName": "com.google.android.markup",
          "appName": "com.google.android.markup",
          "foregroundMs": 2540,
          "launchCount": 1,
          "lastUsedAt": "2026-12-01T13:11:56.980+06:00",
          "isLaunchable": false
        }
      ],
      "dataSource": "events"
    }
  ]
}
```
*(Note: `apps` above is trimmed for readability; in actual payloads `totalAppForegroundMs` always equals the exact sum of all `apps[].foregroundMs`.)*

### 6.2 `usage_hook.sync` — Finalized Past Day (`BACKFILL`, `isFinal: true`, `events` + `daily_stats` batch)
```json
{
  "schemaVersion": 1,
  "event": "usage_hook.sync",
  "syncId": "3b9b63d7-437a-461f-98fe-9fe6a91ec6c8",
  "trigger": "BACKFILL",
  "sentAt": "2026-12-01T21:34:53.173+06:00",
  "device": {
    "id": "7ac7d348-ab68-4240-a7ae-d0311df64fca",
    "label": "atlas-4",
    "androidSdk": 37,
    "appVersion": "1.0.0"
  },
  "timezone": "Asia/Dhaka",
  "days": [
    {
      "date": "2026-11-20",
      "windowStart": "2026-11-20T00:00+06:00",
      "windowEnd": "2026-11-21T00:00+06:00",
      "isFinal": true,
      "totalScreenOnMs": 0,
      "totalAppForegroundMs": 3600000,
      "screenOnCount": 0,
      "unlockCount": 0,
      "apps": [
        {
          "packageName": "com.google.android.youtube",
          "appName": "YouTube",
          "foregroundMs": 3600000,
          "launchCount": 0,
          "lastUsedAt": "2026-11-20T22:15:00+06:00",
          "isLaunchable": true
        }
      ],
      "dataSource": "daily_stats"
    },
    {
      "date": "2026-11-29",
      "windowStart": "2026-11-29T00:00+06:00",
      "windowEnd": "2026-11-30T00:00+06:00",
      "isFinal": true,
      "totalScreenOnMs": 14591971,
      "totalAppForegroundMs": 8162762,
      "screenOnCount": 66,
      "unlockCount": 43,
      "apps": [
        {
          "packageName": "com.google.android.youtube",
          "appName": "YouTube",
          "foregroundMs": 5056809,
          "launchCount": 9,
          "lastUsedAt": "2026-11-29T23:28:32.230+06:00",
          "isLaunchable": true
        },
        {
          "packageName": "com.reddit.frontpage",
          "appName": "Reddit",
          "foregroundMs": 3105953,
          "launchCount": 24,
          "lastUsedAt": "2026-11-29T22:21:16.692+06:00",
          "isLaunchable": true
        }
      ],
      "dataSource": "events"
    }
  ]
}
```

### 6.3 `usage_hook.test` — Test Ping
```json
{
  "schemaVersion": 1,
  "event": "usage_hook.test",
  "syncId": "9f2c1b4a-8c3d-4e51-a210-6c0d8e4b2f11",
  "trigger": "TEST",
  "sentAt": "2026-12-01T21:35:00.120+06:00",
  "device": {
    "id": "7ac7d348-ab68-4240-a7ae-d0311df64fca",
    "label": "atlas-4",
    "androidSdk": 37,
    "appVersion": "1.0.0"
  }
}
```

---

## 7. Server-Side Receiver Implementation Guide

### 7.1 Idempotency & Upsert Precedence
Usage Hook is designed around **idempotent day-level snapshots**, not append-only deltas:

1. **Primary Key:** Upsert daily records on `(device.id, day.date)`.
2. **Full-Day Replacement:** Each `day` object is a complete snapshot for that local calendar date. When updating an existing `(device.id, day.date)` record, replace its `apps[]` list atomically (do **not** add incoming `foregroundMs` to previously stored values).
3. **Recommended Conflict / Merge Rules for `(device.id, day.date)`:**
   - **Never downgrade `dataSource`:** If the stored snapshot already has `dataSource == "events"` and `isFinal == true`, ignore an incoming `dataSource == "daily_stats"` snapshot for that date (which lacks screen-on, unlock, and launch counts and can arrive later during a `BACKFILL` after Android prunes raw events).
   - **Protect finalized days from stale partials:** If the stored snapshot has `isFinal == true`, do not overwrite it with an incoming `isFinal == false` snapshot.
   - **Advance partial days monotonically:** If both stored and incoming have `isFinal == false`, overwrite when incoming `windowEnd >= stored.windowEnd` (or `sentAt >= stored.sentAt`).
   - **Allow upgrades:** Always allow `isFinal: false -> isFinal: true` and `daily_stats -> events`.
4. **Delivery Deduplication (Optional):** `X-UsageHook-Delivery-Id` (`syncId`) uniquely identifies a single HTTP request attempt and can be logged for tracing or short-lived deduplication (e.g., against OkHttp transport retries). Do not reject different `syncId`s for the same `date`.

### 7.2 Handling `usage_hook.test` & Empty Batches
- For `event == "usage_hook.test"`: authenticate the request, optionally record the device/connectivity check, and return `200 OK` or `204 No Content`. Do not insert usage rows.
- For `event == "usage_hook.sync"` with `days: []` (permitted by the schema and handled defensively by the client): treat as a valid no-op and return `2xx`.

### 7.3 Devices, Timezones & DST
- **Device identity:** Always key devices by `device.id` (UUID). Update `device.label`, `device.androidSdk`, and `device.appVersion` as mutable metadata on each sync.
- **Timezone travel:** Persist `timezone`, `windowStart`, and `windowEnd` alongside `date`. If a user travels across timezones, `timezone` and timestamp offsets may change between syncs.
- **DST transitions:** Do not assume `windowEnd - windowStart == 86,400,000ms` for finalized days; spring-forward days are 23h and fall-back days are 25h.

### 7.4 Authentication, Networking & Forward Compatibility
- **Auth:** Authenticate via a user-configured custom header (e.g., `Authorization: Bearer ...` or `X-API-Key`) or a secret path/query token. Return `401 Unauthorized` or `403 Forbidden` on auth failure (client treats both as permanent failures and stops retrying).
- **No Redirects:** Ensure your ingress/reverse proxy does not respond with `301`/`302`/`307`/`308`.
- **Payload Size:** Typical 1-day payloads are `~2–15 KB`; a 7-day batch is typically `~15–120 KB`. Ensure server body limits comfortably allow at least `1 MB`.
- **Forward Compatibility:** Verify `schemaVersion == 1`, but ignore unknown additive JSON fields rather than failing strict deserialization. Reject unsupported major `schemaVersion` values with `400` or `422`.
