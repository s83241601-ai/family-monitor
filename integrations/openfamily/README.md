# OpenFamily integration notes

- Upstream: https://github.com/wheresfrank/openfamily (branch `main`, AGPL-3.0)
- Fork: https://github.com/s83241601-ai/openfamily
- Full notes: [../../docs/integrations.md](../../docs/integrations.md)

## Summary

OpenFamily is a self-hosted family location tracker: Go + PostgreSQL/PostGIS/TimescaleDB backend, Flutter mobile app, and a React/Leaflet admin SPA. Its location ingest payload uses `device_id`, ISO-8601 `ts`, `lat`, `lon`, `motion_state`, `source`, and optional `battery_pct`, `accuracy_meters`, `altitude_meters`, `speed_mps`, `heading_deg`.

Family Monitor keeps that ingest field contract and the mobile design patterns (foreground location service with visible notice, boot restart when permitted, battery-optimization guidance, sharing toggle, OpenStreetMap tiles). The backend and apps here are new implementations in Node.js and Kotlin; the OpenFamily Go/PostgreSQL backend and Flutter app are not included or patched.

## Mapping table

| OpenFamily / Family Monitor field | Meaning |
|---|---|
| `device_id` | Optional on Family Monitor device ingest (token identifies the device); checked if supplied. |
| `ts` | Fix time, ISO-8601 or epoch milliseconds. Future skew over 5 minutes is rejected. |
| `lat`, `lon` | Required; range validated. |
| `accuracy_meters`, `altitude_meters`, `speed_mps`, `heading_deg` | Optional numeric fields, range validated. |
| `battery_pct`, `charging` | Optional; shown in admin status and low-battery alerts. |
| `source` | Free text such as `gps` or `network`, truncated on store. |
| `motion_state` | Not stored on Family Monitor yet; accepted and ignored. |

Family Monitor-specific additions: `interval_sec` (15–600) and `retention_days` (1–365) can be sent from the companion app.

No upstream source files were copied; attribution and the AGPL-3.0 license are kept in `NOTICE.md` and `LICENSE`.
