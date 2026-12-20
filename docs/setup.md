# Setup, deployment and installation

## 1. Backend (local development)

Requirements: Node.js 22.5+ (24 recommended; uses built-in `node:sqlite`), npm.

```bash
cd backend
npm ci
JWT_SECRET="$(openssl rand -hex 32)" PORT=8080 DB_PATH=./data/family-monitor.sqlite npm start
```

- `JWT_SECRET` is required in production (`NODE_ENV=production`, 32+ characters). In development, if it is missing the server generates an ephemeral secret and prints a warning; sessions then end at restart.
- Other environment variables: `PORT` (8080), `HOST` (`0.0.0.0`), `DB_PATH` (`./data/family-monitor.sqlite`), `ACCESS_TOKEN_TTL_SEC` (900), `REFRESH_TOKEN_TTL_MS` (30 days), `SWEEP_INTERVAL_MS` (15000), `CORS_ORIGINS` (comma-separated; localhost origins are allowed only outside production), `TRUST_PROXY=1` when behind a reverse proxy.
- Health check: `GET /api/health`.
- The database schema is created automatically at startup. There is no default user and no hardcoded password.

## 2. Admin web dashboard

```bash
cd admin-web
npm ci
npm run build        # static export to admin-web/out
```

When `admin-web/out/index.html` exists, the backend serves it at `/`. That is the simplest deployment: one origin, no CORS.

For development with hot reload:

```bash
cd admin-web
NEXT_PUBLIC_API_URL=http://localhost:8080 npm run dev   # http://localhost:3000
```

The login screen also has a **Server address** field; set it to the API URL if the dashboard is served separately.

## 3. First administrator

Open the dashboard (or the admin Android app's **First-time setup** tab) and submit name, email, and password (8+ characters). `POST /api/auth/setup` succeeds only when the `users` table is empty; later attempts return `409`.

No account recovery by email exists. To reset a forgotten password, stop the backend and run:

```bash
cd backend
DB_PATH=./data/family-monitor.sqlite node ../scripts/reset-admin-password.mjs admin@example.com "a-new-strong-password"
```

The script updates the scrypt hash and deletes all refresh tokens for that account. Restart the backend and sign in.

## 4. Docker deployment (optional)

A root `Dockerfile` builds the web dashboard and runs the backend, serving the dashboard from the same origin.

```bash
docker build -t family-monitor .
docker run -d --name family-monitor \
  -p 127.0.0.1:8080:8080 \
  -e JWT_SECRET="$(openssl rand -hex 32)" \
  -e NODE_ENV=production \
  -v family-monitor-data:/data \
  family-monitor
```

`docker-compose.yml` wraps the same setup. Put a TLS-terminating reverse proxy (Caddy, Nginx, Traefik) in front of port 8080 and expose only HTTPS. Example Caddy site:

```
family.example.com {
    reverse_proxy 127.0.0.1:8080
}
```

Set `TRUST_PROXY=1` if the proxy forwards client IPs. Back up the SQLite volume (`/data/family-monitor.sqlite`) regularly. SQLite WAL mode is enabled.

## 5. GitHub Actions and signing

Workflows in `.github/workflows/`:

- `build-companion.yml` — manual, push to `main` (companion paths), pull requests, release tags `v*`; runs lint, unit tests, debug APK, optional signed release APK, verifies files, uploads artifacts, and attaches APKs/checksum to the tag release.
- `build-admin-android.yml` — same for the admin app with separate artifacts.
- `build-all.yml` — manual or push to `main`; runs backend tests, web build, and both Android debug APK jobs.
- `test.yml` — manual, push to `main`, pull requests; backend tests, web typecheck/build, Android lint and unit tests.

Artifact names: `family-monitor-companion-debug.apk`, `family-monitor-admin-debug.apk`, and when signing is configured, `family-monitor-companion-release.apk` and `family-monitor-admin-release.apk`.

Release signing uses these repository secrets (never commit keys):

| Secret | Meaning |
|---|---|
| `ANDROID_KEYSTORE_BASE64` | Base64 of the upload keystore (`.jks`) |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias |
| `ANDROID_KEY_PASSWORD` | Key password |

If any secret is missing, workflows print a warning and produce only debug APKs. Debug APKs are debug-signed and use application IDs ending in `.debug`; do not distribute them as production builds.

Create a keystore locally with:

```bash
keytool -genkeypair -v -keystore upload-keystore.jks -keyalg RSA -keysize 2048 -validity 10000 -alias upload
base64 -w0 upload-keystore.jks   # paste into ANDROID_KEYSTORE_BASE64
```

Build a signed release locally by exporting `RELEASE_KEYSTORE_PATH`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, and `RELEASE_KEY_PASSWORD`, then running `./gradlew assembleRelease` in the app project. Output: `app/build/outputs/apk/release/app-release.apk`.

## 6. Installing and pairing Android apps

1. Install `family-monitor-admin-debug.apk` on the administrator's phone and `family-monitor-companion-debug.apk` on the family member's phone (or use release APKs from a signed workflow run).
2. On the family phone, the companion app alone is enough for normal location monitoring. The admin phone app and the web dashboard are alternatives for the administrator.
3. Open the admin dashboard or admin app, sign in, open **Devices**, and create a pairing code.
4. On the family phone, complete the companion wizard with the server URL and the code:
   - Emulator reaching a server on the same computer: `http://10.0.2.2:8080`.
   - Physical phone: `https://your-server.example.com` (or `http://<LAN-IP>:8080` on a trusted test network).
5. After pairing, the device appears in the admin apps. Location starts immediately; the ongoing Android notice stays visible while sharing is on.

### Administrator app only

Open **Family Monitor Admin**, enter the server address (default `http://10.0.2.2:8080` is for the emulator), and sign in or use **First-time setup**. Allow notifications when Android 13+ asks so new alerts can ring while the app is polling. **Settings → Sign out** clears stored tokens.

## 7. Troubleshooting

| Symptom | Check |
|---|---|
| Companion says "Cannot reach server" | Server URL scheme/host/port, phone and server on the same network, HTTPS certificate validity, reverse proxy forwarding WebSockets for screen streaming. |
| Location is stale | Phone location service on; precise + background location granted; battery optimization disabled; OEM "auto-start" / background restrictions; phone online. The app reports stale data instead of pretending it is live. |
| "Background location is off" | Android 11+ opens the app settings page; choose **Allow all the time**, then return. |
| Pairing code rejected | Codes are single-use and expire after 10 minutes. Create a new code. |
| Device "Sharing paused" | The family member turned sharing off or revoked a permission. The admin cannot remotely re-enable sharing. |
| Screen request waits forever | The companion must be open or polling, the family member must tap Accept, then approve Android's dialog. Requests expire after 5 minutes. Screen sessions have a 30-minute hard limit. |
| No screen frames after acceptance | Media relay WebSocket blocked by a proxy (allow Upgrade), Android ended capture, or the phone is offline. The admin UI shows the connection state; do not assume access is active when it is not. |
| Admin app shows "session expired" | Refresh token expired/revoked (password change or 30 days). Sign in again. |
| Cleartext HTTP blocked by browser | Serve the dashboard over HTTPS in production; browsers restrict some features on plain HTTP origins. |
