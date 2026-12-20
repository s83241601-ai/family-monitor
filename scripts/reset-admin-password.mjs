#!/usr/bin/env node
// Reset a forgotten administrator password on a local Family Monitor SQLite database.
// Usage: DB_PATH=./backend/data/family-monitor.sqlite node scripts/reset-admin-password.mjs <email> <new-password>
import fs from 'node:fs';
import path from 'node:path';
import { DatabaseSync } from 'node:sqlite';
import { hashPassword, normalizeEmail } from '../backend/src/util.js';

const [emailArg, password] = process.argv.slice(2);
if (!emailArg || !password) {
  console.error('Usage: node scripts/reset-admin-password.mjs <email> <new-password>');
  process.exit(2);
}
if (password.length < 8) {
  console.error('Password must be at least 8 characters.');
  process.exit(2);
}
const dbPath = process.env.DB_PATH || path.resolve('backend/data/family-monitor.sqlite');
if (!fs.existsSync(dbPath)) {
  console.error(`Database not found: ${dbPath}. Set DB_PATH to the backend database file.`);
  process.exit(1);
}
const db = new DatabaseSync(dbPath);
db.exec('PRAGMA foreign_keys = ON; PRAGMA busy_timeout = 5000;');
const email = normalizeEmail(emailArg);
const user = db.prepare('SELECT id, email FROM users WHERE email = ?').get(email);
if (!user) {
  console.error(`No administrator account found with email: ${email}`);
  process.exit(1);
}
const nowMs = Date.now();
db.prepare('UPDATE users SET password_hash = ? WHERE id = ?').run(hashPassword(password), user.id);
db.prepare('DELETE FROM refresh_tokens WHERE user_id = ?').run(user.id);
db.prepare(
  "INSERT INTO audit_logs (actor_type, actor_id, action, target, detail, ip, created_at) VALUES ('cli', ?, 'password_reset_cli', ?, ?, 'local', ?)"
).run(user.id, user.id, 'Password reset with local recovery script', nowMs);
db.close();
console.log(`Password updated for ${email}. Existing refresh tokens were revoked.`);
console.log('Restart the backend if it is running, then sign in with the new password.');
