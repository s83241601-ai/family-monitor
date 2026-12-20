# Security model

## Scope and trust

Family Monitor is for a family administering phones they own or are authorized to monitor. The family member keeps visible control: ongoing notices, a sharing switch, a Stop sharing action, explicit screen-request Accept/Decline, and Android's own `MediaProjection` dialog and capture indicator. The system does not use Accessibility Service, Device Administrator, root, hidden APIs, or privacy-control bypasses.

The self-hosted server is trusted to read location points and relay screen frames in memory while a session is active. There is no end-to-end encryption between phone and backend.

## Controls implemented

| Risk | Control |
|---|---|
| Password theft | scrypt hashing with per-user random salt; password minimum 8 characters; failed login audit entries. |
| Stolen access token | HMAC-SHA256 JWT with 15-minute default expiry; server secret required in production. |
| Stolen refresh token | 256-bit random token; only SHA-256 hash stored; rotated on every use; revoked on logout and password change; 30-day expiry. |
| Guessable pairing codes | 8-character Crockford base32 (no ambiguous I/L/O/U), cryptographically random, single-use, 10-minute expiry, stored hashed, rate-limited claim endpoint. |
| Stolen device token | 256-bit random token, stored hashed server-side, submitted in `X-Device-Token`; stored on-device with Android Keystore-backed encrypted preferences. Revocation blocks location, status, screen accept/end, and streaming immediately. |
| Cross-account access | Admin endpoints scope every device/screen/notification query to the authenticated owner. Ownership failures return 404 for devices. Media relay admin sockets validate the access token and session owner. |
| Public location exposure | No unauthenticated location endpoints. `/api/devices` and all location/history/screen endpoints require admin auth. No location data is embedded in alert bodies sent to the admin apps except device/location timestamps in device views. |
| Duplicate/replayed location garbage | Range checks for latitude/longitude, accuracy, altitude, speed, heading, battery; timestamp skew limit (5 min future); per-device rate limit; older buffered points cannot replace current position/battery; retention pruning. |
| Screen stream exposure | Relay only to authenticated sockets for the owning account; no public URLs; frames not stored; session requires device accept + Android consent; hard 30-minute expiry; admin end closes sockets; device socket drop returns session to waiting state rather than leaving it marked active. |
| Brute force / abuse | In-memory rate limits: auth 50 per 15 min per IP, pairing claim 30 per 10 min, location 240 per min. JSON body limit 64 KB; WebSocket max payload 512 KB. In-memory limiter is per backend instance. |
| Secret leakage | No hardcoded credentials. Production startup fails if `JWT_SECRET` is missing/weak. Signing keys are GitHub secrets only. Debug keystore is standard Android debug, not a release key. |
| Auditability | Audit log for setup, login success/failure, password change, pairing-code creation, claim, rename, revoke, and screen lifecycle actions. Admin UI exposes recent audit events. |
| Transport | HTTPS/WSS in production via TLS-terminating proxy (Caddy/Nginx) or platform ingress. Security headers: `X-Content-Type-Options`, `X-Frame-Options: DENY`, `Referrer-Policy: no-referrer`. |

## Known security limitations

- **Tokens in URLs for WebSockets**: browser WebSocket API cannot set an `Authorization` header. The relay and realtime sockets accept short-lived access/device tokens in the query string. Ensure the reverse proxy does not log query strings and always use HTTPS/WSS in production.
- **Admin web token storage**: access and refresh tokens are kept in `localStorage` for session persistence. A cross-site scripting bug would expose them. Serve only trusted static assets and use HTTPS. A future version could use an HttpOnly cookie session with CSRF protection.
- **No login throttling by account**: limits are per IP. Distributed attacks need an upstream rate limiter/WAF.
- **SQLite**: single-node, file-based. Back up `/data`, restrict file permissions, and do not expose the database file through the web server. Encryption at rest is the host's responsibility.
- **Cleartext allowed by Android clients**: `usesCleartextTraffic="true"` is kept so local/emulator tests can use `http://10.0.2.2:8080` or a LAN address. Use signed release builds behind HTTPS for real deployments; consider tightening the network security config for release.
- **Debug APKs**: debug-signed, separate `.debug` application IDs, version suffix `-debug`. Not for production use.
- **No push when admin app is closed**: alerts are in-app and polling-based; local Android notifications fire only while the admin process is polling. No FCM/ntfy integration.
- **Screen assistance is view-only and low-rate**: JPEG relay, not an audited remote-desktop stack. It does not encrypt frames end-to-end; the server can see them in memory.
- **In-memory media relay**: single process; horizontal scaling would require sticky sessions or a shared relay.
- **No MFA/TOTP**: not implemented in this scope.
