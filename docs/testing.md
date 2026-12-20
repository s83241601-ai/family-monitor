# Testing

## Automated checks in this delivery

All commands below were run on the delivery machine (Ubuntu 24.04, Node 24.22, JDK 17, Android SDK platform 35, build-tools 35.0.0).

| Check | Command | Result |
|---|---|---|
| Backend tests | `cd backend && npm test` | **Pass** — 8 tests, 0 failures |
| Web typecheck | `cd admin-web && npm run typecheck` | **Pass** |
| Web static build | `cd admin-web && npm run build` | **Pass** — static export in `admin-web/out` |
| Companion tests + debug APK | `cd companion-android && ./gradlew testDebugUnitTest assembleDebug` | **Pass** — 5 unit tests (LogicTest), APK at `app/build/outputs/apk/debug/app-debug.apk` |
| Companion lint | `cd companion-android && ./gradlew lintDebug` | **Pass** |
| Admin tests + debug APK | `cd admin-android && ./gradlew testDebugUnitTest assembleDebug` | **Pass** — 3 unit tests (AdminLogicTest), APK at `app/build/outputs/apk/debug/app-debug.apk` |
| Admin lint | `cd admin-android && ./gradlew lintDebug` | **Pass** |
| APK metadata/signature | `aapt dump badging`, `apksigner verify --verbose` | **Pass** — minSdk 26, targetSdk 35, v2 signature verified, debug package IDs correct |
| Local backend + static dashboard smoke test | `curl /api/health` and `/`; browser first-time setup, Overview, device list | **Pass** — health 200, dashboard 200, admin created, pairing code claimed through API, test location ingested, device shown as Online with battery and map marker |
| Password recovery helper | temp SQLite database + `scripts/reset-admin-password.mjs` | **Pass** — old password rejected, new password accepted, refresh tokens revoked |

Backend tests cover:
1. Initial setup allowed once, login, refresh rotation and reuse rejection, logout revocation.
2. Password change invalidates old password and all refresh tokens.
3. Pairing code single-use, expiry, short-code rejection, unauthenticated endpoint protection.
4. Location ingest validation, ownership isolation across accounts, history ordering, buffered old point not rolling back current location/battery.
5. Maintenance offline/stale/low-battery alerts with dedupe, read/read-all notifications.
6. Device revocation immediately blocking device and admin access.
7. Screen assistance: request reuse, device accept, admin WebSocket, JPEG frame relay, device socket drop → accepted/waiting, reconnect, admin end closing sockets, notifications, decline.
8. Wrong-device approval rejection, pending request expiry, expiry notification.

Android unit tests cover pure logic only: stale threshold and URL normalization in the companion; URL normalization, screen status labels and device status labels in the admin app.

## Not yet verified (requires device/emulator or GitHub run)

The browser smoke test covered only first-time setup, Overview and the device list. The remaining dashboard sections (map interaction, history, screen assist, alerts, account) were not clicked through in a browser here.

The following were **not** executed in this environment and must not be assumed working:

- Installing and launching either APK on an Android emulator or physical device.
- The onboarding permission flow, background location service behavior, boot restart, and OEM battery behavior.
- Real `MediaProjection` consent, screen capture, JPEG encoding, live frames in admin apps, stream reconnect, and Android revoking capture mid-session.
- OSMDroid map tile loading and marker/polyline rendering on a device.
- Admin Android local notifications and token refresh on expiry.
- GitHub Actions workflow execution (results reported separately once runs complete).
- TLS reverse proxy deployment in front of the backend.

## Manual emulator/device test checklist

1. Start backend with a test database; build web; open dashboard; create admin; generate pairing code.
2. Install companion on an emulator (API 35 and, if possible, API 28/30/33 images). Run the wizard:
   - deny location, confirm blocked state; grant location;
   - grant background location via the separate step;
   - deny notifications, confirm warning; grant;
   - pair with a valid code; verify invalid/used/expired codes show errors;
   - finish setup; confirm initial state persists after killing and reopening the app.
3. Confirm ongoing location notice; background the app; confirm updates continue; restart emulator and confirm boot receiver restarts sharing; revoke permission in Settings and confirm clear warning.
4. Put the phone in airplane mode; confirm "Update not sent yet" and retry after network returns; verify admin shows stale status after the threshold and no false "live" indicator.
5. Admin web/Android: verify device list, battery, online/stale, map, history ranges, rename, revoke (companion stops and reports pairing problem).
6. Screen assistance: request; verify phone shows prompt; decline → admin sees declined; request again → accept → approve Android dialog → confirm capture indicator/notice and frames in admin app/web; disconnect network and confirm reconnect state; tap Stop on phone; end from admin; let session expire; revoke device during session.
7. Revoke or stop capture from Android system UI; confirm the service stops, session ends, and no new capture starts without a fresh request and consent.

## Security checks to repeat

- Run backend with `NODE_ENV=production` and no `JWT_SECRET`; confirm startup fails.
- Attempt admin API calls with another account's device ID; expect 404.
- Attempt device calls after revoke; expect 401.
- Verify pairing code cannot be reused and expires after the configured time.
- Inspect network traffic in production to confirm HTTPS/WSS only.
