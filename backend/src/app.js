import express from 'express';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { WebSocketServer, WebSocket } from 'ws';
import { createDb } from './db.js';
import {
  HttpError, now, randomId, randomToken, sha256, generatePairingCode, normalizePairingCode,
  hashPassword, verifyPassword, signJwt, verifyJwt, iso, toMs, asNumber, normalizeEmail,
  isEmail, cleanText,
} from './util.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const OPEN_STATUSES = ['pending', 'accepted', 'active'];
const ACTIVE_SCREEN_SQL = `status IN ('pending','accepted','active')`;

export function createApp(options = {}) {
  const dbPath = options.dbPath || process.env.DB_PATH || './data/family-monitor.sqlite';
  const db = createDb(dbPath);
  const production = process.env.NODE_ENV === 'production';
  const envSecret = process.env.JWT_SECRET;
  if (production && (!envSecret || envSecret === 'change-me-in-production' || envSecret.length < 32)) {
    throw new Error('JWT_SECRET must be set to a strong value (32+ characters) in production');
  }
  const jwtSecret = options.jwtSecret || envSecret || randomToken(48);
  if (!options.jwtSecret && !envSecret) {
    console.warn('[auth] JWT_SECRET is not set. Using an ephemeral development secret; sessions end when the server restarts.');
  }

  const config = {
    accessTtlSec: Number(options.accessTtlSec ?? process.env.ACCESS_TOKEN_TTL_SEC ?? 900),
    refreshTtlMs: Number(options.refreshTtlMs ?? process.env.REFRESH_TOKEN_TTL_MS ?? 30 * 24 * 3600 * 1000),
    pairingCodeTtlMs: Number(options.pairingCodeTtlMs ?? 10 * 60 * 1000),
    pendingScreenTtlMs: Number(options.pendingScreenTtlMs ?? 5 * 60 * 1000),
    screenSessionTtlMs: Number(options.screenSessionTtlMs ?? 30 * 60 * 1000),
    offlineMs: Number(options.offlineMs ?? 90 * 1000),
    staleFloorMs: Number(options.staleFloorMs ?? 120 * 1000),
    disableRateLimit: Boolean(options.disableRateLimit),
    production,
  };

  const app = express();
  app.disable('x-powered-by');
  if (process.env.TRUST_PROXY === '1') app.set('trust proxy', 1);

  const allowedCors = new Set(
    (options.corsOrigins || process.env.CORS_ORIGINS || '')
      .split(',').map((value) => value.trim()).filter(Boolean),
  );

  app.use((req, res, next) => {
    const origin = req.headers.origin;
    const localDevOrigin = !production && origin && /^https?:\/\/(localhost|127\.0\.0\.1)(:\d+)?$/.test(origin);
    if (origin && (allowedCors.has(origin) || localDevOrigin)) {
      res.setHeader('Access-Control-Allow-Origin', origin);
      res.setHeader('Vary', 'Origin');
      res.setHeader('Access-Control-Allow-Headers', 'Authorization, Content-Type, X-Device-Token');
      res.setHeader('Access-Control-Allow-Methods', 'GET, POST, PATCH, DELETE, OPTIONS');
    }
    if (req.method === 'OPTIONS') return res.sendStatus(204);
    res.setHeader('X-Content-Type-Options', 'nosniff');
    res.setHeader('X-Frame-Options', 'DENY');
    res.setHeader('Referrer-Policy', 'no-referrer');
    next();
  });
  app.use(express.json({ limit: '64kb' }));

  // ---------- small helpers ----------

  function audit(actorType, actorId, action, target, detail, req) {
    db.prepare(`INSERT INTO audit_logs (actor_type, actor_id, action, target, detail, ip, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)`).run(
      actorType, actorId || null, action, target || null,
      detail == null ? null : (typeof detail === 'string' ? detail : JSON.stringify(detail)),
      req?.ip || null, now(),
    );
  }

  function serializeUser(row) {
    return { id: row.id, email: row.email, name: row.name, role: row.role, createdAt: iso(row.created_at) };
  }

  function issueTokens(user, rotateHash = null) {
    const accessToken = signJwt(
      { sub: user.id, email: user.email, role: user.role, type: 'access' },
      jwtSecret, config.accessTtlSec,
    );
    const refreshToken = randomToken(32);
    const t = now();
    db.prepare('DELETE FROM refresh_tokens WHERE expires_at <= ?').run(t);
    if (rotateHash) db.prepare('DELETE FROM refresh_tokens WHERE token_hash = ?').run(rotateHash);
    db.prepare('INSERT INTO refresh_tokens (token_hash, user_id, expires_at, created_at) VALUES (?, ?, ?, ?)')
      .run(sha256(refreshToken), user.id, t + config.refreshTtlMs, t);
    return {
      accessToken, refreshToken, tokenType: 'Bearer', expiresIn: config.accessTtlSec,
      user: serializeUser(user),
    };
  }

  function sessionView(row) {
    if (!row) return null;
    return {
      id: row.id, deviceId: row.device_id, status: row.status,
      requestedAt: iso(row.requested_at), acceptedAt: iso(row.accepted_at),
      startedAt: iso(row.started_at), endedAt: iso(row.ended_at),
      endedBy: row.ended_by, reason: row.reason, expiresAt: iso(row.expires_at),
    };
  }

  function getSession(id) {
    return db.prepare('SELECT * FROM screen_sessions WHERE id = ?').get(id) || null;
  }

  function latestOpenSession(deviceId) {
    return db.prepare(`SELECT * FROM screen_sessions WHERE device_id = ? AND ${ACTIVE_SCREEN_SQL}
                       ORDER BY requested_at DESC LIMIT 1`).get(deviceId) || null;
  }

  function latestSession(deviceId) {
    return db.prepare('SELECT * FROM screen_sessions WHERE device_id = ? ORDER BY requested_at DESC LIMIT 1')
      .get(deviceId) || null;
  }

  function deviceView(row) {
    if (!row) return null;
    const t = now();
    const online = row.last_seen != null && (t - row.last_seen) <= config.offlineMs;
    const staleMs = Math.max(Number(row.interval_sec || 30) * 3, 120) * 1000;
    const stale = row.last_location_at == null || (t - row.last_location_at) > staleMs;
    const session = latestOpenSession(row.id);
    return {
      id: row.id, name: row.name, model: row.model, platform: row.platform,
      appVersion: row.app_version, online, stale, sharingEnabled: Boolean(row.sharing_enabled),
      batteryPct: row.battery_pct, charging: row.charging == null ? null : Boolean(row.charging),
      lastSeen: iso(row.last_seen), lastLocationAt: iso(row.last_location_at),
      lastUpdate: iso(row.last_location_at || row.last_seen),
      location: row.last_lat != null && row.last_lon != null ? {
        lat: row.last_lat, lon: row.last_lon, accuracyMeters: row.last_accuracy, ts: iso(row.last_location_at),
      } : null,
      intervalSec: row.interval_sec, retentionDays: row.retention_days,
      staleAfterSec: Math.round(staleMs / 1000), createdAt: iso(row.created_at),
      screenSession: session ? sessionView(session) : null,
    };
  }

  function notificationView(row) {
    return {
      id: row.id, deviceId: row.device_id, deviceName: row.device_name || null,
      type: row.type, title: row.title, body: row.body,
      createdAt: iso(row.created_at), readAt: iso(row.read_at), read: Boolean(row.read_at),
    };
  }

  function addNotification(ownerId, deviceId, type, title, body, dedupeKey) {
    const id = randomId('ntf_');
    const t = now();
    const result = db.prepare(`INSERT OR IGNORE INTO notifications
      (id, owner_id, device_id, type, title, body, dedupe_key, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)`)
      .run(id, ownerId, deviceId || null, type, title, body, dedupeKey || null, t);
    if (result.changes === 0) return null;
    const row = db.prepare('SELECT * FROM notifications WHERE id = ?').get(id);
    const view = notificationView(row);
    broadcastToAdmins(ownerId, { type: 'notification', notification: view });
    return view;
  }

  // ---------- rate limiting ----------

  function rateLimit(name, limit, windowMs) {
    const hits = new Map();
    return (req, res, next) => {
      if (config.disableRateLimit) return next();
      const key = `${req.ip || 'unknown'}:${name}`;
      const t = now();
      let entry = hits.get(key);
      if (!entry || entry.resetAt <= t) {
        entry = { count: 0, resetAt: t + windowMs };
        hits.set(key, entry);
      }
      entry.count += 1;
      if (hits.size > 10000) {
        for (const [k, v] of hits) if (v.resetAt <= t) hits.delete(k);
      }
      res.setHeader('RateLimit-Limit', String(limit));
      res.setHeader('RateLimit-Remaining', String(Math.max(0, limit - entry.count)));
      if (entry.count > limit) {
        res.setHeader('Retry-After', String(Math.ceil((entry.resetAt - t) / 1000)));
        throw new HttpError(429, 'Too many requests. Slow down and try again later.');
      }
      next();
    };
  }

  const authLimiter = rateLimit('auth', 50, 15 * 60 * 1000);
  const claimLimiter = rateLimit('claim', 30, 10 * 60 * 1000);
  const locationLimiter = rateLimit('location', 240, 60 * 1000);

  // ---------- authentication middleware ----------

  function adminAuth(req, res, next) {
    const header = req.headers.authorization || '';
    if (!header.startsWith('Bearer ')) throw new HttpError(401, 'Authentication required.');
    const payload = verifyJwt(header.slice(7), jwtSecret);
    if (!payload || payload.type !== 'access') throw new HttpError(401, 'Session is invalid or expired.');
    const user = db.prepare('SELECT * FROM users WHERE id = ?').get(payload.sub);
    if (!user) throw new HttpError(401, 'Account no longer exists.');
    req.user = user;
    next();
  }

  function getDeviceByToken(token) {
    if (!token) return null;
    return db.prepare('SELECT * FROM devices WHERE token_hash = ? AND revoked_at IS NULL').get(sha256(token)) || null;
  }

  function deviceAuth(req, res, next) {
    const token = req.headers['x-device-token'];
    const device = getDeviceByToken(token);
    if (!device) throw new HttpError(401, 'Device is not paired or has been revoked.');
    req.device = device;
    next();
  }

  function ownDevice(req) {
    const device = db.prepare('SELECT * FROM devices WHERE id = ? AND owner_id = ? AND revoked_at IS NULL')
      .get(req.params.id, req.user.id);
    if (!device) throw new HttpError(404, 'Device not found.');
    return device;
  }

  // ---------- realtime hub ----------

  const accountSockets = new Map(); // userId -> Set<WebSocket>
  const liveScreens = new Map(); // sessionId -> { device: WebSocket|null, admins: Set<WebSocket> }
  const wss = new WebSocketServer({ noServer: true, maxPayload: 512 * 1024 });

  function broadcastToAdmins(userId, payload) {
    const sockets = accountSockets.get(userId);
    if (!sockets) return;
    const text = JSON.stringify(payload);
    for (const socket of sockets) {
      if (socket.readyState === WebSocket.OPEN) socket.send(text);
    }
  }

  function screenLive(sessionId) {
    let live = liveScreens.get(sessionId);
    if (!live) {
      live = { device: null, admins: new Set() };
      liveScreens.set(sessionId, live);
    }
    return live;
  }

  function sendJson(socket, payload) {
    if (socket && socket.readyState === WebSocket.OPEN) socket.send(JSON.stringify(payload));
  }

  function closeSocket(socket, payload) {
    if (!socket) return;
    try {
      if (socket.readyState === WebSocket.OPEN) socket.close(1000, JSON.stringify(payload).slice(0, 120));
      else socket.terminate();
    } catch { /* already closed */ }
  }

  function broadcastScreenUpdate(sessionRow) {
    const view = sessionView(sessionRow);
    broadcastToAdmins(sessionRow.owner_id, { type: 'screen_update', session: view });
    const live = liveScreens.get(sessionRow.id);
    if (live) {
      sendJson(live.device, { type: 'screen_update', session: view });
      for (const socket of live.admins) sendJson(socket, { type: 'screen_update', session: view });
    }
  }

  function endScreenSession(row, { status = 'ended', endedBy = 'system', reason = 'ended', notify = true } = {}) {
    if (!row) return null;
    if (!OPEN_STATUSES.includes(row.status)) return sessionView(row);
    const t = now();
    db.prepare(`UPDATE screen_sessions SET status = ?, ended_at = ?, ended_by = ?, reason = ?
                WHERE id = ? AND ${ACTIVE_SCREEN_SQL}`).run(status, t, endedBy, reason, row.id);
    const updated = getSession(row.id);
    const device = db.prepare('SELECT * FROM devices WHERE id = ?').get(row.device_id);
    const deviceName = device?.name || 'Family device';
    const live = liveScreens.get(row.id);
    liveScreens.delete(row.id);
    broadcastScreenUpdate(updated);
    if (live) {
      const payload = { type: 'ended', sessionId: row.id, status, reason };
      closeSocket(live.device, payload);
      for (const socket of live.admins) closeSocket(socket, payload);
    }
    if (notify) {
      let type = 'screen_ended';
      let title = 'Screen session ended';
      let body = `Screen sharing for ${deviceName} ended (${reason.replace(/_/g, ' ')}).`;
      if (status === 'declined') {
        type = 'screen_declined'; title = 'Screen assistance declined';
        body = `${deviceName} declined the screen assistance request.`;
      } else if (status === 'expired') {
        type = 'screen_expired'; title = 'Screen request expired';
        body = `The screen assistance request for ${deviceName} expired. Request it again if needed.`;
      } else if (status === 'revoked') {
        type = 'screen_revoked'; title = 'Screen session stopped';
        body = `Screen sharing for ${deviceName} stopped because the device was revoked.`;
      }
      addNotification(row.owner_id, row.device_id, type, title, body, `${type}:${row.id}`);
    }
    return sessionView(updated);
  }

  function handleAdminSocket(ws, user) {
    let set = accountSockets.get(user.id);
    if (!set) { set = new Set(); accountSockets.set(user.id, set); }
    set.add(ws);
    ws.on('close', () => {
      set.delete(ws);
      if (set.size === 0) accountSockets.delete(user.id);
    });
    ws.on('error', () => {});
    sendJson(ws, { type: 'hello', serverTime: iso(now()) });
  }

  function handleScreenSocket(ws, url) {
    const role = url.searchParams.get('role');
    const sessionId = url.searchParams.get('sessionId') || '';
    const token = url.searchParams.get('token') || '';
    let session = getSession(sessionId);
    if (!session) { closeSocket(ws, { type: 'error', message: 'Session not found.' }); return; }

    if (role === 'device') {
      const device = getDeviceByToken(token);
      if (!device || device.id !== session.device_id) {
        closeSocket(ws, { type: 'error', message: 'Not authorized for this session.' }); return;
      }
      if (!['accepted', 'active'].includes(session.status) || session.expires_at <= now()) {
        closeSocket(ws, { type: 'ended', sessionId, status: session.status, reason: 'session_not_open' }); return;
      }
      const live = screenLive(sessionId);
      const previous = live.device;
      live.device = ws;
      if (previous && previous !== ws) closeSocket(previous, { type: 'replaced', reason: 'new_device_connection' });
      ws.on('message', (data, isBinary) => {
        if (!isBinary) {
          try {
            const message = JSON.parse(data.toString());
            if (message.type === 'ping') sendJson(ws, { type: 'pong' });
          } catch { /* ignore text */ }
          return;
        }
        const current = getSession(sessionId);
        if (!current || current.status !== 'active') return;
        for (const adminSocket of live.admins) {
          if (adminSocket.readyState === WebSocket.OPEN && adminSocket.bufferedAmount < 2 * 1024 * 1024) {
            adminSocket.send(data, { binary: true });
          }
        }
      });
      ws.on('close', () => {
        if (live.device !== ws) return;
        live.device = null;
        const current = getSession(sessionId);
        if (current && current.status === 'active') {
          // Keep the approved session open briefly so the companion can reconnect
          // after a network drop. Android MediaProjection consent stays valid.
          db.prepare(`UPDATE screen_sessions SET status = 'accepted', reason = 'waiting_for_device_reconnect'
                      WHERE id = ? AND status = 'active'`).run(sessionId);
          broadcastScreenUpdate(getSession(sessionId));
        }
      });
      ws.on('error', () => {});
      const t = now();
      if (session.status === 'accepted') {
        db.prepare(`UPDATE screen_sessions SET status = 'active', started_at = COALESCE(started_at, ?),
                    accepted_at = COALESCE(accepted_at, ?), reason = NULL WHERE id = ?`)
          .run(t, t, sessionId);
        addNotification(device.owner_id, device.id, 'screen_started', 'Screen sharing started',
          `${device.name} started an approved screen session. Android shows a capture indicator while it runs.`,
          `screen_started:${sessionId}`);
      }
      broadcastScreenUpdate(getSession(sessionId));
      return;
    }

    if (role === 'admin') {
      const payload = verifyJwt(token, jwtSecret);
      if (!payload || payload.type !== 'access') {
        closeSocket(ws, { type: 'error', message: 'Admin authentication failed.' }); return;
      }
      const user = db.prepare('SELECT * FROM users WHERE id = ?').get(payload.sub);
      if (!user || user.id !== session.owner_id) {
        closeSocket(ws, { type: 'error', message: 'Not authorized for this session.' }); return;
      }
      if (session.status === 'pending') {
        sendJson(ws, { type: 'screen_update', session: sessionView(session) });
        sendJson(ws, { type: 'error', message: 'The family device has not accepted this request yet.' });
        return;
      }
      if (!['accepted', 'active'].includes(session.status) || session.expires_at <= now()) {
        sendJson(ws, { type: 'ended', sessionId, status: session.status, reason: session.reason || 'session_not_open' });
        scheduleClose(ws, { type: 'ended', sessionId, status: session.status, reason: session.reason || 'session_not_open' });
        return;
      }
      const live = screenLive(sessionId);
      live.admins.add(ws);
      ws.on('close', () => {
        live.admins.delete(ws);
        if (!live.device && live.admins.size === 0 && !liveScreens.has(sessionId)) liveScreens.delete(sessionId);
      });
      ws.on('error', () => {});
      ws.on('message', (data, isBinary) => {
        if (isBinary) return;
        try {
          const message = JSON.parse(data.toString());
          if (message.type === 'end') {
            const current = getSession(sessionId);
            endScreenSession(current, { status: 'ended', endedBy: 'admin', reason: 'ended_by_admin' });
          }
        } catch { /* ignore */ }
      });
      sendJson(ws, { type: 'screen_update', session: sessionView(getSession(sessionId)) });
      return;
    }

    closeSocket(ws, { type: 'error', message: 'Unknown role.' });
  }

  function scheduleClose(ws, payload) {
    setTimeout(() => closeSocket(ws, payload), 200);
  }

  function attachWebSocket(server) {
    server.on('upgrade', (req, socket, head) => {
      let url;
      try { url = new URL(req.url, 'http://localhost'); } catch { socket.destroy(); return; }
      if (url.pathname === '/api/admin/ws') {
        const payload = verifyJwt(url.searchParams.get('token') || '', jwtSecret);
        if (!payload || payload.type !== 'access') {
          socket.write('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n'); socket.destroy(); return;
        }
        const user = db.prepare('SELECT * FROM users WHERE id = ?').get(payload.sub);
        if (!user) {
          socket.write('HTTP/1.1 401 Unauthorized\r\nConnection: close\r\n\r\n'); socket.destroy(); return;
        }
        wss.handleUpgrade(req, socket, head, (ws) => handleAdminSocket(ws, user));
        return;
      }
      if (url.pathname === '/api/screen/stream') {
        wss.handleUpgrade(req, socket, head, (ws) => handleScreenSocket(ws, url));
        return;
      }
      socket.destroy();
    });
  }

  // ---------- maintenance / notification generation ----------

  function runMaintenance() {
    const t = now();
    const expired = db.prepare(`SELECT * FROM screen_sessions WHERE ${ACTIVE_SCREEN_SQL} AND expires_at <= ?`).all(t);
    for (const row of expired) {
      endScreenSession(row, { status: 'expired', endedBy: 'system', reason: 'session_expired' });
    }

    const devices = db.prepare('SELECT * FROM devices WHERE revoked_at IS NULL').all();
    for (const device of devices) {
      if (device.last_seen != null && (t - device.last_seen) > config.offlineMs) {
        addNotification(device.owner_id, device.id, 'device_offline', 'Device disconnected',
          `${device.name} has not reported to the server recently.`,
          `offline:${device.id}:${device.last_seen}`);
      }
      if (device.last_location_at != null) {
        const staleMs = Math.max(Number(device.interval_sec || 30) * 3, 120) * 1000;
        if ((t - device.last_location_at) > staleMs) {
          addNotification(device.owner_id, device.id, 'location_stale', 'Location updates stopped',
            `Location updates from ${device.name} appear stale. The phone may be offline, in battery saver, or sharing may be paused.`,
            `stale:${device.id}:${device.last_location_at}`);
        }
        if (device.battery_pct != null && device.battery_pct <= 20) {
          addNotification(device.owner_id, device.id, 'battery_low', 'Battery low',
            `${device.name} battery is at ${Math.round(device.battery_pct)}%.`,
            `low_battery:${device.id}:${device.last_location_at}`);
        }
      }
    }

    db.prepare('DELETE FROM refresh_tokens WHERE expires_at <= ?').run(t);
    db.prepare('DELETE FROM pairing_codes WHERE expires_at < ?').run(t - 7 * 24 * 3600 * 1000);
  }

  // ---------- health & auth routes ----------

  app.get('/api/health', (req, res) => {
    res.json({ ok: true, service: 'family-monitor-backend', time: iso(now()) });
  });

  app.post('/api/auth/setup', authLimiter, (req, res) => {
    const email = normalizeEmail(req.body?.email);
    const name = cleanText(req.body?.name, 80) || 'Administrator';
    const password = typeof req.body?.password === 'string' ? req.body.password : '';
    if (!isEmail(email)) throw new HttpError(400, 'Enter a valid email address.');
    if (password.length < 8 || password.length > 200) throw new HttpError(400, 'Password must be 8 to 200 characters.');
    db.exec('BEGIN IMMEDIATE');
    let user;
    try {
      const count = db.prepare('SELECT COUNT(*) AS count FROM users').get().count;
      if (count > 0) throw new HttpError(409, 'Initial setup is already complete. Sign in instead.');
      const id = randomId('usr_');
      const t = now();
      db.prepare('INSERT INTO users (id, email, name, password_hash, role, created_at) VALUES (?, ?, ?, ?, ?, ?)')
        .run(id, email, name, hashPassword(password), 'admin', t);
      user = db.prepare('SELECT * FROM users WHERE id = ?').get(id);
      db.exec('COMMIT');
    } catch (error) {
      try { db.exec('ROLLBACK'); } catch { /* ignore */ }
      throw error;
    }
    audit('admin', user.id, 'auth.setup', user.email, null, req);
    res.status(201).json(issueTokens(user));
  });

  app.post('/api/auth/login', authLimiter, (req, res) => {
    const email = normalizeEmail(req.body?.email);
    const password = typeof req.body?.password === 'string' ? req.body.password : '';
    const user = db.prepare('SELECT * FROM users WHERE email = ?').get(email);
    if (!user || !verifyPassword(password, user.password_hash)) {
      audit('unknown', null, 'auth.login_failed', email, null, req);
      throw new HttpError(401, 'Email or password is incorrect.');
    }
    audit('admin', user.id, 'auth.login', user.email, null, req);
    res.json(issueTokens(user));
  });

  app.post('/api/auth/refresh', authLimiter, (req, res) => {
    const refreshToken = typeof req.body?.refreshToken === 'string' ? req.body.refreshToken : '';
    if (!refreshToken) throw new HttpError(400, 'refreshToken is required.');
    const hash = sha256(refreshToken);
    const row = db.prepare('SELECT * FROM refresh_tokens WHERE token_hash = ?').get(hash);
    if (!row || row.expires_at <= now()) {
      if (row) db.prepare('DELETE FROM refresh_tokens WHERE token_hash = ?').run(hash);
      throw new HttpError(401, 'Refresh token is invalid or expired.');
    }
    const user = db.prepare('SELECT * FROM users WHERE id = ?').get(row.user_id);
    if (!user) throw new HttpError(401, 'Account no longer exists.');
    res.json(issueTokens(user, hash));
  });

  app.post('/api/auth/logout', (req, res) => {
    const refreshToken = typeof req.body?.refreshToken === 'string' ? req.body.refreshToken : '';
    if (refreshToken) db.prepare('DELETE FROM refresh_tokens WHERE token_hash = ?').run(sha256(refreshToken));
    res.status(204).end();
  });

  app.get('/api/auth/me', adminAuth, (req, res) => {
    res.json({ user: serializeUser(req.user) });
  });

  app.patch('/api/auth/account', adminAuth, (req, res) => {
    const name = cleanText(req.body?.name, 80);
    if (!name) throw new HttpError(400, 'Name is required.');
    db.prepare('UPDATE users SET name = ? WHERE id = ?').run(name, req.user.id);
    audit('admin', req.user.id, 'auth.account_update', req.user.id, { name }, req);
    res.json({ user: serializeUser(db.prepare('SELECT * FROM users WHERE id = ?').get(req.user.id)) });
  });

  app.post('/api/auth/change-password', adminAuth, authLimiter, (req, res) => {
    const currentPassword = typeof req.body?.currentPassword === 'string' ? req.body.currentPassword : '';
    const newPassword = typeof req.body?.newPassword === 'string' ? req.body.newPassword : '';
    if (!verifyPassword(currentPassword, req.user.password_hash)) throw new HttpError(401, 'Current password is incorrect.');
    if (newPassword.length < 8 || newPassword.length > 200) throw new HttpError(400, 'New password must be 8 to 200 characters.');
    db.prepare('UPDATE users SET password_hash = ? WHERE id = ?').run(hashPassword(newPassword), req.user.id);
    db.prepare('DELETE FROM refresh_tokens WHERE user_id = ?').run(req.user.id);
    audit('admin', req.user.id, 'auth.change_password', req.user.id, null, req);
    // Existing access tokens stay valid until they expire (15 minutes). All refresh
    // tokens are revoked, so the account must sign in again after that.
    res.json({ ok: true, message: 'Password changed. Other sessions cannot refresh their tokens.' });
  });

  // ---------- pairing ----------

  app.post('/api/pairing-codes', adminAuth, (req, res) => {
    const minutes = Math.min(60, Math.max(5, Number(req.body?.expiresInMinutes) || 10));
    const code = generatePairingCode(8);
    const t = now();
    const expiresAt = t + minutes * 60 * 1000;
    db.prepare('INSERT INTO pairing_codes (code_hash, owner_id, expires_at, created_at) VALUES (?, ?, ?, ?)')
      .run(sha256(code), req.user.id, expiresAt, t);
    audit('admin', req.user.id, 'pairing_code.create', null, { expiresAt: iso(expiresAt) }, req);
    res.status(201).json({ code, expiresAt: iso(expiresAt), expiresInMinutes: minutes });
  });

  app.post('/api/pair/claim', claimLimiter, (req, res) => {
    const code = normalizePairingCode(req.body?.code);
    if (code.length !== 8) throw new HttpError(400, 'Enter the 8-character pairing code.');
    const name = cleanText(req.body?.name, 80) || 'Android device';
    const model = cleanText(req.body?.model, 80) || null;
    const appVersion = cleanText(req.body?.appVersion, 30) || null;
    const intervalSec = Math.min(3600, Math.max(15, Number(req.body?.intervalSec) || 30));
    const retentionDays = Math.min(365, Math.max(1, Number(req.body?.retentionDays) || 30));
    const codeHash = sha256(code);
    const deviceToken = randomToken(32);
    const deviceId = randomId('dev_');
    const t = now();
    let row;
    db.exec('BEGIN IMMEDIATE');
    try {
      const pairing = db.prepare('SELECT * FROM pairing_codes WHERE code_hash = ?').get(codeHash);
      if (!pairing || pairing.used_at != null || pairing.expires_at <= t) {
        throw new HttpError(410, 'Pairing code is invalid, used, or expired. Ask the administrator for a new code.');
      }
      db.prepare(`INSERT INTO devices
        (id, owner_id, name, model, platform, app_version, token_hash, sharing_enabled, interval_sec,
         retention_days, last_seen, created_at)
        VALUES (?, ?, ?, ?, 'android', ?, ?, 1, ?, ?, ?, ?)`)
        .run(deviceId, pairing.owner_id, name, model, appVersion, sha256(deviceToken), intervalSec, retentionDays, t, t);
      db.prepare('UPDATE pairing_codes SET used_at = ? WHERE code_hash = ?').run(t, codeHash);
      row = db.prepare('SELECT * FROM devices WHERE id = ?').get(deviceId);
      db.exec('COMMIT');
    } catch (error) {
      try { db.exec('ROLLBACK'); } catch { /* ignore */ }
      throw error;
    }
    audit('device', row.id, 'device.claim', row.id, { name }, req);
    res.status(201).json({ deviceId: row.id, deviceToken, device: deviceView(row) });
  });

  // ---------- device routes ----------

  app.get('/api/device/me', deviceAuth, (req, res) => {
    const session = latestOpenSession(req.device.id);
    res.json({ device: deviceView(req.device), pendingScreenSession: session ? sessionView(session) : null });
  });

  app.post('/api/device/locations', deviceAuth, locationLimiter, (req, res) => {
    const b = req.body || {};
    if (b.device_id && b.device_id !== req.device.id) throw new HttpError(403, 'device_id does not match the paired device.');
    const lat = asNumber(b.lat);
    const lon = asNumber(b.lon);
    if (lat == null || lat < -90 || lat > 90) throw new HttpError(400, 'lat must be between -90 and 90.');
    if (lon == null || lon < -180 || lon > 180) throw new HttpError(400, 'lon must be between -180 and 180.');
    const t = now();
    let ts = toMs(b.ts);
    if (ts == null) ts = t;
    if (ts > t + 5 * 60 * 1000) throw new HttpError(400, 'ts cannot be more than 5 minutes in the future.');
    const accuracy = asNumber(b.accuracy_meters);
    if (accuracy != null && (accuracy < 0 || accuracy > 100000)) throw new HttpError(400, 'accuracy_meters is out of range.');
    const altitude = asNumber(b.altitude_meters);
    if (altitude != null && (altitude < -500 || altitude > 100000)) throw new HttpError(400, 'altitude_meters is out of range.');
    const speed = asNumber(b.speed_mps);
    if (speed != null && (speed < 0 || speed > 1000)) throw new HttpError(400, 'speed_mps is out of range.');
    const heading = asNumber(b.heading_deg);
    if (heading != null && (heading < 0 || heading > 360)) throw new HttpError(400, 'heading_deg is out of range.');
    const battery = asNumber(b.battery_pct);
    if (battery != null && (battery < 0 || battery > 100)) throw new HttpError(400, 'battery_pct is out of range.');
    if (b.charging != null && typeof b.charging !== 'boolean') throw new HttpError(400, 'charging must be true or false.');
    const intervalSec = b.interval_sec == null ? null : Math.min(3600, Math.max(15, Number(b.interval_sec)));
    if (b.interval_sec != null && !Number.isFinite(intervalSec)) throw new HttpError(400, 'interval_sec is invalid.');
    const retentionDays = b.retention_days == null ? null : Math.min(365, Math.max(1, Number(b.retention_days)));
    if (b.retention_days != null && !Number.isFinite(retentionDays)) throw new HttpError(400, 'retention_days is invalid.');
    const source = cleanText(b.source, 24) || 'background';
    const device = req.device;

    const nextInterval = intervalSec ?? device.interval_sec;
    const nextRetention = retentionDays ?? device.retention_days;
    const isNewer = device.last_location_at == null || ts >= device.last_location_at;
    const nextCharging = b.charging == null ? device.charging : (b.charging ? 1 : 0);

    db.exec('BEGIN IMMEDIATE');
    try {
      db.prepare(`INSERT INTO locations
        (device_id, lat, lon, accuracy_meters, altitude_meters, speed_mps, heading_deg, battery_pct, charging, ts, received_at, source)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)`)
        .run(device.id, lat, lon, accuracy, altitude, speed, heading, battery,
          b.charging == null ? null : (b.charging ? 1 : 0), ts, t, source);
      if (isNewer) {
        db.prepare(`UPDATE devices SET last_lat = ?, last_lon = ?, last_accuracy = ?, last_speed = ?,
                    last_location_at = ?, battery_pct = ?, charging = ?, last_seen = ?, interval_sec = ?, retention_days = ?
                    WHERE id = ?`)
          .run(lat, lon, accuracy, speed, ts, battery ?? device.battery_pct, nextCharging, t, nextInterval, nextRetention, device.id);
      } else {
        // A buffered older point must not roll back the current battery reading.
        db.prepare(`UPDATE devices SET last_seen = ?, interval_sec = ?, retention_days = ? WHERE id = ?`)
          .run(t, nextInterval, nextRetention, device.id);
      }
      db.prepare('DELETE FROM locations WHERE device_id = ? AND ts < ?')
        .run(device.id, t - nextRetention * 24 * 3600 * 1000);
      db.exec('COMMIT');
    } catch (error) {
      try { db.exec('ROLLBACK'); } catch { /* ignore */ }
      throw error;
    }

    const updated = db.prepare('SELECT * FROM devices WHERE id = ?').get(device.id);
    const view = deviceView(updated);
    broadcastToAdmins(device.owner_id, { type: 'device_update', device: view });
    res.status(201).json({ ok: true, acceptedAt: iso(t), device: view });
  });

  app.post('/api/device/screen/:id/accept', deviceAuth, (req, res) => {
    const session = db.prepare('SELECT * FROM screen_sessions WHERE id = ? AND device_id = ?')
      .get(req.params.id, req.device.id);
    if (!session) throw new HttpError(404, 'Screen request not found.');
    const t = now();
    if (session.status !== 'pending') {
      if (session.status === 'expired' || session.expires_at <= t) throw new HttpError(410, 'Screen request has expired.');
      throw new HttpError(409, `Screen request is already ${session.status}.`);
    }
    if (session.expires_at <= t) {
      endScreenSession(session, { status: 'expired', endedBy: 'system', reason: 'request_timeout' });
      throw new HttpError(410, 'Screen request has expired.');
    }
    db.prepare(`UPDATE screen_sessions SET status = 'accepted', accepted_at = ?, expires_at = ?, reason = 'awaiting_android_permission'
                WHERE id = ? AND status = 'pending'`).run(t, t + config.screenSessionTtlMs, session.id);
    const updated = getSession(session.id);
    broadcastScreenUpdate(updated);
    audit('device', req.device.id, 'screen.accept', session.id, null, req);
    res.json({ session: sessionView(updated) });
  });

  app.post('/api/device/screen/:id/decline', deviceAuth, (req, res) => {
    const session = db.prepare('SELECT * FROM screen_sessions WHERE id = ? AND device_id = ?')
      .get(req.params.id, req.device.id);
    if (!session) throw new HttpError(404, 'Screen request not found.');
    if (session.status !== 'pending' && session.status !== 'accepted') {
      throw new HttpError(409, `Screen request is already ${session.status}.`);
    }
    const view = endScreenSession(session, {
      status: 'declined', endedBy: 'device', reason: cleanText(req.body?.reason, 80) || 'declined_by_device',
    });
    audit('device', req.device.id, 'screen.decline', session.id, null, req);
    res.json({ session: view });
  });

  app.post('/api/device/screen/:id/end', deviceAuth, (req, res) => {
    const session = db.prepare('SELECT * FROM screen_sessions WHERE id = ? AND device_id = ?')
      .get(req.params.id, req.device.id);
    if (!session) throw new HttpError(404, 'Screen session not found.');
    if (session.status === 'pending') {
      const view = endScreenSession(session, {
        status: 'declined', endedBy: 'device', reason: cleanText(req.body?.reason, 80) || 'declined_by_device',
      });
      return res.json({ session: view });
    }
    if (!['accepted', 'active'].includes(session.status)) return res.json({ session: sessionView(session) });
    const view = endScreenSession(session, {
      status: 'ended', endedBy: 'device', reason: cleanText(req.body?.reason, 80) || 'ended_by_device',
    });
    audit('device', req.device.id, 'screen.end', session.id, { reason: req.body?.reason || null }, req);
    res.json({ session: view });
  });

  // ---------- admin device routes ----------

  app.get('/api/devices', adminAuth, (req, res) => {
    const rows = db.prepare('SELECT * FROM devices WHERE owner_id = ? AND revoked_at IS NULL ORDER BY created_at DESC')
      .all(req.user.id);
    res.json({ devices: rows.map(deviceView), serverTime: iso(now()) });
  });

  app.get('/api/devices/:id', adminAuth, (req, res) => {
    res.json({ device: deviceView(ownDevice(req)), serverTime: iso(now()) });
  });

  app.patch('/api/devices/:id', adminAuth, (req, res) => {
    const device = ownDevice(req);
    const name = cleanText(req.body?.name, 80);
    if (!name) throw new HttpError(400, 'Device name is required.');
    db.prepare('UPDATE devices SET name = ? WHERE id = ? AND owner_id = ?').run(name, device.id, req.user.id);
    audit('admin', req.user.id, 'device.rename', device.id, { name }, req);
    res.json({ device: deviceView(db.prepare('SELECT * FROM devices WHERE id = ?').get(device.id)) });
  });

  app.delete('/api/devices/:id', adminAuth, (req, res) => {
    const device = ownDevice(req);
    db.prepare('UPDATE devices SET revoked_at = ? WHERE id = ?').run(now(), device.id);
    const open = db.prepare(`SELECT * FROM screen_sessions WHERE device_id = ? AND ${ACTIVE_SCREEN_SQL}`).all(device.id);
    for (const session of open) {
      endScreenSession(session, { status: 'revoked', endedBy: 'admin', reason: 'device_revoked' });
    }
    audit('admin', req.user.id, 'device.revoke', device.id, { name: device.name }, req);
    res.status(204).end();
  });

  app.get('/api/devices/:id/locations', adminAuth, (req, res) => {
    const device = ownDevice(req);
    const hours = Math.min(720, Math.max(1, Number(req.query.hours) || 24));
    const limit = Math.min(1000, Math.max(1, Number(req.query.limit) || 500));
    const from = now() - hours * 3600 * 1000;
    const rows = db.prepare(`SELECT * FROM locations WHERE device_id = ? AND ts >= ? ORDER BY ts DESC LIMIT ?`)
      .all(device.id, from, limit).reverse();
    res.json({
      deviceId: device.id, hours,
      points: rows.map((row) => ({
        lat: row.lat, lon: row.lon, accuracyMeters: row.accuracy_meters,
        altitudeMeters: row.altitude_meters, speedMps: row.speed_mps, headingDeg: row.heading_deg,
        batteryPct: row.battery_pct, charging: row.charging == null ? null : Boolean(row.charging),
        ts: iso(row.ts), source: row.source,
      })),
    });
  });

  app.get('/api/devices/:id/screen', adminAuth, (req, res) => {
    const device = ownDevice(req);
    res.json({ session: sessionView(latestSession(device.id)) });
  });

  app.post('/api/devices/:id/screen/request', adminAuth, (req, res) => {
    const device = ownDevice(req);
    const t = now();
    const existing = latestOpenSession(device.id);
    if (existing) {
      if (existing.expires_at > t) return res.status(200).json({ session: sessionView(existing), reused: true });
      endScreenSession(existing, { status: 'expired', endedBy: 'system', reason: 'session_expired' });
    }
    const id = randomId('scr_');
    db.prepare(`INSERT INTO screen_sessions (id, device_id, owner_id, status, requested_at, expires_at)
                VALUES (?, ?, ?, 'pending', ?, ?)`).run(id, device.id, req.user.id, t, t + config.pendingScreenTtlMs);
    const session = getSession(id);
    broadcastScreenUpdate(session);
    audit('admin', req.user.id, 'screen.request', id, { deviceId: device.id }, req);
    res.status(201).json({ session: sessionView(session) });
  });

  app.post('/api/devices/:id/screen/end', adminAuth, (req, res) => {
    const device = ownDevice(req);
    const session = latestOpenSession(device.id);
    if (!session) throw new HttpError(404, 'No open screen session for this device.');
    const view = endScreenSession(session, { status: 'ended', endedBy: 'admin', reason: 'ended_by_admin' });
    audit('admin', req.user.id, 'screen.end', session.id, { deviceId: device.id }, req);
    res.json({ session: view });
  });

  // ---------- notifications & audit ----------

  app.get('/api/notifications', adminAuth, (req, res) => {
    const limit = Math.min(200, Math.max(1, Number(req.query.limit) || 100));
    const rows = db.prepare(`SELECT n.*, d.name AS device_name FROM notifications n
      LEFT JOIN devices d ON d.id = n.device_id WHERE n.owner_id = ? ORDER BY n.created_at DESC LIMIT ?`)
      .all(req.user.id, limit);
    res.json({ notifications: rows.map(notificationView), unread: rows.filter((row) => !row.read_at).length });
  });

  app.post('/api/notifications/read-all', adminAuth, (req, res) => {
    const result = db.prepare('UPDATE notifications SET read_at = ? WHERE owner_id = ? AND read_at IS NULL')
      .run(now(), req.user.id);
    res.json({ updated: Number(result.changes) });
  });

  app.post('/api/notifications/:id/read', adminAuth, (req, res) => {
    const result = db.prepare('UPDATE notifications SET read_at = COALESCE(read_at, ?) WHERE id = ? AND owner_id = ?')
      .run(now(), req.params.id, req.user.id);
    if (Number(result.changes) === 0) throw new HttpError(404, 'Notification not found.');
    res.json({ ok: true });
  });

  app.get('/api/audit', adminAuth, (req, res) => {
    const limit = Math.min(200, Math.max(1, Number(req.query.limit) || 100));
    const rows = db.prepare('SELECT * FROM audit_logs ORDER BY created_at DESC LIMIT ?').all(limit);
    res.json({
      logs: rows.map((row) => ({
        id: row.id, actorType: row.actor_type, actorId: row.actor_id, action: row.action,
        target: row.target, detail: row.detail ? (() => { try { return JSON.parse(row.detail); } catch { return row.detail; } })() : null,
        createdAt: iso(row.created_at),
      })),
    });
  });

  // ---------- static admin web ----------

  const webOut = path.resolve(__dirname, '../../admin-web/out');
  if (fs.existsSync(path.join(webOut, 'index.html'))) {
    app.use(express.static(webOut, { index: 'index.html', maxAge: '1h' }));
    app.get('/', (req, res) => res.sendFile(path.join(webOut, 'index.html')));
  } else {
    app.get('/', (req, res) => {
      res.json({ service: 'family-monitor-backend', message: 'Admin web dashboard is not built. Run npm run build in admin-web.' });
    });
  }

  app.use('/api', (req, res) => {
    res.status(404).json({ error: 'API endpoint not found.' });
  });

  // ---------- error handling ----------

  app.use((error, req, res, next) => {
    if (res.headersSent) return next(error);
    if (error?.type === 'entity.too.large') {
      return res.status(413).json({ error: 'Request body is too large.' });
    }
    if (error instanceof SyntaxError && error.status === 400 && 'body' in error) {
      return res.status(400).json({ error: 'Request body must be valid JSON.' });
    }
    const status = error instanceof HttpError ? error.status : 500;
    if (status >= 500) console.error('[api] unhandled error:', error);
    res.status(status).json({ error: status >= 500 ? 'Internal server error.' : error.message });
  });

  function close() {
    for (const set of accountSockets.values()) for (const socket of set) socket.terminate();
    for (const live of liveScreens.values()) {
      if (live.device) live.device.terminate();
      for (const socket of live.admins) socket.terminate();
    }
    accountSockets.clear();
    liveScreens.clear();
    try { wss.close(); } catch { /* ignore */ }
    try { db.close(); } catch { /* ignore */ }
  }

  return { app, attachWebSocket, runMaintenance, close, db, config };
}
