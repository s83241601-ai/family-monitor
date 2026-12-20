# Family Monitor

Unified family location monitoring with a native **Family Companion** Android app, a native **Admin** Android app, a responsive **admin web dashboard**, and a secure **Node.js backend** with live updates, alerts, and approved screen assistance.

This repository integrates ideas and protocol conventions from two AGPL-3.0 upstream projects:

- [OpenFamily](https://github.com/wheresfrank/openfamily) — self-hosted family location tracking: background foreground-service location, sharing toggle, battery guidance, OpenStreetMap tiles, and a location ingest contract.
- [RustDesk](https://github.com/rustdesk/rustdesk) — Android screen sharing lifecycle: `MediaProjection` consent, a `mediaProjection` foreground service, and immediate stop when Android invalidates the capture session.

Upstream attribution and AGPL-3.0 licensing are preserved. See [NOTICE.md](NOTICE.md) and [docs/integrations.md](docs/integrations.md).

## Repository layout

```
family-monitor/
├── companion-android/        Native Kotlin + Jetpack Compose app for the family phone
├── admin-android/            Native Kotlin + Jetpack Compose app for the administrator
├── admin-web/                Next.js + TypeScript + Tailwind + Leaflet dashboard
├── backend/                  Node.js API: auth, pairing, location, alerts, screen signaling
├── integrations/
│   ├── openfamily/           Source findings and protocol mapping
│   └── rustdesk/             MediaProjection lifecycle analysis and integration boundary
├── docs/                     Architecture, setup, security, testing, Android compatibility
├── scripts/                  Build-environment, verification, password-recovery helpers
├── artifacts/                Built debug APKs and SHA-256 checksums
├── .github/workflows/        build-companion, build-admin-android, build-all, test
├── Dockerfile                Multi-stage backend + web dashboard image
├── docker-compose.yml        Single-service deployment example
├── LICENSE                   GNU AGPL v3.0
└── NOTICE.md                 Upstream attribution
```

## What works

| Area | Status | Notes |
|---|---|---|
| Backend authentication | Implemented and tested | First-run admin setup, login, rotating refresh tokens, logout, change password. Passwords use scrypt. |
| Pairing and device authorization | Implemented and tested | Single-use 8-character codes, expiry, per-device bearer token stored hashed on the server and encrypted on the phone. Revocation blocks all access immediately. |
| Location ingest, validation, history, retention | Implemented and tested | OpenFamily-compatible field names (`ts`, `lat`, `lon`, `accuracy_meters`, `battery_pct`, `source`, ...). Buffered older points do not roll back current status. |
| Online / stale / low-battery alerts | Implemented and tested | Server maintenance job creates alerts once per event (unique dedupe key); no duplicates on repeated polls. |
| Realtime admin updates | Implemented and tested | WebSocket broadcast for device, alert and screen events. Web dashboard uses it; Android apps also poll every 4 seconds as a fallback. |
| Screen assistance | Implemented; lifecycle signaling tested, device capture not run here | Admin request → phone Accept/Decline → Android `MediaProjection` dialog → foreground service captures the screen → JPEG frames relayed over WSS to signed-in admins only. View-only, about 1.2 fps. Not RustDesk protocol/remote control. |
| Companion onboarding | Implemented; not run on a device here | One guided wizard for location, background location, notifications, pairing, battery optimization, and screen-assistance explanation. Setup state persists. |
| Companion home and settings | Implemented; not run on a device here | Status, stale detection, battery, last upload, sharing toggle, interval, retention, permission repair, unpair/pair again. |
| Admin Android | Implemented; not run on a device here | Native Compose app (not a WebView): login/setup, device list, OSMDroid map, history, screen viewing, alerts, settings, password change. |
| Admin web | Implemented; typecheck and static build pass | Login, overview, devices + pairing codes, live map, history, screen assist, alerts, account and audit log. |
| GitHub Actions | Workflows written; not yet observed running | See `.github/workflows/`. Debug APKs always build; signed release APKs build only when signing secrets exist. |

Not implemented: remote control/input (RustDesk control is intentionally out of scope), iOS apps, email password reset, push notifications when the admin app is closed, per-device speed/motion analytics, and multi-administrator sharing.

## Quick start (local)

Requirements: Node.js 24+ (uses the built-in `node:sqlite` module), npm, JDK 17, Android SDK 35 for APK builds.

```bash
# 1. Backend
cd backend
npm ci
JWT_SECRET="$(openssl rand -hex 32)" PORT=8080 DB_PATH=./data/family-monitor.sqlite npm start

# 2. Admin web dashboard (second terminal)
cd admin-web
npm ci
npm run build          # static export into admin-web/out
# The backend serves admin-web/out at http://localhost:8080/ after it is built.
# For dashboard hot reload instead: NEXT_PUBLIC_API_URL=http://localhost:8080 npm run dev
```

Open `http://localhost:8080/`, choose **First-time setup**, and create the administrator account. The setup endpoint works only while no account exists.

For a production-like deployment, see [docs/setup.md](docs/setup.md). Use HTTPS. The server refuses to start in production with a missing or weak `JWT_SECRET`.

### Android APKs

Prebuilt debug APKs are in `artifacts/` (see checksums below). They are debug-signed and labeled `-debug`; use GitHub Actions release signing for real distribution.

```bash
adb install -r artifacts/family-monitor-companion-debug.apk
adb install -r artifacts/family-monitor-admin-debug.apk
```

Or rebuild:

```bash
export JAVA_HOME=/path/to/jdk17
export ANDROID_HOME=/path/to/android-sdk
cd companion-android && ./gradlew lintDebug testDebugUnitTest assembleDebug
cd ../admin-android  && ./gradlew lintDebug testDebugUnitTest assembleDebug
```

## Device pairing and one-time setup

1. Sign in to the admin dashboard (or admin Android app) and open **Devices → Create pairing code**. The code is 8 characters, single-use, and expires in 10 minutes.
2. Install **Family Companion** on the family phone, open it, and follow the guided wizard:
   - allow location (precise recommended),
   - allow background location ("all the time" — Android 11+ opens the app settings page because Android asks for this separately),
   - allow notifications,
   - enter the server address, the pairing code, and a device name,
   - optionally allow the battery-optimization exemption,
   - read the screen-assistance explanation and finish.
3. The phone appears under **Devices** after pairing. Location sharing starts and resumes after reboot when setup is complete, sharing is enabled, and Android still grants fine + background location.
4. The family member can stop sharing at any time with the switch in **Settings**, the **Stop sharing** action on the ongoing notice, or by unpairing. These controls are always present.

The setup wizard is not a way to avoid Android's separate permission dialogs. It walks through them in one sitting and saves completed state so the family member does not need to repeat setup on each launch.

## Screen assistance: what is and is not possible

- The administrator taps **Request screen assistance**. The request is visible in the companion app; it expires after 5 minutes.
- On the phone, the family member taps **Accept**. Android then shows the system `MediaProjection` dialog. Nothing is captured if they decline. Declining or cancelling ends the request.
- After approval, a foreground service with type `mediaProjection` starts. Android shows its required ongoing notice and screen-capture indicator. Frames are sent over a WebSocket link (`wss://` when the server uses HTTPS) to the server, which relays them only to the paired administrator's authenticated sockets and does not store them.
- If the network drops, the companion retries while the approved capture session is still valid. If Android invalidates the capture session (system indicator, lock-down, user stop, or the 30-minute session limit), the service stops, ends the session on the server, and the UI explains that a new request and new Android approval are needed.
- Consent is **never** permanent or pre-approved. There is no hidden capture, no Accessibility Service, no Device Administrator, no root, and no attempt to defeat Android privacy controls.
- The transfer is a simple MJPEG-over-WebSocket relay, not the RustDesk protocol. It is view-only (no keyboard/mouse control) and runs at a low frame rate. See [docs/integrations.md](docs/integrations.md).

## Security summary

- HTTPS is required in production (terminate TLS at a reverse proxy or supply certificates at the proxy). The clients allow `http://` for local/emulator development and show no production TLS claim.
- Passwords: scrypt with per-user salt. Access tokens: short-lived HMAC-SHA256 JWT (15 minutes default). Refresh tokens: random 256-bit values, stored only as SHA-256 hashes, rotated on every refresh.
- Device tokens: random 256-bit values, stored hashed on the server, encrypted with Android Keystore-backed preferences on the phone. Device tokens are sent in `X-Device-Token`.
- Every admin query is scoped to the owning account. A second account cannot read another account's devices, history, notifications, or screen sessions.
- Rate limits apply to login/setup, pairing claims, and location ingest. JSON bodies are limited to 64 KB and validated (coordinate ranges, battery, timestamp skew, etc.). WebSocket frames are capped at 512 KB.
- Audit log records setup, login failures/success, password changes, pairing-code creation, device claims, revocation and screen lifecycle actions.
- No hardcoded credentials or committed keys. Request bodies for login are not logged.

Limitations: the admin web stores session tokens in `localStorage` (typical for a static SPA); protect the origin with HTTPS and avoid untrusted scripts. Location and screen frames are visible to the server while in transit/processing (not end-to-end encrypted). Debug APKs are debug-signed and allow cleartext traffic; use signed release builds with HTTPS for real use.

## Tests run for this delivery

| Check | Result |
|---|---|
| `cd backend && npm test` | 8 of 8 tests passed (auth, refresh rotation, password change, pairing single-use/expiry, location validation/history/ownership, maintenance dedupe, revocation, screen lifecycle incl. WebSocket streaming/reconnect/end, pending expiry). |
| `cd admin-web && npm run typecheck && npm run build` | Passed; static export generated in `admin-web/out`. |
| `cd companion-android && ./gradlew lintDebug testDebugUnitTest assembleDebug` | Passed; 5 unit tests, lint, debug APK built. |
| `cd admin-android && ./gradlew lintDebug testDebugUnitTest assembleDebug` | Passed; 3 unit tests, lint, debug APK built. |
| APK verification (`aapt dump badging`, `apksigner verify`) | Both APKs exist, `minSdk 26`, `targetSdk 35`, APK Signature Scheme v2 verified. |
| Local backend + static dashboard smoke test | `/api/health` and `/` returned 200; browser first-time setup and Overview rendered; paired API test device with location appeared as Online in the dashboard. |
| Password recovery script | Tested on a temporary database: old password rejected, new password accepted, refresh tokens revoked. |

**Not verified here:** running either app on an Android emulator or physical device, actual `MediaProjection` capture and live frames, OEM battery behavior, dashboard sections other than setup/Overview/device list, and TLS proxy deployment. See [docs/testing.md](docs/testing.md).

APK checksums at delivery time are in `artifacts/SHA256SUMS.txt`.

## Documentation

- [docs/setup.md](docs/setup.md) — install, pairing, admin setup, deployment, signing, password recovery, troubleshooting
- [docs/architecture.md](docs/architecture.md) — components, data flow, API, data model
- [docs/security.md](docs/security.md) — threat model, controls, limitations
- [docs/testing.md](docs/testing.md) — how to test, what was tested, emulator checklist
- [docs/android-compatibility.md](docs/android-compatibility.md) — Android 8–15 behavior and restrictions
- [docs/integrations.md](docs/integrations.md) — what was taken from OpenFamily and RustDesk and what was not

## Forks and upstream

- Upstream: https://github.com/wheresfrank/openfamily (branch `main`, AGPL-3.0) and https://github.com/rustdesk/rustdesk (branch `master`, AGPL-3.0)
- Forks created under the same GitHub account: `s83241601-ai/openfamily` and `s83241601-ai/rustdesk`
- Unified repository: https://github.com/s83241601-ai/family-monitor

## License

GNU Affero General Public License v3.0. See [LICENSE](LICENSE) and [NOTICE.md](NOTICE.md).
