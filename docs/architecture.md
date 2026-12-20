# Architecture

```
┌──────────────────────────┐      HTTPS / WSS       ┌────────────────────────────────┐
│ Family Companion (Kotlin)│ ─────────────────────▶ │ Node.js backend                │
│  • onboarding wizard     │  device token header   │  • auth + refresh rotation     │
│  • location FGS          │  X-Device-Token        │  • pairing codes + device auth │
│  • MediaProjection FGS   │  WS screen upload      │  • location ingest + history   │
│  • polls request every 3s│ ◀───────────────────── │  • alerts + dedupe maintenance │
└──────────────────────────┘                        │  • screen session signaling    │
                                                    │  • WSS media relay (no storage)│
┌──────────────────────────┐      HTTPS / WSS       │  • serves admin-web/out        │
│ Admin Android (Kotlin)   │ ◀────────────────────▶ │  • SQLite (node:sqlite)        │
│ Admin Web (Next.js)      │  admin JWT + refresh   └────────────────────────────────┘
└──────────────────────────┘
```

## Components

### Backend (`backend/src`)

- `server.js` — HTTP server, WebSocket upgrade attachment, maintenance interval, graceful shutdown.
- `app.js` — Express routes, auth middleware, rate limiting, validation, screen relay, alert maintenance, static dashboard serving.
- `db.js` — SQLite schema creation (WAL, foreign keys, indexes).
- `util.js` — scrypt password hashing, HMAC JWT, pairing code alphabet, validators.

No external database is needed. SQLite is single-node; for a larger deployment, back up the database file/volume and run one backend instance per database.

### Data model

| Table | Purpose |
|---|---|
| `users` | Administrator accounts (email, scrypt hash, role). Only setup creates the first account. |
| `refresh_tokens` | Hashed rotating refresh tokens with expiry. |
| `pairing_codes` | Hashed 8-character single-use codes, 10-minute default expiry. |
| `devices` | Paired phones owned by one account; hashed device token; latest position, accuracy, battery, sharing flag, interval, retention, revocation time. |
| `locations` | Per-device timestamped points retained per device retention days (default 30). |
| `notifications` | Alerts with unique `(owner_id, dedupe_key)` to suppress duplicates. |
| `screen_sessions` | Pending/accepted/active/ended/declined/expired/revoked statuses, timestamps, reason, expiry. |
| `audit_logs` | Security-relevant admin/device actions. |

### Status rules

- Device **online** when it reported within 90 seconds.
- Device/location **stale** when the last location is older than `max(3 × interval, 120 seconds)`. Clients display freshness using the same rule.
- Alerts created by maintenance (every 15 seconds): offline, stale location, battery ≤ 20%. Dedupe keys include the last-seen/last-location timestamp, so repeated sweeps do not duplicate; a new outage or new low-battery report creates a new alert.
- Screen requests expire after 5 minutes; accepted/active screen sessions expire after 30 minutes.

### API summary

Authentication (admin):
- `POST /api/auth/setup` — first-run only
- `POST /api/auth/login`, `POST /api/auth/refresh`, `POST /api/auth/logout`
- `GET /api/auth/me`, `PATCH /api/auth/account`, `POST /api/auth/change-password`

Admin (Bearer access token, owner-scoped):
- `GET /api/devices`, `GET /api/devices/:id`, `PATCH /api/devices/:id` (rename), `DELETE /api/devices/:id` (revoke)
- `POST /api/pairing-codes`
- `GET /api/devices/:id/locations?hours=&limit=`
- `GET /api/devices/:id/screen`, `POST /api/devices/:id/screen/request`, `POST /api/devices/:id/screen/end`
- `GET /api/notifications`, `POST /api/notifications/:id/read`, `POST /api/notifications/read-all`
- `GET /api/audit`
- `WS /api/admin/ws?token=` — realtime device, notification and screen events

Companion (device token):
- `POST /api/pair/claim` — code + name/model/app version; returns device ID + token once
- `GET /api/device/me` — device status + open screen request
- `POST /api/device/locations` — OpenFamily-compatible payload; latest position wins, older buffered points are stored in history without rolling back status
- `POST /api/device/screen/:id/accept`, `/decline`, `/end`

Media relay:
- `WS /api/screen/stream?sessionId=&role=device|admin&token=`
  - Device sockets upload binary JPEG frames only after an accepted session.
  - Admin sockets receive frames only if the access token belongs to the owning account and the session is accepted/active.
  - If the device socket drops while capture is still valid, the session returns to `accepted` with reason `waiting_for_device_reconnect`; the companion reconnects while Android's capture consent remains valid. Frames are never written to disk.

### Companion app (`companion-android`)

- `MainActivity` — hosts Compose UI, polls `/api/device/me` every 3 seconds while paired, drives screen accept/decline and the `MediaProjection` consent launcher.
- `OnboardingScreen` — five guided steps: location (foreground, then background), notifications, pairing, battery optimization, screen-assistance explanation. Completion persists setup; later launches open the home screen.
- `HomeScreen` — status, screen request/session card, last known location and stale warning, sharing switch, interval/retention settings, permission repair, unpair.
- `LocationTrackingService` — foreground service (`location` type), GPS + network provider updates at the configured interval, battery/charging data, upload retry with backoff (5→60 s), immediate retry on network return, persistent notification with a Stop sharing action. Never hides the notice.
- `BootReceiver` — restarts location only when paired, onboarded, sharing enabled, and fine + background location are still granted.
- `ScreenShareService` — foreground service (`mediaProjection` type) started only after `RESULT_OK` from Android's screen-capture dialog. Uses `ImageReader` + virtual display, JPEG frames at about 1.2 fps, `MediaProjection.Callback` to stop when Android revokes capture, WebSocket reconnect while valid, best-effort end notification to the server when stopped.
- `Runtime` — in-process StateFlows for UI state; `Prefs` + Keystore-backed `SecureStore` for persisted state and device token.

### Admin Android app (`admin-android`)

- Native Compose UI (not a WebView). `AdminViewModel` handles session restore, token refresh on 401, polling devices and alerts every 4 s, selected-device screen polling, local system notifications for new unread alerts, and all actions.
- Screens: Login / First-time setup; device list; device detail with status, OSMDroid map (marker + history polyline), history ranges and points; screen assistance with connection status, live JPEG frames, reconnect and end; alerts; settings (password change, notification permission, sign out).
- `ScreenStream` uses OkHttp WebSocket; it never claims the session is active unless the server reports accepted/active and actual frames arrive.

### Admin web (`admin-web`)

- Next.js App Router, static export. One page (`app/page.tsx`) handles token restore with `localStorage`, then renders `Login` or `Dashboard`.
- `Dashboard` sections: Overview, Devices (pairing code generation, rename, revoke), Live map, History, Screen assist, Alerts, Account & security (audit log, password change, sign out). It connects to `/api/admin/ws` for realtime events and polls every 4 seconds as fallback.
- `MapView` uses react-leaflet with OpenStreetMap tiles (attribution included). No map API key is required. For heavy production traffic, self-host OSM tiles or use a tile provider that permits your volume.
- `StreamView` displays relayed JPEG frames and shows connection/reconnect state and Android consent limitations.

## One-time setup and permission persistence

The companion wizard completes all setup steps in one sitting. After completion:

- Pairing and sharing preferences persist; routine launches go straight to the home screen.
- Location resumes automatically after network loss, app foregrounding, and (where Android/OEM permits) reboot, provided sharing is on and permissions remain granted.
- Permission revocation is detected on resume and during status checks; the home screen explains the problem and offers the correct repair action.
- Screen sharing is never pre-authorized. Each request requires an in-app Accept plus Android's screen-capture dialog. The app cannot make `MediaProjection` consent permanent, and it does not try to.

## Reliability behavior

- Companion retries failed uploads with exponential backoff and retries immediately when connectivity returns. Only the latest unsent fix is retried; history has a gap while offline rather than an unbounded queue.
- Companion reconnect logic for screen streams only runs while the MediaProjection session is still valid. Unauthorized/rejected sessions stop capture instead of retrying forever.
- Backend returns meaningful HTTP errors; duplicate pairing claims are rejected; duplicate alerts are suppressed; expired screen sessions are swept; timed-out sessions are removed from device views.
- No uptime or perfect reconnection is claimed. OEM battery managers and Android can suspend apps; the UI reports stale data and errors instead of hiding them.
