# Upstream investigation and integration notes

Both upstream repositories were verified through GitHub on 2026-12-20.

| Project | URL | Default branch | License | Latest inspected layout |
|---|---|---|---|---|
| OpenFamily | https://github.com/wheresfrank/openfamily | `main` | AGPL-3.0 | Go API + PostgreSQL/PostGIS/TimescaleDB, Flutter app (`app/`), Vite/React/Leaflet admin SPA (`web/`), Docker Compose, GitHub Actions (`apk.yml`, `test.yml`, ...) |
| RustDesk | https://github.com/rustdesk/rustdesk | `master` | AGPL-3.0 | Rust core, Flutter UI (`flutter/`), Android embedding (`flutter/android/`), CI workflows including `flutter-build.yml` |

Forks created: `https://github.com/s83241601-ai/openfamily` and `https://github.com/s83241601-ai/rustdesk`. The upstream projects were not modified. Neither repository was copied wholesale into Family Monitor.

## OpenFamily

### What OpenFamily does (verified in source)

- Go API (`github.com/wheresfrank/openfamily/backend`), chi router, JWT access/refresh tokens, Argon2id password hashes, PostgreSQL with PostGIS and TimescaleDB, ntfy/UnifiedPush for Android notifications, embedded Vite admin SPA.
- Flutter app uses a foreground-service background locator, a boot receiver, battery-optimization settings intent, and a "location sharing toggle".
- Location ingest body built in `app/lib/services/background_location_service.dart`:
  `device_id`, `ts` (ISO-8601 UTC), `lat`, `lon`, `motion_state`, `source`, optional `battery_pct`, `accuracy_meters`, `altitude_meters`, `speed_mps`, `heading_deg`.
- Device registration issues an ingest key; the key is stored hashed server-side.
- App permissions in `app/android/app/src/main/AndroidManifest.xml`: fine/coarse location, background location, notifications, foreground service, `FOREGROUND_SERVICE_LOCATION`, battery optimization request, boot completed. No Accessibility Service or Device Administrator.
- CI builds a signed APK when keystore secrets exist.

### What Family Monitor reused

- The location ingest field contract, so a future adapter can forward OpenFamily payloads with minimal mapping. Family Monitor additionally accepts `charging`, `interval_sec`, and `retention_days`.
- The permission and background-location design: foreground service with a persistent notice, boot restart only when setup is complete and permission still exists, battery-optimization guidance, and a clear sharing toggle.
- OpenStreetMap-based mapping: Leaflet in the web dashboard and OSMDroid in the admin Android app. No Google Maps key is needed.
- The idea of a separate device token for background reporting (rotated by re-pairing; stored hashed server-side).

### What Family Monitor did not reuse, and why

- **Go backend and PostgreSQL**: the build environment had no Docker daemon, no PostgreSQL and no Go toolchain; the OpenFamily backend requires Go 1.27+ and PostGIS/TimescaleDB. Family Monitor uses a self-contained Node.js 24 backend with built-in SQLite. It is not wire-compatible with the OpenFamily API and does not claim to be a drop-in replacement. The OpenFamily backend can still be run separately from its own repository; a future adapter could translate Family Monitor ingest payloads to OpenFamily's `/locations` endpoint.
- **Flutter app**: the task asks for native Kotlin + Jetpack Compose applications. The companion and admin apps are native Kotlin.
- **ntfy/UnifiedPush**: not integrated. Admin apps show in-app alerts and poll every 4 seconds; the Android admin app posts local system notifications for new alerts while its process is polling. No cloud push is required.

## RustDesk

### What RustDesk does (verified in source, `master`)

Files inspected: `flutter/android/app/src/main/AndroidManifest.xml`, `flutter/android/app/src/main/kotlin/com/carriez/flutter_hbb/MainService.kt`, `MainActivity.kt`, `PermissionRequestTransparentActivity.kt`, `flutter/android/app/build.gradle`.

- `MainService` is declared with `android:foregroundServiceType="specialUse|mediaProjection|microphone"`; manifest includes `FOREGROUND_SERVICE_MEDIA_PROJECTION` and `POST_NOTIFICATIONS`.
- Screen capture flow:
  1. The UI requests screen capture through an activity (`createScreenCaptureIntent`).
  2. The service receives the result `Intent` and calls `setMediaProjectionForegroundService(true)` so the foreground service has the `mediaProjection` type **before** calling `MediaProjectionManager.getMediaProjection(Activity.RESULT_OK, resultIntent)`.
  3. Capture uses `ImageReader` (RGBA_8888) + a virtual display (`DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR`); frames are passed to the Rust engine via FFI.
  4. A `MediaProjection.Callback` is registered. `onStop` releases capture and marks the service not ready; if recovery needs new consent, RustDesk asks Android again via an activity. Capture is never silently restarted with an invalid grant.
- RustDesk also offers input control, clipboard, file transfer and audio through its Rust engine. Those need a full Rust/Flutter build, vcpkg/native libraries and the RustDesk protocol; they are outside this assignment's authorized family-monitoring scope.

### What Family Monitor reused

- The Android permission and session lifecycle: explicit consent every session, `mediaProjection` FGS started before `getMediaProjection`, a `MediaProjection.Callback` that ends the session when Android revokes capture, and stopping the foreground service immediately on invalidation.
- The capture primitive itself: `ImageReader` + virtual display. Frames are JPEG-compressed (not RustDesk's codec pipeline).

### What Family Monitor did not reuse

- No RustDesk Rust/Flutter engine or FFI is embedded. Building and shipping the full engine was not feasible in this environment and would bring remote-control features that were not requested.
- The relay is not the RustDesk rendezvous/relay protocol and there is no WebRTC. It is a view-only MJPEG-over-WebSocket relay through the Family Monitor backend (`/api/screen/stream`). No input control, clipboard, audio or file transfer.
- No attempt was made to persist `MediaProjection` consent. Android invalidates capture sessions and always shows the capture indicator; the app stops and explains when new consent is needed.

## License and attribution

Both upstreams are AGPL-3.0. Family Monitor is also AGPL-3.0. Copyright and attribution notices are in `NOTICE.md` and `LICENSE`. Forks remain available under the account for upstream diffing or future adapter work.
