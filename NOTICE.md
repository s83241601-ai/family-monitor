# NOTICE

Family Monitor is licensed under the GNU Affero General Public License v3.0 (AGPL-3.0). See `LICENSE`.

This project was built after inspecting these upstream projects:

1. **OpenFamily** — https://github.com/wheresfrank/openfamily
   - Default branch inspected: `main`
   - License: GNU AGPL-3.0
   - Copyright: the OpenFamily contributors
   - Fork created: https://github.com/s83241601-ai/openfamily
   - Reused: product requirements and architecture patterns (foreground-service location, boot restart, battery-optimization guidance, sharing toggle, OpenStreetMap tiles), and the location ingest field names (`ts`, `lat`, `lon`, `accuracy_meters`, `altitude_meters`, `speed_mps`, `heading_deg`, `battery_pct`, `source`).
   - The Go/PostgreSQL backend and Flutter app were not copied into Family Monitor. Family Monitor has its own Node.js backend and native Kotlin apps. See `docs/integrations.md`.

2. **RustDesk** — https://github.com/rustdesk/rustdesk
   - Default branch inspected: `master`
   - License: GNU AGPL-3.0
   - Copyright: the RustDesk contributors
   - Fork created: https://github.com/s83241601-ai/rustdesk
   - Reused: Android screen-sharing lifecycle pattern verified in `flutter/android/app/src/main/kotlin/com/carriez/flutter_hbb/MainService.kt` and `MainActivity.kt` — explicit `MediaProjection` consent, foreground service type `mediaProjection`, `MediaProjection.Callback.onStop()` handling, and immediate stop of capture when Android invalidates the session.
   - RustDesk code and its Rust/Flutter engine are not linked into Family Monitor. Screen assistance is an independent view-only Kotlin implementation. See `docs/integrations.md`.

All trademarks and copyrights remain with their respective owners. Family Monitor is not affiliated with or endorsed by the OpenFamily or RustDesk projects.
