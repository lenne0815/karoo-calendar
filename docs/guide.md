# Installation and setup

[Back to Karoo Calendar](../README.md)

## Install

On the latest-generation Karoo, use the [Hammerhead Companion app](https://support.hammerhead.io/hc/en-us/articles/31576497036827-Companion-App-Sideloading) on iPhone or Android.

1. Update Karoo OS and the Companion app. Connect the Karoo to Wi-Fi and pair it with your phone.
2. On your phone, long-press [Download Karoo Calendar 1.0.2](https://github.com/lenne0815/karoo-calendar/releases/download/v1.0.2/karoo-calendar-1.0.2.apk) and share the link with Hammerhead Companion. You can also share the downloaded APK file.
3. Choose **Install** on the Karoo. Open **Karoo Calendar** when installation finishes.

The signed 1.0.1 APK can be upgraded in place. If you previously installed a self-built or debug APK with a different signing key, have your private links ready before uninstalling it. Uninstalling clears your settings and saved agenda.

For USB installation, download the APK, enable USB debugging and run this command from the download folder.

```bash
adb install -r karoo-calendar-1.0.2.apk
```

## Connect your calendars

1. Open [Google Calendar settings](https://calendar.google.com/calendar/u/0/r/settings) in a desktop browser. Select your calendar and find **Integrate calendar**. Copy the **Secret address in iCal format**. Treat this link like a password.
2. Connect your phone and Karoo to the same trusted Wi-Fi network. Open **Karoo Calendar** and tap **Start setup**.
3. Scan the QR code with your phone. Paste the link, give the calendar a name and optionally add a second calendar. Tap **Save to Karoo**.
4. In your Karoo ride profile, add a full-screen data page and select **Karoo Calendar > Calendar Day**.

When changing an existing setup, leave a URL blank to keep it. Use its remove checkbox to disconnect a calendar. The page never displays a saved private URL. On the Karoo itself, select Calendar 1 or Calendar 2 before saving a URL or using the remove icon.

The manual on-device input remains available as a fallback, but the intended setup path is QR plus phone paste.

<img src="images/karoo-calendar-web-setup.png" width="390" alt="Two-calendar phone setup page with empty private URL fields">

## Agenda And Cache

The app fetches each private ICS feed, normalizes events to the Karoo device timezone, and stores normalized JSON in app-private preferences. Each calendar has its own eight-day cache: today plus the next seven days. If one refresh fails, its latest cache remains visible and the other calendar can still update. Identical invitations present in both feeds are shown once with both calendar names.

Changing one calendar clears only that calendar's old cache immediately. Responses from an old request are discarded, even if it finishes after setup. Saving the same URL or renaming a calendar preserves its cache. Existing single-calendar installations retain their settings and cache as Calendar 1.

Sync is opportunistic:

- while the launcher is open, including when it returns to the foreground,
- on manual refresh,
- while the ride field is visible, checked once per minute, with automatic requests at most once every 15 minutes per calendar, including after failures.

The ride field renders cached data immediately while sync runs separately, so a slow connection does not hold up current/next-event changes. The ride sync time is the oldest successful sync among the configured calendars; the launcher shows each calendar separately.

HTTP fetches are routed through Karoo System first. On supported Karoo/Companion setups this lets the request use the phone connection when Wi-Fi is unavailable. For Google feeds, the app updates the request's date range to the local cache window to reduce the response size. Other providers' URLs remain unchanged. If the bridge rejects a response, including an oversized feed, the app falls back to direct device HTTPS and keeps showing cached data if both paths fail. Cancelling a sync does not start another fallback request.

## Privacy

- The private calendar URL is not committed or included in app resources.
- The app's own logs do not include the private calendar URL. When Companion sync is used, Karoo System receives the URL to perform the HTTP request and current Karoo OS debug logs may include request URLs.
- The private calendar URL is stored only in app-private Android preferences.
- Calendar preferences are excluded from Android cloud backups and device transfers.
- Saved sync errors contain only an error type, never exception text or calendar content.
- The local setup page is tokenized per setup session.
- The local setup server is not started automatically and is stopped outside the explicit setup flow.
- Stopping setup closes pending browser connections. Malformed requests, idle connections, and browser disconnects do not crash the app.
- The local setup page uses HTTP on the local network. Use it on a trusted network; the calendar feed itself is fetched over HTTPS.
- Calendar access is read-only.

## Ride view

All-day events have their own row. **NOW** highlights an active timed event. Otherwise the next appointment shows its start and end times. Tap the field to open the app.

- **SYNC** shows the last successful refresh.
- **STALE** means the last refresh was over 30 minutes ago.
- **CACHE** means the latest request failed and saved data is still available.
- **PARTIAL** means only one calendar has data for today.
- **NO SYNC** means no request has succeeded yet.
- **NO DATA** means the saved days no longer cover today.

## Development

Build with JDK 17 and Android SDK platform 35. The app bundles Hammerhead [karoo-ext 1.1.9](https://github.com/hammerheadnav/karoo-ext/releases/tag/1.1.9). No GitHub Packages credentials are required.

```bash
./gradlew test assembleDebug lintDebug assembleRelease
```

For the Android ride-field test, use a dedicated emulator with the debug app installed. The test uses its own preferences and sample events.

```bash
./gradlew :app:connectedDebugAndroidTest
```

Local release builds are unsigned. Published APKs are signed separately with the project's release key. Starting with 1.0.2, the APK points to the [Karoo update manifest](https://raw.githubusercontent.com/lenne0815/karoo-calendar/main/app/manifest.json). The README image is a generated device mockup based on the real ride field with fictional events.
