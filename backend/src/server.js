import http from 'node:http';
import { createApp } from './app.js';

const port = Number(process.env.PORT || 8080);
const host = process.env.HOST || '0.0.0.0';
const dbPath = process.env.DB_PATH || './data/family-monitor.sqlite';

const { app, attachWebSocket, runMaintenance, close } = createApp({ dbPath });
const server = http.createServer(app);
attachWebSocket(server);

const maintenance = setInterval(() => {
  try {
    runMaintenance();
  } catch (error) {
    console.error('[maintenance] failed:', error.message);
  }
}, Number(process.env.SWEEP_INTERVAL_MS || 15000));

server.listen(port, host, () => {
  console.log(`Family Monitor backend listening on http://${host}:${port}`);
  console.log(`Health check: http://localhost:${port}/api/health`);
});

function shutdown(signal) {
  console.log(`\n${signal} received, shutting down`);
  clearInterval(maintenance);
  close();
  server.close(() => process.exit(0));
  setTimeout(() => process.exit(0), 3000).unref();
}

process.on('SIGINT', () => shutdown('SIGINT'));
process.on('SIGTERM', () => shutdown('SIGTERM'));
