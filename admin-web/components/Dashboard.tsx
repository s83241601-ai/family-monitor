'use client';

import dynamic from 'next/dynamic';
import { useCallback, useEffect, useMemo, useState, type FormEvent } from 'react';
import {
  ApiError, wsUrlFor,
  type ApiClient, type AuditLog, type Device, type LocationPoint, type Notification,
  type ScreenSession, type User,
} from '@/services/api';
import StreamView from './StreamView';

const MapView = dynamic(() => import('./MapView'), {
  ssr: false,
  loading: () => <div className="flex h-[380px] items-center justify-center rounded-xl border border-slate-200 bg-slate-100 text-sm text-slate-500">Loading map…</div>,
});

type Tab = 'overview' | 'devices' | 'map' | 'history' | 'screen' | 'notifications' | 'account';

const NAV: { id: Tab; label: string; icon: string }[] = [
  { id: 'overview', label: 'Overview', icon: 'M3 12l9-8 9 8M5 10v10h14V10' },
  { id: 'devices', label: 'Devices', icon: 'M8 3h8a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Zm2 15h4' },
  { id: 'map', label: 'Live map', icon: 'M12 21s7-5.1 7-11a7 7 0 1 0-14 0c0 5.9 7 11 7 11Zm0-8.5a2.5 2.5 0 1 0 0-5 2.5 2.5 0 0 0 0 5Z' },
  { id: 'history', label: 'History', icon: 'M12 8v5l3 2m6-3a9 9 0 1 1-18 0 9 9 0 0 1 18 0Z' },
  { id: 'screen', label: 'Screen assist', icon: 'M3 5h18v11H3V5Zm5 15h8m-4-4v4' },
  { id: 'notifications', label: 'Alerts', icon: 'M15 17h5l-1.4-2.1A2 2 0 0 1 18 13.8V10a6 6 0 1 0-12 0v3.8c0 .4-.1.8-.4 1.1L4 17h11Zm-6 0a3 3 0 0 0 6 0' },
  { id: 'account', label: 'Account & security', icon: 'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8Zm-8 8a8 8 0 0 1 16 0' },
];

const SCREEN_STATUS: Record<string, string> = {
  pending: 'Waiting for the family phone to accept',
  accepted: 'Accepted — waiting for Android screen consent / stream',
  active: 'Screen sharing is active',
  ended: 'Session ended',
  declined: 'Declined on the family phone',
  expired: 'Request expired',
  revoked: 'Stopped because the device was revoked',
};

function deviceState(device: Device): { label: string; tone: string } {
  if (!device.sharingEnabled) return { label: 'Sharing paused', tone: 'bg-slate-200 text-slate-700' };
  if (device.stale) return { label: device.online ? 'Location stale' : 'Offline · stale', tone: 'bg-amber-100 text-amber-800' };
  if (device.online) return { label: 'Online', tone: 'bg-emerald-100 text-emerald-800' };
  return { label: 'Offline', tone: 'bg-slate-200 text-slate-700' };
}

function batteryTone(pct: number | null): string {
  if (pct == null) return 'bg-slate-200 text-slate-700';
  if (pct <= 20) return 'bg-red-100 text-red-700';
  if (pct <= 40) return 'bg-amber-100 text-amber-800';
  return 'bg-emerald-100 text-emerald-800';
}

function fmtDate(iso: string | null | undefined): string {
  if (!iso) return 'Never';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return 'Unknown';
  return d.toLocaleString();
}

function fmtAgo(iso: string | null | undefined): string {
  if (!iso) return 'never';
  const seconds = Math.max(0, Math.floor((Date.now() - new Date(iso).getTime()) / 1000));
  if (seconds < 10) return 'just now';
  if (seconds < 60) return `${seconds}s ago`;
  if (seconds < 3600) return `${Math.floor(seconds / 60)}m ago`;
  if (seconds < 86400) return `${Math.floor(seconds / 3600)}h ago`;
  return `${Math.floor(seconds / 86400)}d ago`;
}

function batteryText(device: Device): string {
  if (device.batteryPct == null) return 'Battery unknown';
  return `${Math.round(device.batteryPct)}%${device.charging ? ' · charging' : ''}`;
}

type DashboardProps = {
  api: ApiClient;
  user: User;
  setUser: (user: User) => void;
  accessToken: string | null;
  serverUrl: string;
  onLogout: () => Promise<void>;
};

export default function Dashboard({ api, user, setUser, accessToken, serverUrl, onLogout }: DashboardProps) {
  const [tab, setTab] = useState<Tab>('overview');
  const [devices, setDevices] = useState<Device[]>([]);
  const [notifications, setNotifications] = useState<Notification[]>([]);
  const [selectedId, setSelectedId] = useState<string | null>(null);
  const [loading, setLoading] = useState(true);
  const [syncError, setSyncError] = useState('');
  const unread = useMemo(() => notifications.filter((n) => !n.read).length, [notifications]);

  const refreshAll = useCallback(async () => {
    try {
      const [deviceResult, notificationResult] = await Promise.all([api.listDevices(), api.listNotifications()]);
      setDevices(deviceResult.devices);
      setNotifications(notificationResult.notifications);
      setSyncError('');
      setSelectedId((current) => {
        if (current && deviceResult.devices.some((d) => d.id === current)) return current;
        return deviceResult.devices[0]?.id ?? null;
      });
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) { await onLogout(); return; }
      setSyncError(error instanceof Error ? error.message : 'Could not refresh data.');
    } finally {
      setLoading(false);
    }
  }, [api, onLogout]);

  useEffect(() => {
    void refreshAll();
    const timer = setInterval(() => void refreshAll(), 4000);
    return () => clearInterval(timer);
  }, [refreshAll]);

  useEffect(() => {
    if (!accessToken) return;
    let disposed = false;
    let socket: WebSocket | null = null;
    let retry: ReturnType<typeof setTimeout> | null = null;
    const connect = () => {
      if (disposed) return;
      socket = new WebSocket(wsUrlFor(serverUrl, `/api/admin/ws?token=${encodeURIComponent(accessToken)}`));
      socket.onmessage = (event) => {
        try {
          const message = JSON.parse(event.data) as { type?: string; device?: Device; notification?: Notification; session?: ScreenSession };
          if (message.type === 'device_update' && message.device) {
            setDevices((current) => current.map((d) => (d.id === message.device!.id ? { ...message.device! } : d)));
          } else if (message.type === 'notification' && message.notification) {
            setNotifications((current) => [message.notification!, ...current.filter((n) => n.id !== message.notification!.id)]);
          } else if (message.type === 'screen_update' && message.session) {
            const session = message.session;
            const isOpen = ['pending', 'accepted', 'active'].includes(session.status);
            setDevices((current) => current.map((d) => (d.id === session.deviceId ? { ...d, screenSession: isOpen ? session : null } : d)));
          }
        } catch { /* ignore malformed events */ }
      };
      socket.onclose = () => { if (!disposed) retry = setTimeout(connect, 5000); };
      socket.onerror = () => socket?.close();
    };
    connect();
    return () => {
      disposed = true;
      if (retry) clearTimeout(retry);
      socket?.close();
    };
  }, [accessToken, serverUrl]);

  const selectedDevice = devices.find((d) => d.id === selectedId) ?? null;

  async function revokeDevice(device: Device) {
    if (!window.confirm(`Revoke "${device.name}"? Its pairing token stops working immediately. The phone must be paired again with a new code.`)) return;
    try {
      await api.revokeDevice(device.id);
      await refreshAll();
    } catch (error) {
      window.alert(error instanceof Error ? error.message : 'Could not revoke the device.');
    }
  }

  return (
    <div className="min-h-screen bg-slate-50 lg:flex">
      <aside className="border-b border-slate-200 bg-white lg:flex lg:w-64 lg:shrink-0 lg:flex-col lg:border-b-0 lg:border-r">
        <div className="flex items-center gap-3 px-4 py-4 lg:px-5">
          <div className="flex h-10 w-10 items-center justify-center rounded-xl bg-brand-600 text-white">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" className="h-6 w-6" aria-hidden="true"><path d="M12 21s7-5.1 7-11a7 7 0 1 0-14 0c0 5.9 7 11 7 11Z" /><circle cx="12" cy="10" r="2.5" /></svg>
          </div>
          <div>
            <div className="text-base font-bold text-slate-900">Family Monitor</div>
            <div className="text-xs text-slate-500">Admin dashboard</div>
          </div>
        </div>
        <nav className="flex gap-1 overflow-x-auto px-3 pb-3 lg:flex-1 lg:flex-col lg:overflow-visible lg:px-3 lg:py-2" aria-label="Dashboard sections">
          {NAV.map((item) => (
            <button
              key={item.id}
              type="button"
              onClick={() => setTab(item.id)}
              className={`flex shrink-0 items-center gap-2.5 rounded-lg px-3 py-2 text-sm font-medium transition-colors focus-ring ${tab === item.id ? 'bg-brand-50 text-brand-700' : 'text-slate-600 hover:bg-slate-100'}`}
            >
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" className="h-5 w-5" aria-hidden="true"><path d={item.icon} strokeLinecap="round" strokeLinejoin="round" /></svg>
              <span>{item.label}</span>
              {item.id === 'notifications' && unread > 0 && <span className="ml-auto rounded-full bg-red-500 px-1.5 py-0.5 text-[10px] font-bold text-white">{unread}</span>}
            </button>
          ))}
        </nav>
        <div className="hidden border-t border-slate-200 p-4 lg:block">
          <div className="truncate text-sm font-semibold text-slate-800">{user.name}</div>
          <div className="truncate text-xs text-slate-500">{user.email}</div>
          <button type="button" onClick={() => void onLogout()} className="mt-3 text-xs font-semibold text-slate-600 hover:text-red-700">Sign out</button>
        </div>
      </aside>

      <div className="min-w-0 flex-1">
        <header className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-200 bg-white px-4 py-3 lg:px-8">
          <div>
            <h1 className="text-lg font-bold text-slate-900">{NAV.find((item) => item.id === tab)?.label}</h1>
            <p className="text-xs text-slate-500">Only paired devices owned by this account are shown.</p>
          </div>
          <div className="flex items-center gap-3">
            {syncError && <span className="badge bg-amber-100 text-amber-800" title={syncError}>Sync issue</span>}
            <button type="button" className="btn-secondary !py-1.5 text-xs" onClick={() => void refreshAll()}>Refresh</button>
            <button type="button" className="btn-secondary !py-1.5 text-xs lg:hidden" onClick={() => void onLogout()}>Sign out</button>
          </div>
        </header>

        <main className="mx-auto max-w-7xl space-y-6 px-4 py-6 lg:px-8">
          {syncError && <div role="status" className="rounded-lg border border-amber-200 bg-amber-50 px-4 py-2 text-sm text-amber-900">Showing the last known data. {syncError}</div>}

          {tab === 'overview' && (
            <OverviewTab devices={devices} notifications={notifications} loading={loading} selectedId={selectedId} onSelect={setSelectedId} onNavigate={setTab} />
          )}

          {tab === 'devices' && (
            <DevicesTab
              api={api} devices={devices} loading={loading} selectedId={selectedId} onSelect={setSelectedId}
              onRefresh={refreshAll} onRevoke={revokeDevice}
            />
          )}

          {tab === 'map' && (
            <LiveMapTab devices={devices} selectedId={selectedId} onSelect={setSelectedId} />
          )}

          {tab === 'history' && (
            <HistoryTab api={api} devices={devices} selectedId={selectedId} onSelect={setSelectedId} />
          )}

          {tab === 'screen' && (
            <ScreenTab
              api={api} devices={devices} selectedId={selectedId} onSelect={setSelectedId}
              serverUrl={serverUrl} accessToken={accessToken} onRefresh={refreshAll}
            />
          )}

          {tab === 'notifications' && (
            <NotificationsTab api={api} notifications={notifications} onRefresh={refreshAll} />
          )}

          {tab === 'account' && (
            <AccountTab api={api} user={user} setUser={setUser} onLogout={onLogout} />
          )}
        </main>
      </div>

      <span className="hidden" aria-hidden="true">{selectedDevice?.name}</span>
    </div>
  );
}

function OverviewTab({ devices, notifications, loading, selectedId, onSelect, onNavigate }: {
  devices: Device[]; notifications: Notification[]; loading: boolean; selectedId: string | null;
  onSelect: (id: string) => void; onNavigate: (tab: Tab) => void;
}) {
  const online = devices.filter((d) => d.online && !d.stale).length;
  const stale = devices.filter((d) => d.sharingEnabled && d.stale).length;
  const sharing = devices.filter((d) => d.sharingEnabled).length;
  const activeScreen = devices.filter((d) => d.screenSession && ['accepted', 'active'].includes(d.screenSession.status)).length;
  const unread = notifications.filter((n) => !n.read).length;

  return (
    <>
      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard label="Devices" value={`${online}/${devices.length}`} hint="Online with fresh location" />
        <StatCard label="Location sharing" value={`${sharing}`} hint="Devices with sharing enabled" tone={sharing === 0 && devices.length > 0 ? 'warn' : 'normal'} />
        <StatCard label="Stale / no fresh fix" value={`${stale}`} hint="Check phone or connectivity" tone={stale > 0 ? 'warn' : 'normal'} />
        <StatCard label="Unread alerts" value={`${unread}`} hint={`${activeScreen} screen session${activeScreen === 1 ? '' : 's'} open`} tone={unread > 0 ? 'warn' : 'normal'} />
      </div>

      <div className="grid gap-6 xl:grid-cols-3">
        <section className="card p-4 xl:col-span-2">
          <div className="mb-3 flex items-center justify-between">
            <h2 className="font-semibold text-slate-900">Authorized devices map</h2>
            <button type="button" className="text-xs font-semibold text-brand-700 hover:underline" onClick={() => onNavigate('map')}>Open live map</button>
          </div>
          <MapView devices={devices} selectedId={selectedId} onSelect={onSelect} height={360} />
          {devices.length === 0 && !loading && (
            <p className="mt-3 text-center text-sm text-slate-500">No devices yet. Open Devices and create a pairing code.</p>
          )}
        </section>

        <section className="card p-4">
          <h2 className="mb-3 font-semibold text-slate-900">Family devices</h2>
          {devices.length === 0 ? (
            <p className="text-sm text-slate-500">{loading ? 'Loading…' : 'No paired devices.'}</p>
          ) : (
            <ul className="space-y-3">
              {devices.map((device) => {
                const state = deviceState(device);
                return (
                  <li key={device.id}>
                    <button type="button" onClick={() => { onSelect(device.id); onNavigate('map'); }} className="w-full rounded-xl border border-slate-200 p-3 text-left hover:bg-slate-50 focus-ring">
                      <div className="flex items-center justify-between gap-2">
                        <span className="truncate font-semibold text-slate-800">{device.name}</span>
                        <span className={`badge ${state.tone}`}>{state.label}</span>
                      </div>
                      <div className="mt-1 flex flex-wrap gap-x-3 gap-y-1 text-xs text-slate-500">
                        <span>{device.model || 'Android device'}</span>
                        <span>{batteryText(device)}</span>
                        <span>Updated {fmtAgo(device.lastLocationAt)}</span>
                      </div>
                    </button>
                  </li>
                );
              })}
            </ul>
          )}
        </section>
      </div>

      <section className="card p-4">
        <div className="mb-3 flex items-center justify-between">
          <h2 className="font-semibold text-slate-900">Recent alerts</h2>
          <button type="button" className="text-xs font-semibold text-brand-700 hover:underline" onClick={() => onNavigate('notifications')}>All alerts</button>
        </div>
        {notifications.length === 0 ? <p className="text-sm text-slate-500">No alerts yet. Disconnection, stale location and low battery alerts appear here.</p> : (
          <ul className="divide-y divide-slate-100">
            {notifications.slice(0, 5).map((n) => (
              <li key={n.id} className="flex items-start gap-3 py-2.5">
                <span className={`mt-1.5 h-2 w-2 shrink-0 rounded-full ${n.read ? 'bg-slate-300' : 'bg-red-500'}`} />
                <div className="min-w-0 flex-1">
                  <div className="text-sm font-semibold text-slate-800">{n.title}</div>
                  <div className="text-xs text-slate-500">{n.body}</div>
                </div>
                <span className="shrink-0 text-xs text-slate-400">{fmtAgo(n.createdAt)}</span>
              </li>
            ))}
          </ul>
        )}
      </section>
    </>
  );
}

function StatCard({ label, value, hint, tone = 'normal' }: { label: string; value: string; hint: string; tone?: 'normal' | 'warn' }) {
  return (
    <div className="card p-4">
      <div className="text-xs font-semibold uppercase tracking-wide text-slate-500">{label}</div>
      <div className={`mt-1 text-3xl font-bold ${tone === 'warn' ? 'text-amber-700' : 'text-slate-900'}`}>{value}</div>
      <div className="mt-1 text-xs text-slate-500">{hint}</div>
    </div>
  );
}

function DevicesTab({ api, devices, loading, selectedId, onSelect, onRefresh, onRevoke }: {
  api: ApiClient; devices: Device[]; loading: boolean; selectedId: string | null; onSelect: (id: string) => void;
  onRefresh: () => Promise<void>; onRevoke: (device: Device) => Promise<void>;
}) {
  const [code, setCode] = useState('');
  const [expiresAt, setExpiresAt] = useState('');
  const [pairError, setPairError] = useState('');
  const [busy, setBusy] = useState(false);
  const [copied, setCopied] = useState(false);

  async function createCode() {
    setBusy(true); setPairError(''); setCopied(false);
    try {
      const result = await api.createPairingCode(10);
      setCode(result.code); setExpiresAt(result.expiresAt);
    } catch (error) {
      setPairError(error instanceof Error ? error.message : 'Could not create a pairing code.');
    } finally { setBusy(false); }
  }

  async function copyCode() {
    try { await navigator.clipboard.writeText(code); setCopied(true); setTimeout(() => setCopied(false), 2000); } catch { setCopied(false); }
  }

  async function rename(device: Device) {
    const name = window.prompt('New device name', device.name);
    if (!name || !name.trim() || name.trim() === device.name) return;
    try { await api.renameDevice(device.id, name.trim()); await onRefresh(); }
    catch (error) { window.alert(error instanceof Error ? error.message : 'Could not rename the device.'); }
  }

  const expired = expiresAt ? new Date(expiresAt).getTime() <= Date.now() : true;

  return (
    <>
      <section className="card p-5">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div className="max-w-2xl">
            <h2 className="font-semibold text-slate-900">Pair a family device</h2>
            <ol className="mt-2 list-decimal space-y-1 pl-5 text-sm text-slate-600">
              <li>Install the Family Companion APK on the family member&apos;s Android phone.</li>
              <li>Open it and enter this server URL and a pairing code from the button on the right.</li>
              <li>Complete the one-time permission steps on the phone. The device appears here after pairing.</li>
            </ol>
            <p className="mt-2 text-xs text-slate-500">A code works once and expires after 10 minutes. Keep it private: anyone with the code and server URL can pair a phone to this account.</p>
          </div>
          <div className="flex flex-col items-stretch gap-2">
            <button type="button" className="btn-primary" onClick={() => void createCode()} disabled={busy}>{busy ? 'Creating…' : code ? 'New pairing code' : 'Create pairing code'}</button>
            {pairError && <p role="alert" className="max-w-xs text-xs text-red-700">{pairError}</p>}
          </div>
        </div>
        {code && (
          <div className={`mt-4 flex flex-wrap items-center gap-4 rounded-xl border p-4 ${expired ? 'border-slate-200 bg-slate-50' : 'border-brand-100 bg-brand-50'}`}>
            <div>
              <div className="text-xs font-semibold uppercase tracking-wide text-slate-500">Pairing code</div>
              <div className={`font-mono text-3xl font-bold tracking-[0.25em] ${expired ? 'text-slate-400 line-through' : 'text-brand-900'}`}>{code}</div>
            </div>
            <div className="text-xs text-slate-600">
              <div>{expired ? 'This code has expired. Create a new one.' : `Expires at ${fmtDate(expiresAt)} (${fmtAgo(expiresAt).replace(' ago', ' from now')})`}</div>
              <div className="mt-1">Server URL: <span className="font-mono break-all">{api.baseUrl}</span></div>
            </div>
            <button type="button" className="btn-secondary ml-auto text-xs" onClick={() => void copyCode()} disabled={expired}>{copied ? 'Copied' : 'Copy code'}</button>
          </div>
        )}
      </section>

      <section className="card overflow-hidden">
        <div className="flex items-center justify-between border-b border-slate-200 px-5 py-4">
          <div>
            <h2 className="font-semibold text-slate-900">Authorized devices</h2>
            <p className="text-xs text-slate-500">{devices.length} active device{devices.length === 1 ? '' : 's'} · updates refresh every few seconds</p>
          </div>
        </div>
        {devices.length === 0 ? (
          <div className="p-8 text-center text-sm text-slate-500">{loading ? 'Loading devices…' : 'No devices paired yet.'}</div>
        ) : (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[900px] text-left text-sm">
              <thead className="bg-slate-50 text-xs uppercase tracking-wide text-slate-500">
                <tr>
                  <th className="px-5 py-3">Device</th>
                  <th className="px-4 py-3">Status</th>
                  <th className="px-4 py-3">Location sharing</th>
                  <th className="px-4 py-3">Battery</th>
                  <th className="px-4 py-3">Last update</th>
                  <th className="px-4 py-3">Accuracy</th>
                  <th className="px-4 py-3">Screen assist</th>
                  <th className="px-5 py-3 text-right">Actions</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {devices.map((device) => {
                  const state = deviceState(device);
                  return (
                    <tr key={device.id} className={selectedId === device.id ? 'bg-brand-50/40' : 'hover:bg-slate-50'}>
                      <td className="px-5 py-3">
                        <button type="button" className="text-left focus-ring" onClick={() => onSelect(device.id)}>
                          <div className="font-semibold text-slate-800">{device.name}</div>
                          <div className="text-xs text-slate-500">{device.model || 'Android device'} · app {device.appVersion || 'unknown'}</div>
                        </button>
                      </td>
                      <td className="px-4 py-3"><span className={`badge ${state.tone}`}>{state.label}</span></td>
                      <td className="px-4 py-3">
                        <span className={`badge ${device.sharingEnabled ? 'bg-emerald-100 text-emerald-800' : 'bg-slate-200 text-slate-700'}`}>{device.sharingEnabled ? 'Sharing on' : 'Paused'}</span>
                        <div className="mt-1 text-xs text-slate-500">Every {device.intervalSec}s · keep {device.retentionDays}d</div>
                      </td>
                      <td className="px-4 py-3"><span className={`badge ${batteryTone(device.batteryPct)}`}>{batteryText(device)}</span></td>
                      <td className="px-4 py-3">
                        <div className="text-slate-700">{fmtAgo(device.lastUpdate)}</div>
                        <div className="text-xs text-slate-500">{fmtDate(device.lastUpdate)}</div>
                      </td>
                      <td className="px-4 py-3 text-slate-700">{device.location?.accuracyMeters != null ? `±${Math.round(device.location.accuracyMeters)} m` : '—'}</td>
                      <td className="px-4 py-3 text-xs text-slate-600">{device.screenSession ? (SCREEN_STATUS[device.screenSession.status] || device.screenSession.status) : 'Idle · available on request'}</td>
                      <td className="px-5 py-3">
                        <div className="flex justify-end gap-2">
                          <button type="button" className="btn-secondary !px-2.5 !py-1.5 text-xs" onClick={() => { onSelect(device.id); window.scrollTo({ top: 0, behavior: 'smooth' }); }}>Select</button>
                          <button type="button" className="btn-secondary !px-2.5 !py-1.5 text-xs" onClick={() => void rename(device)}>Rename</button>
                          <button type="button" className="btn-danger !px-2.5 !py-1.5 text-xs" onClick={() => void onRevoke(device)}>Revoke</button>
                        </div>
                      </td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </>
  );
}

function DevicePicker({ devices, selectedId, onSelect }: { devices: Device[]; selectedId: string | null; onSelect: (id: string) => void }) {
  if (devices.length === 0) return <p className="text-sm text-slate-500">Pair a device first.</p>;
  return (
    <div className="flex flex-wrap gap-2">
      {devices.map((device) => (
        <button key={device.id} type="button" onClick={() => onSelect(device.id)} className={`rounded-full px-3.5 py-1.5 text-sm font-semibold focus-ring ${selectedId === device.id ? 'bg-brand-600 text-white' : 'border border-slate-300 bg-white text-slate-700 hover:bg-slate-50'}`}>
          {device.name}
        </button>
      ))}
    </div>
  );
}

function LiveMapTab({ devices, selectedId, onSelect }: { devices: Device[]; selectedId: string | null; onSelect: (id: string) => void }) {
  const selected = devices.find((d) => d.id === selectedId) ?? null;
  return (
    <>
      <section className="card p-4">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
          <h2 className="font-semibold text-slate-900">Live location map</h2>
          <DevicePicker devices={devices} selectedId={selectedId} onSelect={onSelect} />
        </div>
        <MapView devices={devices} selectedId={selectedId} onSelect={onSelect} height={520} />
        {devices.length === 0 && <p className="mt-3 text-center text-sm text-slate-500">No paired devices yet.</p>}
        <p className="mt-2 text-xs text-slate-500">Map data © OpenStreetMap contributors. The map shows the most recent shared location from each device. Amber markers have stale location data.</p>
      </section>

      {selected && (
        <section className="card p-5">
          <div className="flex flex-wrap items-start justify-between gap-3">
            <div>
              <h3 className="text-lg font-bold text-slate-900">{selected.name}</h3>
              <p className="text-sm text-slate-500">{selected.model || 'Android device'} · paired {fmtDate(selected.createdAt)}</p>
            </div>
            <span className={`badge ${deviceState(selected).tone}`}>{deviceState(selected).label}</span>
          </div>
          <dl className="mt-4 grid gap-4 text-sm sm:grid-cols-2 lg:grid-cols-4">
            <div><dt className="label">Coordinates</dt><dd className="font-mono text-slate-800">{selected.location ? `${selected.location.lat.toFixed(6)}, ${selected.location.lon.toFixed(6)}` : 'No location yet'}</dd></div>
            <div><dt className="label">Accuracy</dt><dd className="text-slate-800">{selected.location?.accuracyMeters != null ? `±${Math.round(selected.location.accuracyMeters)} m` : 'Unknown'}</dd></div>
            <div><dt className="label">Last location update</dt><dd className="text-slate-800">{fmtDate(selected.lastLocationAt)} <span className="text-slate-500">({fmtAgo(selected.lastLocationAt)})</span></dd></div>
            <div><dt className="label">Battery</dt><dd className="text-slate-800">{batteryText(selected)}</dd></div>
            <div><dt className="label">Sharing</dt><dd className="text-slate-800">{selected.sharingEnabled ? `On · every ${selected.intervalSec}s` : 'Paused on the phone'}</dd></div>
            <div><dt className="label">Location freshness</dt><dd className={selected.lastLocationAt && (Date.now() - new Date(selected.lastLocationAt).getTime()) > selected.staleAfterSec * 1000 ? 'font-semibold text-amber-700' : 'text-slate-800'}>{selected.stale ? `Stale after ${selected.staleAfterSec}s` : 'Fresh'}</dd></div>
            <div><dt className="label">History retention</dt><dd className="text-slate-800">{selected.retentionDays} days on the phone / server</dd></div>
            <div><dt className="label">Last contact</dt><dd className="text-slate-800">{fmtAgo(selected.lastSeen)}</dd></div>
          </dl>
        </section>
      )}
    </>
  );
}

function HistoryTab({ api, devices, selectedId, onSelect }: { api: ApiClient; devices: Device[]; selectedId: string | null; onSelect: (id: string) => void }) {
  const [hours, setHours] = useState(24);
  const [points, setPoints] = useState<LocationPoint[]>([]);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const selected = devices.find((d) => d.id === selectedId) ?? null;

  useEffect(() => {
    if (!selectedId) { setPoints([]); return; }
    let cancelled = false;
    setLoading(true); setError('');
    api.history(selectedId, hours).then((result) => { if (!cancelled) setPoints(result.points); })
      .catch((err) => { if (!cancelled) { setError(err instanceof Error ? err.message : 'Could not load history.'); setPoints([]); } })
      .finally(() => { if (!cancelled) setLoading(false); });
    return () => { cancelled = true; };
  }, [api, selectedId, hours]);

  return (
    <>
      <section className="card p-4">
        <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
          <h2 className="font-semibold text-slate-900">Location history</h2>
          <div className="flex flex-wrap items-center gap-2">
            <DevicePicker devices={devices} selectedId={selectedId} onSelect={onSelect} />
            <select className="input !w-auto" value={hours} onChange={(e) => setHours(Number(e.target.value))} aria-label="History time range">
              <option value={6}>Last 6 hours</option>
              <option value={24}>Last 24 hours</option>
              <option value={72}>Last 3 days</option>
              <option value={168}>Last 7 days</option>
              <option value={720}>Last 30 days</option>
            </select>
          </div>
        </div>
        {error && <p role="alert" className="mb-3 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700">{error}</p>}
        {selectedId ? (
          <MapView devices={devices} selectedId={selectedId} history={points} height={420} onSelect={onSelect} />
        ) : (
          <p className="text-sm text-slate-500">Pair a device to see its history.</p>
        )}
        <div className="mt-3 flex flex-wrap justify-between gap-2 text-xs text-slate-500">
          <span>{loading ? 'Loading history…' : `${points.length} point${points.length === 1 ? '' : 's'} in this range`}</span>
          <span>{selected ? `Retention: ${selected.retentionDays} days. Older points are removed automatically.` : ''}</span>
        </div>
      </section>

      <section className="card overflow-hidden">
        <div className="border-b border-slate-200 px-5 py-4"><h3 className="font-semibold text-slate-900">History points</h3></div>
        {points.length === 0 ? (
          <p className="p-6 text-sm text-slate-500">{loading ? 'Loading…' : 'No stored points in this range.'}</p>
        ) : (
          <div className="max-h-[420px] overflow-auto">
            <table className="w-full min-w-[620px] text-left text-sm">
              <thead className="sticky top-0 bg-slate-50 text-xs uppercase tracking-wide text-slate-500">
                <tr><th className="px-5 py-2.5">Time</th><th className="px-4 py-2.5">Coordinates</th><th className="px-4 py-2.5">Accuracy</th><th className="px-4 py-2.5">Battery</th></tr>
              </thead>
              <tbody className="divide-y divide-slate-100">
                {[...points].reverse().map((p, index) => (
                  <tr key={`${p.ts}-${index}`}>
                    <td className="px-5 py-2.5 text-slate-700">{fmtDate(p.ts)}</td>
                    <td className="px-4 py-2.5 font-mono text-xs text-slate-700">{p.lat.toFixed(6)}, {p.lon.toFixed(6)}</td>
                    <td className="px-4 py-2.5 text-slate-600">{p.accuracyMeters != null ? `±${Math.round(p.accuracyMeters)} m` : '—'}</td>
                    <td className="px-4 py-2.5 text-slate-600">{p.batteryPct != null ? `${Math.round(p.batteryPct)}%${p.charging ? ' · charging' : ''}` : '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
      </section>
    </>
  );
}

function ScreenTab({ api, devices, selectedId, onSelect, serverUrl, accessToken, onRefresh }: {
  api: ApiClient; devices: Device[]; selectedId: string | null; onSelect: (id: string) => void;
  serverUrl: string; accessToken: string | null; onRefresh: () => Promise<void>;
}) {
  const [session, setSession] = useState<ScreenSession | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const selected = devices.find((d) => d.id === selectedId) ?? null;

  useEffect(() => {
    setSession(null); setError('');
    if (!selectedId) return;
    let cancelled = false;
    const load = async () => {
      try {
        const result = await api.getScreen(selectedId);
        if (!cancelled) setSession(result.session);
      } catch (err) {
        if (!cancelled && err instanceof ApiError && err.status !== 404) setError(err.message);
      }
    };
    void load();
    const timer = setInterval(() => void load(), 2000);
    return () => { cancelled = true; clearInterval(timer); };
  }, [api, selectedId]);

  async function requestScreen() {
    if (!selectedId) return;
    setBusy(true); setError('');
    try {
      const result = await api.requestScreen(selectedId);
      setSession(result.session);
      await onRefresh();
    } catch (err) { setError(err instanceof Error ? err.message : 'Could not request screen assistance.'); }
    finally { setBusy(false); }
  }

  async function endScreen() {
    if (!selectedId) return;
    setBusy(true); setError('');
    try {
      const result = await api.endScreen(selectedId);
      setSession(result.session);
      await onRefresh();
    } catch (err) { setError(err instanceof Error ? err.message : 'Could not end the session.'); }
    finally { setBusy(false); }
  }

  const status = session?.status || '';
  const isOpen = ['pending', 'accepted', 'active'].includes(status);
  const canStream = (status === 'accepted' || status === 'active') && session;

  return (
    <>
      <section className="card p-5">
        <div className="flex flex-wrap items-start justify-between gap-4">
          <div className="max-w-3xl">
            <h2 className="font-semibold text-slate-900">Screen assistance</h2>
            <p className="mt-1 text-sm text-slate-600">Request screen viewing for an authorized device. The family member must accept the request in Family Companion and then approve Android&apos;s screen-capture dialog. Nothing is captured before that approval.</p>
            <p className="mt-2 text-xs text-slate-500">Android shows a screen-capture indicator for every active session. Consent cannot be made permanent and may be revoked by Android at any time. When it is revoked, request assistance again.</p>
          </div>
          <div className="min-w-[240px]">
            <label className="label" htmlFor="screen-device">Family device</label>
            {devices.length === 0 ? <p className="text-sm text-slate-500">Pair a device first.</p> : (
              <select id="screen-device" className="input" value={selectedId ?? ''} onChange={(e) => onSelect(e.target.value)}>
                {devices.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}
              </select>
            )}
          </div>
        </div>
        {error && <p role="alert" className="mt-3 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700">{error}</p>}
      </section>

      {selected && (
        <section className="card p-5">
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div>
              <div className="flex flex-wrap items-center gap-2">
                <h3 className="font-semibold text-slate-900">{selected.name}</h3>
                <span className={`badge ${status === 'active' ? 'bg-emerald-100 text-emerald-800' : status === 'pending' ? 'bg-amber-100 text-amber-800' : status === 'accepted' ? 'bg-blue-100 text-blue-800' : 'bg-slate-200 text-slate-700'}`}>
                  {status ? (SCREEN_STATUS[status] || status) : 'No active session'}
                </span>
              </div>
              <p className="mt-1 text-xs text-slate-500">{session ? `Session ${session.id} · requested ${fmtDate(session.requestedAt)}${session.endedAt ? ` · ended ${fmtDate(session.endedAt)}` : ''}` : 'Screen access is never available until the family phone authorizes it.'}</p>
              {session?.reason && ['accepted', 'active'].includes(session.status) && <p className="mt-1 text-xs text-amber-700">Waiting for the phone to reconnect to the media relay. Android consent stays valid only for the current capture session.</p>}
            </div>
            <div className="flex gap-2">
              {!isOpen && <button type="button" className="btn-primary" onClick={() => void requestScreen()} disabled={busy || !selected.sharingEnabled}>{busy ? 'Requesting…' : 'Request screen assistance'}</button>}
              {isOpen && <button type="button" className="btn-danger" onClick={() => void endScreen()} disabled={busy}>{busy ? 'Ending…' : 'End session'}</button>}
            </div>
          </div>

          {status === 'pending' && (
            <div className="mt-4 rounded-xl border border-amber-200 bg-amber-50 p-4 text-sm text-amber-900">
              The request is waiting on {selected.name}. Ask the family member to open Family Companion, tap <strong>Accept</strong>, and approve Android&apos;s screen-capture dialog. This request expires in at most 5 minutes.
            </div>
          )}
          {!selected.sharingEnabled && !isOpen && <p className="mt-3 text-xs text-slate-500">Location sharing is paused on this phone. A screen request can still be sent if the companion app is open and reachable.</p>}

          {canStream && session && (
            <div className="mt-5">
              <StreamView serverUrl={serverUrl} accessToken={accessToken} session={session} onEvent={onRefresh} />
            </div>
          )}
        </section>
      )}
    </>
  );
}

function NotificationsTab({ api, notifications, onRefresh }: { api: ApiClient; notifications: Notification[]; onRefresh: () => Promise<void> }) {
  const [error, setError] = useState('');
  const unread = notifications.filter((n) => !n.read).length;

  async function markRead(id: string) {
    try { await api.readNotification(id); await onRefresh(); }
    catch (err) { setError(err instanceof Error ? err.message : 'Could not update the alert.'); }
  }
  async function markAll() {
    try { await api.readAllNotifications(); await onRefresh(); }
    catch (err) { setError(err instanceof Error ? err.message : 'Could not update alerts.'); }
  }

  return (
    <section className="card overflow-hidden">
      <div className="flex flex-wrap items-center justify-between gap-3 border-b border-slate-200 px-5 py-4">
        <div>
          <h2 className="font-semibold text-slate-900">Notification center</h2>
          <p className="text-xs text-slate-500">{unread} unread · duplicate alerts are suppressed on the server</p>
        </div>
        <button type="button" className="btn-secondary text-xs" onClick={() => void markAll()} disabled={unread === 0}>Mark all read</button>
      </div>
      {error && <p role="alert" className="m-4 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700">{error}</p>}
      {notifications.length === 0 ? <p className="p-8 text-center text-sm text-slate-500">No alerts yet.</p> : (
        <ul className="divide-y divide-slate-100">
          {notifications.map((n) => (
            <li key={n.id} className={`flex flex-wrap items-start gap-3 px-5 py-4 ${n.read ? '' : 'bg-brand-50/30'}`}>
              <span className={`mt-1.5 h-2.5 w-2.5 shrink-0 rounded-full ${n.read ? 'bg-slate-300' : 'bg-red-500'}`} />
              <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2">
                  <span className="font-semibold text-slate-800">{n.title}</span>
                  {n.deviceName && <span className="badge bg-slate-100 text-slate-600">{n.deviceName}</span>}
                  <span className="badge bg-slate-100 text-slate-500">{n.type.replace(/_/g, ' ')}</span>
                </div>
                <p className="mt-1 text-sm text-slate-600">{n.body}</p>
                <p className="mt-1 text-xs text-slate-400">{fmtDate(n.createdAt)} · {fmtAgo(n.createdAt)}</p>
              </div>
              {!n.read && <button type="button" className="btn-secondary !px-2.5 !py-1.5 text-xs" onClick={() => void markRead(n.id)}>Mark read</button>}
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

function AccountTab({ api, user, setUser, onLogout }: { api: ApiClient; user: User; setUser: (user: User) => void; onLogout: () => Promise<void> }) {
  const [name, setName] = useState(user.name);
  const [accountMessage, setAccountMessage] = useState('');
  const [accountError, setAccountError] = useState('');
  const [currentPassword, setCurrentPassword] = useState('');
  const [newPassword, setNewPassword] = useState('');
  const [passwordMessage, setPasswordMessage] = useState('');
  const [passwordError, setPasswordError] = useState('');
  const [audit, setAudit] = useState<AuditLog[]>([]);
  const [auditError, setAuditError] = useState('');
  const [busy, setBusy] = useState(false);

  const loadAudit = useCallback(async () => {
    try { const result = await api.listAudit(); setAudit(result.logs); setAuditError(''); }
    catch (err) { setAuditError(err instanceof Error ? err.message : 'Could not load audit log.'); }
  }, [api]);

  useEffect(() => { void loadAudit(); }, [loadAudit, user]);

  async function saveName(event: FormEvent) {
    event.preventDefault(); setBusy(true); setAccountError(''); setAccountMessage('');
    try { const result = await api.updateAccount(name.trim()); setUser(result.user); setName(result.user.name); setAccountMessage('Account name saved.'); }
    catch (err) { setAccountError(err instanceof Error ? err.message : 'Could not save the account.'); }
    finally { setBusy(false); }
  }

  async function changePassword(event: FormEvent) {
    event.preventDefault(); setBusy(true); setPasswordError(''); setPasswordMessage('');
    try {
      const result = await api.changePassword(currentPassword, newPassword);
      setPasswordMessage(result.message); setCurrentPassword(''); setNewPassword('');
      await loadAudit();
    } catch (err) { setPasswordError(err instanceof Error ? err.message : 'Could not change the password.'); }
    finally { setBusy(false); }
  }

  return (
    <>
      <div className="grid gap-6 lg:grid-cols-2">
        <section className="card p-5">
          <h2 className="font-semibold text-slate-900">Account settings</h2>
          <p className="mt-1 text-xs text-slate-500">Signed in as {user.email} · role {user.role}</p>
          <form onSubmit={saveName} className="mt-4 space-y-3">
            <div><label className="label" htmlFor="account-name">Display name</label><input id="account-name" className="input" value={name} onChange={(e) => setName(e.target.value)} maxLength={80} required /></div>
            {accountError && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700">{accountError}</p>}
            {accountMessage && <p role="status" className="rounded-lg bg-emerald-50 px-3 py-2 text-sm text-emerald-800">{accountMessage}</p>}
            <button type="submit" className="btn-primary" disabled={busy || !name.trim()}>Save name</button>
          </form>
        </section>

        <section className="card p-5">
          <h2 className="font-semibold text-slate-900">Change password</h2>
          <p className="mt-1 text-xs text-slate-500">Changing the password revokes all refresh tokens. Existing short-lived access tokens expire within 15 minutes.</p>
          <form onSubmit={changePassword} className="mt-4 space-y-3">
            <div><label className="label" htmlFor="current-password">Current password</label><input id="current-password" type="password" className="input" value={currentPassword} onChange={(e) => setCurrentPassword(e.target.value)} autoComplete="current-password" required /></div>
            <div><label className="label" htmlFor="new-password">New password</label><input id="new-password" type="password" className="input" value={newPassword} onChange={(e) => setNewPassword(e.target.value)} autoComplete="new-password" minLength={8} required placeholder="At least 8 characters" /></div>
            {passwordError && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700">{passwordError}</p>}
            {passwordMessage && <p role="status" className="rounded-lg bg-emerald-50 px-3 py-2 text-sm text-emerald-800">{passwordMessage}</p>}
            <div className="flex flex-wrap gap-2">
              <button type="submit" className="btn-primary" disabled={busy}>Change password</button>
              <button type="button" className="btn-secondary" onClick={() => void onLogout()}>Sign out</button>
            </div>
          </form>
          <p className="mt-4 rounded-lg bg-slate-50 px-3 py-2 text-xs text-slate-600">Password recovery by email is not configured. If you lose the password, stop the server and follow the recovery steps in docs/setup.md.</p>
        </section>
      </div>

      <section className="card p-5">
        <div className="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h2 className="font-semibold text-slate-900">Security &amp; access management</h2>
            <p className="mt-1 text-sm text-slate-600">Only devices paired with a one-time code from this account are visible. Revoking a device invalidates its token immediately and stops any open screen session.</p>
          </div>
          <button type="button" className="btn-secondary text-xs" onClick={() => void loadAudit()}>Refresh audit log</button>
        </div>
        <div className="mt-4 overflow-x-auto">
          {auditError && <p role="alert" className="mb-3 rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700">{auditError}</p>}
          {audit.length === 0 ? <p className="text-sm text-slate-500">No audit events yet.</p> : (
            <table className="w-full min-w-[640px] text-left text-sm">
              <thead className="bg-slate-50 text-xs uppercase tracking-wide text-slate-500"><tr><th className="px-3 py-2.5">When</th><th className="px-3 py-2.5">Actor</th><th className="px-3 py-2.5">Action</th><th className="px-3 py-2.5">Target</th><th className="px-3 py-2.5">Detail</th></tr></thead>
              <tbody className="divide-y divide-slate-100">
                {audit.slice(0, 50).map((row) => (
                  <tr key={row.id}>
                    <td className="whitespace-nowrap px-3 py-2 text-xs text-slate-500">{fmtDate(row.createdAt)}</td>
                    <td className="px-3 py-2 text-xs text-slate-600">{row.actorType}{row.actorId ? ` · ${row.actorId}` : ''}</td>
                    <td className="px-3 py-2 font-mono text-xs text-slate-800">{row.action}</td>
                    <td className="max-w-[180px] truncate px-3 py-2 text-xs text-slate-600">{row.target || '—'}</td>
                    <td className="max-w-[260px] truncate px-3 py-2 text-xs text-slate-500" title={row.detail ? JSON.stringify(row.detail) : ''}>{row.detail ? JSON.stringify(row.detail) : '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
      </section>
    </>
  );
}
