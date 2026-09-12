# Karoo Calendar

Karoo Calendar is a native Hammerhead Karoo app and ride-field extension for showing up to two private Google Calendars in one day agenda. It uses each calendar's private iCal/ICS URL directly. There is no Google OAuth, no Google Play Services dependency, and no cloud relay.

Current version: **1.0.0**.

## Features

- Native Android launcher app for setup, manual refresh, sync status, and today's agenda.
- Karoo graphical ride field `DATATYPE_CALENDAR_DAY` for in-ride agenda visibility.
- Ride-field agenda grouping with all-day events separated from timed current/next events.
- Private Google Calendar iCal/ICS feed support over HTTPS.
- Two calendars in one chronological agenda, with calendar names on events and a separate sync status for each feed.
- Explicit phone setup flow with a temporary local QR web page.
- Dynamic Karoo IP handling: the QR URL is generated from the current local network address.
- Server off by default: the local setup server runs only after `Start setup`, and stops after `Stop setup`, leaving the app, or saving a URL.
- Calendar sync uses Karoo's system HTTP bridge first, so supported devices can use the connected Companion app's phone internet when Wi-Fi is unavailable.
- Offline cache for today plus the next seven days.
- Recurring events, including monthly weekday rules, exclusions, and moved occurrences.
- Ride-field sync indicator:
  - `SYNC HH:mm` for a fresh cache.
  - `STALE HH:mm` when the cache is older than 30 minutes.
  - `CACHE HH:mm` when the latest refresh failed but cached data is available.
  - `NO SYNC` before the first successful refresh.
  - `PARTIAL HH:mm` if only one of the configured calendars has synced.

## Ride Field

The ride field is designed for a full-screen Karoo data page. It keeps the Karoo field header hidden and renders the agenda directly:

- all-day events appear in a compact `ALL DAY` strip above the agenda,
- the primary panel shows the currently running timed event as `NOW`,
- if no timed event is running, the primary panel shows the next timed event,
- ended timed events drop out of the ride-field preview,
- all-day events never become `NOW` and never block the current or next timed event,
- the top-right sync indicator shows when the cache was last refreshed or whether cached data is being used.

## Setup Flow

1. Open Karoo Calendar on the Karoo.
2. Tap `Start setup`.
3. Scan the QR code from a phone on the same local network.
4. Name and paste the private iCal URL for Calendar 1, then optionally Calendar 2, for example Personal and Family.
5. Submit the form. Both calendars are saved on the Karoo and the setup server stops.

When changing an existing setup, leave a URL blank to keep it. Use its remove checkbox to disconnect a calendar. The page never displays a saved private URL. On the Karoo itself, select Calendar 1 or Calendar 2 before saving a URL or using the remove icon.

The manual on-device input remains available as a fallback, but the intended setup path is QR plus phone paste.

<img src="docs/images/karoo-calendar-web-setup.png" width="390" alt="Two-calendar phone setup page with empty private URL fields">

## Agenda And Cache

![Karoo Calendar agenda cache](docs/images/karoo-calendar-agenda.png)

The app fetches each private ICS feed, normalizes events to the Karoo device timezone, and stores normalized JSON in app-private preferences. Each calendar has its own eight-day cache: today plus the next seven days. If one refresh fails, its latest cache remains visible and the other calendar can still update. Identical invitations present in both feeds are shown once with both calendar names.

Changing one calendar clears only that calendar's old cache immediately. Responses from an old request are discarded, even if it finishes after setup. Saving the same URL or renaming a calendar preserves its cache. Existing single-calendar installations retain their settings and cache as Calendar 1.

Sync is opportunistic:

- on app open when a calendar needs refreshing,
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

## Build

This project includes the Gradle wrapper.

```bash
./gradlew test assembleDebug lintDebug
```

The debug APK is generated at:

```text
app/build/outputs/apk/debug/app-debug.apk
```

Install on a connected Karoo:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell monkey -p com.lenne0815.karoocalendar -c android.intent.category.LAUNCHER 1
```

For debug builds only, the calendar URL can be seeded via an Activity extra:

```bash
adb shell am start \
  -n com.lenne0815.karoocalendar/.MainActivity \
  --es com.lenne0815.karoocalendar.DEBUG_ICS_URL "https://example.com/calendar.ics"
```

## Implementation Notes

- Current app version: `1.0.0` (`versionCode 4`).
- Package: `com.lenne0815.karoocalendar`
- Extension id: `karoo-calendar`
- Karoo field type: `DATATYPE_CALENDAR_DAY`
- Local setup port: `8787`, with a short fallback port scan if unavailable.
- The bundled `third_party/karoo-ext-lib` module is Hammerhead `karoo-ext` 1.1.8 source from the official release tarball, used to avoid requiring GitHub Packages credentials during local builds.

## Version History

### 1.0.0

- Combine two private calendars, each with its own name, cache, and sync status.
- Configure both feeds in one QR setup session, and remove or replace either one independently.
- Fixed calendar switching: clear the old cache and discard obsolete in-flight responses.
- Use ical4j recurrence expansion for monthly weekday, month-end, and yearly rules.
- Keep recurring all-day events on their local dates across daylight-saving transitions.
- Preserve coroutine cancellation and reliably reset manual refresh controls.
- Validate setup URLs, refresh outdated Google date ranges, and protect private data in saved errors and Android backups.
- Stop all setup connections when the flow ends and handle malformed or interrupted requests safely.
- Added regression tests for recurrence, cache isolation, offline fallback, cancellation, URL handling, and setup-server lifecycle.
- Keep the sync indicator below Karoo's status bar on full-screen ride pages.

### 0.1.2

- Route calendar ICS sync through Karoo System HTTP first, matching the Companion-capable pattern used by apps like Headwind.
- Keep a direct HTTPS fallback for environments where Karoo System HTTP is unavailable.

### 0.1.1

- Fixed ride-field current/next selection so all-day events are not treated as `NOW`.
- Added a separate `ALL DAY` ride-field strip above timed agenda entries.
- Kept ended timed events out of the ride-field preview.
- Added display tests covering all-day separation and timed current/next behavior.

### 0.1.0

- Initial native Karoo launcher app and graphical ride-field extension.
- Private ICS setup, QR phone setup flow, eight-day cache, and sync indicator.

## Verification

Current checks:

```bash
./gradlew test assembleDebug lintDebug assembleRelease
```

Device verification should be done on a physical Karoo with ADB screenshots, HTTP checks for the setup flow, and logcat.

Version 1.0.0 was checked with 43 unit tests in both debug and release variants, Android lint, and debug/release builds. On a physical Karoo, two private feeds synced successfully through Karoo System HTTP with Wi-Fi enabled and again with Wi-Fi disabled via the phone connection. Each feed cached eight days. QR setup was checked in desktop and mobile browsers; full-screen ride rendering was checked on the device. Failed-fetch cache retention is covered by unit tests.
