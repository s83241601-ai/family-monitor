# Android compatibility report

Both apps are native Kotlin + Jetpack Compose, `minSdk 26` (Android 8.0), `compileSdk 35`, `targetSdk 35`, built with AGP 8.7.3, Kotlin 2.0.21, Compose BOM 2024.12.01.

APK metadata verified with `aapt` and `apksigner`:
- Companion: `app.familymonitor.companion.debug`, versionName `1.0.0-debug`, minSdk 26, targetSdk 35, v2 signature verified.
- Admin: `app.familymonitor.admin.debug`, versionName `1.0.0-debug`, minSdk 26, targetSdk 35, v2 signature verified.

`targetSdk 35` is the highest stable SDK available in this build environment. Behaviors for newer Android releases were not tested on hardware.

## Version-specific behavior implemented

| Android version | API | Behavior in Family Monitor |
|---|---|---|
| 8.0–8.1 | 26–27 | Minimum supported. Notification channels used. Foreground service uses 2-argument `startForeground`. Background location is granted with fine location. |
| 9 | 28 | `FOREGROUND_SERVICE` permission; notification channel; no separate background-location permission yet. |
| 10 | 29 | `ACCESS_BACKGROUND_LOCATION` is a separate runtime permission. Onboarding requests it after foreground location. Location foreground service passes `FOREGROUND_SERVICE_TYPE_LOCATION`; screen capture service passes `mediaProjection`. Screen capture uses `MediaProjection` service APIs available since API 21. |
| 11 | 30 | In-app background-location dialog no longer offers "Allow all the time". The companion opens the app's system settings page (`ACTION_APPLICATION_DETAILS_SETTINGS`) and re-checks on resume. Package visibility rules do not require queries for the explicit intents used. |
| 12 | 31–32 | Foreground service starts from the background are restricted. The boot receiver starts location only when paired/onboarded/sharing and permissions are set; failures are swallowed and explained in the app. Screen sharing always starts from the foreground activity result. Approximate vs precise location choice is honored (fine needed for reliable tracking). |
| 13 | 33 | `POST_NOTIFICATIONS` runtime permission requested during onboarding (and in admin settings). Location/screen foreground services still run if denied, but Android may not show the notice; the UI warns. `getParcelableExtra` deprecation handled with a compatibility call. |
| 14 | 34 | `FOREGROUND_SERVICE_LOCATION` and `FOREGROUND_SERVICE_MEDIA_PROJECTION` permissions declared. Services call typed `startForeground`. For screen capture, the `mediaProjection` foreground service starts **before** `getMediaProjection()`. The device user must approve Android's screen-capture dialog for every session. |
| 15 | 35 | Target SDK 35. Android 15 restricts some foreground service types from `BOOT_COMPLETED` (data sync, camera, media playback, phone call, media projection, microphone); location is not one of the restricted types, so boot restart is attempted for location only. Screen capture is never started from boot or background. Edge-to-edge system bar padding is applied in Compose. |
| Future | 36+ | Not tested. Any future restriction on foreground services or `MediaProjection` may change behavior; the app will report errors rather than bypass controls. |

## Permissions requested

Companion:
- `INTERNET`, `ACCESS_NETWORK_STATE`
- `ACCESS_COARSE_LOCATION`, `ACCESS_FINE_LOCATION`, `ACCESS_BACKGROUND_LOCATION`
- `POST_NOTIFICATIONS` (API 33+)
- `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_LOCATION`, `FOREGROUND_SERVICE_MEDIA_PROJECTION`
- `RECEIVE_BOOT_COMPLETED`
- `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`

Admin:
- `INTERNET`, `ACCESS_NETWORK_STATE`, `POST_NOTIFICATIONS` (API 33+)

Not requested, by design: Accessibility Service, Device Administrator, root, `SYSTEM_ALERT_WINDOW`, `RECORD_AUDIO`, contacts, SMS, or hidden APIs.

## Known platform limits (not bugs that can be removed by the app)

- Android requires visible consent and indicators for screen capture; consent cannot be persisted across capture sessions.
- Android may invalidate a `MediaProjection` session at any time. The service stops and the server session ends; new sharing needs a new request and a new system dialog.
- On many manufacturer builds, aggressive battery management stops background work even with a foreground service and exemption. The app reports stale data instead of hiding it.
- The mandatory foreground-service notices are controlled by Android and cannot be hidden; if the user denies notification permission, Android may suppress them, and the app warns about that.
- Reverse proxies must allow WebSocket upgrades for realtime updates and screen relay.
