# RustDesk integration notes

- Upstream: https://github.com/rustdesk/rustdesk (branch `master`, AGPL-3.0)
- Fork: https://github.com/s83241601-ai/rustdesk
- Full notes: [../../docs/integrations.md](../../docs/integrations.md)

## What was studied

RustDesk's Android embedding in `flutter/android/app/src/main/kotlin/com/carriez/flutter_hbb/`:

- `MainService.kt` declares foreground service types `specialUse|mediaProjection|microphone`.
- A screen-capture grant is requested through an activity; the result intent is passed to the service.
- The service switches to a `mediaProjection` foreground service **before** calling `MediaProjectionManager.getMediaProjection()`.
- Capture uses `ImageReader` + a virtual display, with a `MediaProjection.Callback` whose `onStop` stops capture and marks the engine not ready for capture.

## What Family Monitor implements

`companion-android/.../ScreenShareService.kt` follows that lifecycle in native Kotlin:

1. Device accepts an admin request in the app.
2. `MainActivity` launches Android's screen-capture consent dialog.
3. On `RESULT_OK`, the foreground service starts with type `mediaProjection`, then obtains `MediaProjection` and registers a callback.
4. The screen is mirrored into an `ImageReader`; JPEG frames are sent over `wss://.../api/screen/stream`.
5. When the service stops, the user stops from the ongoing notice, Android calls `onStop`, or the 30-minute limit is reached, capture stops immediately and the server session ends. New capture needs a new request and new Android consent.

## What is not included

RustDesk's Rust engine, Flutter UI, codec, rendezvous/relay protocol, WebRTC, input control, clipboard, audio and file transfer are **not** embedded. Family Monitor's screen assistance is view-only, low frame rate, and relayed through its own backend. No upstream RustDesk code is copied; attribution is in `NOTICE.md` and `LICENSE`.
