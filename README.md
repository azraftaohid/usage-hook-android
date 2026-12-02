# Usage Hook

A lightweight, open-source Android app that reads your daily screen-time stats on-device and sends them as JSON to one or more webhook URLs.

> Need a backend? [usage-hook-receiver](https://github.com/azraftaohid/usage-hook-receiver) is a self-hosted receiver with SQLite storage and a Grafana dashboard.

## How it Works

Usage Hook doesn't track anything or stay awake in the background. Android already records your screen time (the same data behind Digital Wellbeing), and the app simply reads it when it's time to send. It only runs briefly during a sync, so it has little to no impact on battery life.

## Screenshots

| Home | Webhooks | Webhook Editor | Settings |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/home.png" width="200" alt="Home tab" /> | <img src="docs/screenshots/webhooks.png" width="200" alt="Webhooks tab" /> | <img src="docs/screenshots/webhook-edit.png" width="200" alt="Webhook edit modal" /> | <img src="docs/screenshots/settings.png" width="200" alt="Settings tab" /> |

## Features

- **Daily overview:** See today's screen time, screen-ons, unlocks, top apps, and a multi-day chart on the Home tab.
- **Multiple webhooks:** Send to as many HTTP/HTTPS endpoints as you like, each with its own name, custom headers (e.g. an API key), and on/off toggle.
- **Flexible syncing:** Sync automatically every 1, 3, 6, 12, or 24 hours (optionally Wi-Fi only), sync manually, send a test ping, or backfill recent days.
- **Delivery logs:** Browse recent results, filter by webhook or status, and view or copy the exact JSON that was sent.
- **Private by design:** No ads, analytics, or Google Play Services.

## Requirements

- **Android 10 (API 29)** or newer.
- A webhook endpoint to receive the data, such as [usage-hook-receiver](https://github.com/azraftaohid/usage-hook-receiver) hosted on your own server.

## Installation

1. Download the latest APK from [GitHub Releases](https://github.com/azraftaohid/usage-hook-android/releases).
2. Open the APK on your Android device and allow installation if prompted.

## Setup

### 1. Grant Usage Access

Usage Hook needs Android's **Usage Access** permission to read your on-device screen time.

1. Open **Usage Hook** and tap **Grant Usage Access** on the Home banner (or go to **Settings → Usage Access**).
2. Find **Usage Hook** in the list and turn the toggle on.

> **Sideloaded on Android 13 or newer?**
> Android restricts Usage Access for apps installed outside an app store. If the toggle is greyed out:
> 1. Tap **Open App Info** in Usage Hook (or open Android's app settings for Usage Hook).
> 2. Tap the **⋮** menu in the top-right corner and choose **Allow restricted settings**.
> 3. Return to **Usage Access** and turn the toggle on.

### 2. Add a Webhook

1. Go to the **Webhooks** tab and tap **Add Webhook**.
2. Enter a **Display Name** (for example, `Home Server`) and your **Webhook URL**.
   - Use the exact final URL without redirects (for example, avoid URLs that redirect `http://` to `https://` or add/remove a trailing `/`), as the app does not follow redirects.
   - `https://` is recommended. Plain `http://` is fine on trusted networks, such as your home network or a Tailscale tailnet.
3. Optionally add up to 5 **Custom HTTP Headers** (for example, `X-API-Key`).
4. Tap **Save**.

### 3. Test and Sync

1. Tap your saved webhook and choose **Send Test** to confirm your server receives the request.
2. Tap **Sync Now** (or **Sync All Now** on Home) to send today's screen-time summary.
3. Want earlier days too? Tap the webhook and choose **Backfill** to send the recent days currently kept by Android (typically 3–7 days depending on your device).

### 4. Set-up Automatic Sync (Optional)

In the **Settings** tab, you can:
- Turn **Automatic Sync** on or off and pick a sync interval (`1h` to `24h`).
- Limit background syncs to **Unmetered Network Only (Wi-Fi)**.
- Set a **Device Label** (such as `Pixel 9 Pro`) to identify the phone in your webhook payloads.

> **Tip:** If scheduled background syncs are delayed by your phone, open **App Info** from Settings and adjust **Battery Optimization** so the app can run in the background.

## Building Your Own Receiver

If you want to build or integrate a custom endpoint, see the webhook docs in this repository:

- [Webhook Request Specification](docs/webhook-spec.md)
- [Webhook Payload JSON Schema](docs/webhook-payload.schema.json)

## Building from Source

```bash
./gradlew :app:assembleRelease
./gradlew :app:testDebugUnitTest
```
