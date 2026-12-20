import test from 'node:test';
import assert from 'node:assert/strict';
import http from 'node:http';
import { createApp } from '../src/app.js';
import WebSocket from 'ws';

async function startServer(options = {}) {
  const ctx = createApp({
    dbPath: ':memory:', jwtSecret: 'test-secret-'.repeat(4), disableRateLimit: true,
    offlineMs: 90_000, ...options,
  });
  const server = http.createServer(ctx.app);
  ctx.attachWebSocket(server);
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  const base = `http://127.0.0.1:${server.address().port}`;
  const wsBase = `ws://127.0.0.1:${server.address().port}`;
  async function api(method, path, { token, deviceToken, body } = {}) {
    const headers = {};
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    if (token) headers.Authorization = `Bearer ${token}`;
    if (deviceToken) headers['X-Device-Token'] = deviceToken;
    const response = await fetch(base + path, {
      method, headers, body: body === undefined ? undefined : JSON.stringify(body),
    });
    const text = await response.text();
    let json = null;
    try { json = text ? JSON.parse(text) : null; } catch { /* not json */ }
    return { status: response.status, json, text };
  }
  async function close() {
    ctx.close();
    await new Promise((resolve) => server.close(resolve));
  }
  return { ctx, api, base, wsBase, close };
}

async function bootstrap(api) {
  const setup = await api('POST', '/api/auth/setup', { body: { name: 'Admin', email: 'admin@example.test', password: 'strong-pass-123' } });
  assert.equal(setup.status, 201);
  const token = setup.json.accessToken;
  const code = await api('POST', '/api/pairing-codes', { token, body: {} });
  assert.equal(code.status, 201);
  assert.match(code.json.code, /^[0-9A-Z]{8}$/);
  const claim = await api('POST', '/api/pair/claim', {
    body: { code: code.json.code, name: 'Mum phone', model: 'Pixel 8', appVersion: '1.0.0' },
  });
  assert.equal(claim.status, 201);
  return { token, refreshToken: setup.json.refreshToken, code: code.json.code, claim: claim.json };
}

function locationBody(overrides = {}) {
  return {
    ts: new Date().toISOString(), lat: 51.5007, lon: -0.1246, accuracy_meters: 8.5,
    battery_pct: 76, charging: false, source: 'background', ...overrides,
  };
}

function waitFor(fn, timeoutMs = 3000) {
  return new Promise((resolve, reject) => {
    const start = Date.now();
    const tick = () => {
      try {
        const value = fn();
        if (value) return resolve(value);
      } catch (error) { return reject(error); }
      if (Date.now() - start > timeoutMs) return reject(new Error('Timed out waiting for condition'));
      setTimeout(tick, 25);
    };
    tick();
  });
}

test('initial setup can run once, login works and refresh rotates tokens', async (t) => {
  const s = await startServer();
  t.after(s.close);
  const setup = await s.api('POST', '/api/auth/setup', { body: { name: 'Admin', email: 'Admin@Example.test', password: 'strong-pass-123' } });
  assert.equal(setup.status, 201);
  assert.equal(setup.json.user.email, 'admin@example.test');
  assert.equal(setup.json.user.role, 'admin');
  assert.ok(setup.json.accessToken);
  assert.equal((await s.api('POST', '/api/auth/setup', { body: { name: 'Other', email: 'x@y.test', password: 'strong-pass-123' } })).status, 409);
  assert.equal((await s.api('POST', '/api/auth/login', { body: { email: 'admin@example.test', password: 'wrong-pass' } })).status, 401);
  const login = await s.api('POST', '/api/auth/login', { body: { email: 'admin@example.test', password: 'strong-pass-123' } });
  assert.equal(login.status, 200);
  const refreshed = await s.api('POST', '/api/auth/refresh', { body: { refreshToken: login.json.refreshToken } });
  assert.equal(refreshed.status, 200);
  assert.notEqual(refreshed.json.refreshToken, login.json.refreshToken);
  assert.equal((await s.api('POST', '/api/auth/refresh', { body: { refreshToken: login.json.refreshToken } })).status, 401);
  const me = await s.api('GET', '/api/auth/me', { token: refreshed.json.accessToken });
  assert.equal(me.status, 200);
  assert.equal(me.json.user.email, 'admin@example.test');
  const logout = await s.api('POST', '/api/auth/logout', { body: { refreshToken: refreshed.json.refreshToken } });
  assert.equal(logout.status, 204);
  assert.equal((await s.api('POST', '/api/auth/refresh', { body: { refreshToken: refreshed.json.refreshToken } })).status, 401);
});

test('password change revokes existing refresh tokens', async (t) => {
  const s = await startServer();
  t.after(s.close);
  const { token, refreshToken } = await bootstrap(s.api);
  const bad = await s.api('POST', '/api/auth/change-password', { token, body: { currentPassword: 'nope', newPassword: 'another-pass-456' } });
  assert.equal(bad.status, 401);
  const ok = await s.api('POST', '/api/auth/change-password', { token, body: { currentPassword: 'strong-pass-123', newPassword: 'another-pass-456' } });
  assert.equal(ok.status, 200);
  assert.equal((await s.api('POST', '/api/auth/refresh', { body: { refreshToken } })).status, 401);
  assert.equal((await s.api('POST', '/api/auth/login', { body: { email: 'admin@example.test', password: 'strong-pass-123' } })).status, 401);
  assert.equal((await s.api('POST', '/api/auth/login', { body: { email: 'admin@example.test', password: 'another-pass-456' } })).status, 200);
});

test('pairing code is single-use, expires, and unauthenticated APIs are protected', async (t) => {
  const s = await startServer();
  t.after(s.close);
  const { token, code } = await bootstrap(s.api);
  assert.equal((await s.api('POST', '/api/pair/claim', { body: { code, name: 'Duplicate' } })).status, 410);
  assert.equal((await s.api('POST', '/api/pair/claim', { body: { code: 'ZZZZZZZZ', name: 'Bad' } })).status, 410);
  assert.equal((await s.api('POST', '/api/pair/claim', { body: { code: 'abc', name: 'Bad' } })).status, 400);
  assert.equal((await s.api('GET', '/api/devices')).status, 401);
  assert.equal((await s.api('GET', '/api/device/me')).status, 401);
  assert.equal((await s.api('POST', '/api/device/locations', { body: locationBody() })).status, 401);
  const expiredCode = await s.api('POST', '/api/pairing-codes', { token, body: {} });
  s.ctx.db.prepare('UPDATE pairing_codes SET expires_at = ? WHERE used_at IS NULL').run(Date.now() - 1000);
  assert.equal((await s.api('POST', '/api/pair/claim', { body: { code: expiredCode.json.code, name: 'Late' } })).status, 410);
});

test('location ingest stores history, validates input, enforces device ownership and computes status', async (t) => {
  const s = await startServer();
  t.after(s.close);
  const { token, refreshToken } = await bootstrap(s.api);
  const second = await s.api('POST', '/api/auth/setup', { body: { email: 'other@example.test', password: 'strong-pass-123' } });
  assert.equal(second.status, 409);
  // Create a second admin directly in the DB to test cross-account isolation.
  s.ctx.db.prepare('INSERT INTO users (id, email, name, password_hash, role, created_at) VALUES (?, ?, ?, ?, ?, ?)')
    .run('usr_other', 'other@example.test', 'Other', 'x', 'admin', Date.now());
  const otherAccess = (await import('../src/util.js')).signJwt({ sub: 'usr_other', email: 'other@example.test', role: 'admin', type: 'access' }, 'test-secret-'.repeat(4), 300);

  const code = await s.api('POST', '/api/pairing-codes', { token, body: {} });
  const claim = await s.api('POST', '/api/pair/claim', { body: { code: code.json.code, name: 'Child phone', model: 'Pixel 8' } });
  const deviceToken = claim.json.deviceToken;
  const deviceId = claim.json.deviceId;

  assert.equal((await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ lat: 91 }) })).status, 400);
  assert.equal((await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ lon: 200 }) })).status, 400);
  assert.equal((await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ battery_pct: 101 }) })).status, 400);
  assert.equal((await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ ts: new Date(Date.now() + 3600_000).toISOString() }) })).status, 400);
  assert.equal((await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ device_id: 'dev_other' }) })).status, 403);
  assert.equal((await s.api('GET', `/api/devices/${deviceId}`, { token: otherAccess })).status, 404);
  assert.equal((await s.api('GET', `/api/devices/${deviceId}/locations`, { token: otherAccess })).status, 404);

  const firstTs = Date.now() - 60_000;
  const first = await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ ts: new Date(firstTs).toISOString(), lat: 51.5, battery_pct: 55 }) });
  assert.equal(first.status, 201);
  const secondLoc = await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ lat: 51.51, lon: -0.13, battery_pct: 15, charging: true, accuracy_meters: 5 }) });
  assert.equal(secondLoc.status, 201);
  // An older buffered point must not replace the current position.
  const old = await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ ts: new Date(firstTs - 10_000).toISOString(), lat: 40, lon: 3, battery_pct: 99 }) });
  assert.equal(old.status, 201);
  assert.equal(old.json.device.location.lat, 51.51);
  assert.equal(old.json.device.batteryPct, 15);

  const list = await s.api('GET', '/api/devices', { token });
  assert.equal(list.status, 200);
  assert.equal(list.json.devices.length, 2);
  const device = list.json.devices.find((d) => d.id === deviceId);
  assert.equal(device.name, 'Child phone');
  assert.equal(device.model, 'Pixel 8');
  assert.equal(device.online, true);
  assert.equal(device.stale, false);
  assert.equal(device.batteryPct, 15);
  assert.equal(device.charging, true);
  assert.equal(device.sharingEnabled, true);
  assert.equal(device.location.lat, 51.51);

  const history = await s.api('GET', `/api/devices/${deviceId}/locations?hours=24`, { token });
  assert.equal(history.status, 200);
  assert.equal(history.json.points.length, 3);
  assert.equal(history.json.points[0].lat, 40);
  assert.equal(history.json.points[2].lat, 51.51);

  const me = await s.api('GET', '/api/device/me', { deviceToken });
  assert.equal(me.status, 200);
  assert.equal(me.json.device.id, deviceId);
  assert.equal(me.json.pendingScreenSession, null);

  // Token rotation on logout makes the refresh token unusable.
  await s.api('POST', '/api/auth/logout', { body: { refreshToken } });
});

test('maintenance detects offline, stale and low battery without duplicate notifications', async (t) => {
  const s = await startServer();
  t.after(s.close);
  const { token, claim } = await bootstrap(s.api);
  const deviceToken = claim.deviceToken;
  const deviceId = claim.deviceId;
  assert.equal((await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ battery_pct: 12 }) })).status, 201);
  // Simulate 10 minutes without contact.
  s.ctx.db.prepare('UPDATE devices SET last_seen = ?, last_location_at = ? WHERE id = ?').run(Date.now() - 600_000, Date.now() - 600_000, deviceId);
  s.ctx.runMaintenance();
  s.ctx.runMaintenance();
  const first = await s.api('GET', '/api/notifications', { token });
  assert.equal(first.status, 200);
  assert.equal(first.json.notifications.length, 3);
  assert.deepEqual(new Set(first.json.notifications.map((n) => n.type)), new Set(['device_offline', 'location_stale', 'battery_low']));
  assert.equal(first.json.unread, 3);
  assert.equal((await s.api('GET', '/api/notifications')).status, 401);

  // A fresh report clears the status; a later outage produces one new notification per event.
  assert.equal((await s.api('POST', '/api/device/locations', { deviceToken, body: locationBody({ battery_pct: 80 }) })).status, 201);
  const fresh = await s.api('GET', `/api/devices/${deviceId}`, { token });
  assert.equal(fresh.json.device.online, true);
  assert.equal(fresh.json.device.stale, false);

  const read = await s.api('POST', `/api/notifications/${first.json.notifications[0].id}/read`, { token });
  assert.equal(read.status, 200);
  const afterRead = await s.api('GET', '/api/notifications', { token });
  assert.equal(afterRead.json.unread, 2);
  const readAll = await s.api('POST', '/api/notifications/read-all', { token });
  assert.equal(readAll.status, 200);
  assert.equal(readAll.json.updated, 2);
});

test('revoking a device immediately blocks ingest and removes it from the admin list', async (t) => {
  const s = await startServer();
  t.after(s.close);
  const { token, claim } = await bootstrap(s.api);
  assert.equal((await s.api('DELETE', `/api/devices/${claim.deviceId}`, { token })).status, 204);
  assert.equal((await s.api('POST', '/api/device/locations', { deviceToken: claim.deviceToken, body: locationBody() })).status, 401);
  assert.equal((await s.api('GET', '/api/device/me', { deviceToken: claim.deviceToken })).status, 401);
  assert.equal((await s.api('GET', `/api/devices/${claim.deviceId}`, { token })).status, 404);
  const list = await s.api('GET', '/api/devices', { token });
  assert.equal(list.json.devices.length, 0);
});

test('screen assistance follows request, consent, streaming, reconnect and end lifecycle', async (t) => {
  const s = await startServer({ pendingScreenTtlMs: 5_000, screenSessionTtlMs: 60_000 });
  t.after(s.close);
  const { token, claim } = await bootstrap(s.api);
  const deviceToken = claim.deviceToken;
  const deviceId = claim.deviceId;

  const request = await s.api('POST', `/api/devices/${deviceId}/screen/request`, { token });
  assert.equal(request.status, 201);
  assert.equal(request.json.session.status, 'pending');
  const sessionId = request.json.session.id;
  const reused = await s.api('POST', `/api/devices/${deviceId}/screen/request`, { token });
  assert.equal(reused.status, 200);
  assert.equal(reused.json.session.id, sessionId);

  const pending = await s.api('GET', '/api/device/me', { deviceToken });
  assert.equal(pending.json.pendingScreenSession.id, sessionId);

  const accepted = await s.api('POST', `/api/device/screen/${sessionId}/accept`, { deviceToken });
  assert.equal(accepted.status, 200);
  assert.equal(accepted.json.session.status, 'accepted');

  const adminSocket = new WebSocket(`${s.wsBase}/api/screen/stream?sessionId=${sessionId}&role=admin&token=${token}`);
  const frames = [];
  adminSocket.on('message', (data, isBinary) => { if (isBinary) frames.push(Buffer.from(data)); });
  await new Promise((resolve, reject) => { adminSocket.once('open', resolve); adminSocket.once('error', reject); });

  const deviceSocket = new WebSocket(`${s.wsBase}/api/screen/stream?sessionId=${sessionId}&role=device&token=${deviceToken}`);
  await new Promise((resolve, reject) => { deviceSocket.once('open', resolve); deviceSocket.once('error', reject); });
  deviceSocket.send(Buffer.from([0xff, 0xd8, 0xff, 0xd9]));

  await waitFor(() => frames.length === 1);
  assert.deepEqual(frames[0], Buffer.from([0xff, 0xd8, 0xff, 0xd9]));
  const active = await s.api('GET', `/api/devices/${deviceId}/screen`, { token });
  assert.equal(active.json.session.status, 'active');
  assert.ok(active.json.session.startedAt);

  // A transient device socket drop keeps the session approved and waiting for a reconnect.
  deviceSocket.close();
  await waitFor(async () => true);
  await new Promise((resolve) => setTimeout(resolve, 150));
  const waiting = await s.api('GET', `/api/devices/${deviceId}/screen`, { token });
  assert.equal(waiting.json.session.status, 'accepted');
  assert.equal(waiting.json.session.reason, 'waiting_for_device_reconnect');

  const reconnect = new WebSocket(`${s.wsBase}/api/screen/stream?sessionId=${sessionId}&role=device&token=${deviceToken}`);
  await new Promise((resolve, reject) => { reconnect.once('open', resolve); reconnect.once('error', reject); });
  reconnect.send(Buffer.from([1, 2, 3]));
  await waitFor(() => frames.length === 2);
  const resumed = await s.api('GET', `/api/devices/${deviceId}/screen`, { token });
  assert.equal(resumed.json.session.status, 'active');

  const ended = await s.api('POST', `/api/devices/${deviceId}/screen/end`, { token });
  assert.equal(ended.status, 200);
  assert.equal(ended.json.session.status, 'ended');
  assert.equal(ended.json.session.endedBy, 'admin');
  const closed = await new Promise((resolve) => {
    if (reconnect.readyState === WebSocket.CLOSED) return resolve(true);
    reconnect.once('close', () => resolve(true));
    setTimeout(() => resolve(false), 1500);
  });
  assert.equal(closed, true);
  if (adminSocket.readyState === WebSocket.OPEN) adminSocket.close();

  const notifications = await s.api('GET', '/api/notifications', { token });
  const types = notifications.json.notifications.map((n) => n.type);
  assert.ok(types.includes('screen_started'));
  assert.ok(types.includes('screen_ended'));
  const request2 = await s.api('POST', `/api/devices/${deviceId}/screen/request`, { token });
  const declined = await s.api('POST', `/api/device/screen/${request2.json.session.id}/decline`, { deviceToken });
  assert.equal(declined.json.session.status, 'declined');
  const notifications2 = await s.api('GET', '/api/notifications', { token });
  assert.ok(notifications2.json.notifications.some((n) => n.type === 'screen_declined'));
});

test('screen request cannot be approved by a different device and pending requests expire', async (t) => {
  const s = await startServer({ pendingScreenTtlMs: 50 });
  t.after(s.close);
  const { token, claim } = await bootstrap(s.api);
  const code2 = await s.api('POST', '/api/pairing-codes', { token, body: {} });
  assert.equal(code2.status, 201, JSON.stringify(code2.json));
  const claim2 = await s.api('POST', '/api/pair/claim', { body: { code: code2.json.code, name: 'Second phone' } });
  assert.equal(claim2.status, 201, JSON.stringify(claim2.json));
  const request = await s.api('POST', `/api/devices/${claim.deviceId}/screen/request`, { token });
  assert.equal(request.status, 201);
  const sessionId = request.json.session.id;
  const wrongDevice = await s.api('POST', `/api/device/screen/${sessionId}/accept`, { deviceToken: claim2.json.deviceToken });
  assert.equal(wrongDevice.status, 404);
  await new Promise((resolve) => setTimeout(resolve, 80));
  assert.equal((await s.api('POST', `/api/device/screen/${sessionId}/accept`, { deviceToken: claim.deviceToken })).status, 410);
  const latest = await s.api('GET', `/api/devices/${claim.deviceId}/screen`, { token });
  assert.equal(latest.json.session.status, 'expired');
  s.ctx.runMaintenance();
  const notifications = await s.api('GET', '/api/notifications', { token });
  assert.ok(notifications.json.notifications.some((n) => n.type === 'screen_expired'));
});
