export type User = { id: string; email: string; name: string; role: string; createdAt: string };

export type DeviceLocation = { lat: number; lon: number; accuracyMeters: number | null; ts: string | null };

export type ScreenSession = {
  id: string;
  deviceId: string;
  status: 'pending' | 'accepted' | 'active' | 'ended' | 'declined' | 'expired' | 'revoked' | string;
  requestedAt: string | null;
  acceptedAt: string | null;
  startedAt: string | null;
  endedAt: string | null;
  endedBy: string | null;
  reason: string | null;
  expiresAt: string | null;
};

export type Device = {
  id: string;
  name: string;
  model: string | null;
  platform: string;
  appVersion: string | null;
  online: boolean;
  stale: boolean;
  sharingEnabled: boolean;
  batteryPct: number | null;
  charging: boolean | null;
  lastSeen: string | null;
  lastLocationAt: string | null;
  lastUpdate: string | null;
  location: DeviceLocation | null;
  intervalSec: number;
  retentionDays: number;
  staleAfterSec: number;
  createdAt: string;
  screenSession: ScreenSession | null;
};

export type LocationPoint = {
  lat: number;
  lon: number;
  accuracyMeters: number | null;
  altitudeMeters: number | null;
  speedMps: number | null;
  headingDeg: number | null;
  batteryPct: number | null;
  charging: boolean | null;
  ts: string;
  source: string | null;
};

export type Notification = {
  id: string;
  deviceId: string | null;
  deviceName: string | null;
  type: string;
  title: string;
  body: string;
  createdAt: string | null;
  readAt: string | null;
  read: boolean;
};

export type AuditLog = {
  id: number;
  actorType: string;
  actorId: string | null;
  action: string;
  target: string | null;
  detail: unknown;
  createdAt: string | null;
};

type TokenPair = { accessToken: string; refreshToken: string; tokenType?: string; expiresIn?: number; user?: User };

export class ApiError extends Error {
  status: number;
  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

export function defaultServerUrl(): string {
  if (process.env.NEXT_PUBLIC_API_URL) return process.env.NEXT_PUBLIC_API_URL.replace(/\/+$/, '');
  if (typeof window !== 'undefined') return window.location.origin;
  return 'http://localhost:8080';
}

export function wsUrlFor(serverUrl: string, path: string): string {
  const base = serverUrl.replace(/\/+$/, '');
  return base.replace(/^http/i, 'ws') + path;
}

export class ApiClient {
  baseUrl: string;
  accessToken: string | null = null;
  refreshToken: string | null = null;
  private refreshing: Promise<boolean> | null = null;

  constructor(baseUrl: string, private readonly onTokens: (access: string | null, refresh: string | null) => void) {
    this.baseUrl = baseUrl.replace(/\/+$/, '');
  }

  setBaseUrl(baseUrl: string) {
    this.baseUrl = baseUrl.replace(/\/+$/, '');
  }

  setTokens(access: string | null, refresh: string | null) {
    this.accessToken = access;
    this.refreshToken = refresh;
    this.onTokens(access, refresh);
  }

  private async raw<T>(path: string, init: RequestInit = {}): Promise<T> {
    let response: Response;
    try {
      response = await fetch(`${this.baseUrl}${path}`, init);
    } catch {
      throw new ApiError(0, 'Cannot reach the server. Check the server address and your connection.');
    }
    const text = await response.text();
    let data: unknown = null;
    if (text) {
      try { data = JSON.parse(text); } catch { data = null; }
    }
    if (!response.ok) {
      const message = (data as { error?: string } | null)?.error || `Request failed (${response.status}).`;
      throw new ApiError(response.status, message);
    }
    return data as T;
  }

  private async publicRequest<T>(path: string, method = 'GET', body?: unknown): Promise<T> {
    return this.raw<T>(path, {
      method,
      headers: body === undefined ? undefined : { 'Content-Type': 'application/json' },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
  }

  async setup(name: string, email: string, password: string) {
    const pair = await this.publicRequest<TokenPair>('/api/auth/setup', 'POST', { name, email, password });
    this.setTokens(pair.accessToken, pair.refreshToken);
    return pair.user as User;
  }

  async login(email: string, password: string) {
    const pair = await this.publicRequest<TokenPair>('/api/auth/login', 'POST', { email, password });
    this.setTokens(pair.accessToken, pair.refreshToken);
    return pair.user as User;
  }

  async logout() {
    const refreshToken = this.refreshToken;
    this.setTokens(null, null);
    if (refreshToken) {
      try { await this.publicRequest('/api/auth/logout', 'POST', { refreshToken }); } catch { /* local logout is enough */ }
    }
  }

  async refresh(): Promise<boolean> {
    if (!this.refreshToken) return false;
    if (this.refreshing) return this.refreshing;
    this.refreshing = (async () => {
      try {
        const pair = await this.publicRequest<TokenPair>('/api/auth/refresh', 'POST', { refreshToken: this.refreshToken });
        this.accessToken = pair.accessToken;
        this.refreshToken = pair.refreshToken;
        this.onTokens(pair.accessToken, pair.refreshToken);
        return true;
      } catch {
        this.accessToken = null;
        this.refreshToken = null;
        this.onTokens(null, null);
        return false;
      } finally {
        this.refreshing = null;
      }
    })();
    return this.refreshing;
  }

  async request<T>(path: string, init: { method?: string; body?: unknown; retry?: boolean } = {}): Promise<T> {
    if (!this.accessToken) throw new ApiError(401, 'Not signed in.');
    const headers: Record<string, string> = { Authorization: `Bearer ${this.accessToken}` };
    if (init.body !== undefined) headers['Content-Type'] = 'application/json';
    try {
      return await this.raw<T>(path, {
        method: init.method || 'GET', headers,
        body: init.body === undefined ? undefined : JSON.stringify(init.body),
      });
    } catch (error) {
      if (error instanceof ApiError && error.status === 401 && init.retry !== false) {
        if (await this.refresh()) return this.request<T>(path, { ...init, retry: false });
      }
      throw error;
    }
  }

  me() { return this.request<{ user: User }>('/api/auth/me'); }
  updateAccount(name: string) { return this.request<{ user: User }>('/api/auth/account', { method: 'PATCH', body: { name } }); }
  changePassword(currentPassword: string, newPassword: string) {
    return this.request<{ ok: boolean; message: string }>('/api/auth/change-password', { method: 'POST', body: { currentPassword, newPassword } });
  }
  listDevices() { return this.request<{ devices: Device[]; serverTime: string }>('/api/devices'); }
  getDevice(id: string) { return this.request<{ device: Device; serverTime: string }>(`/api/devices/${encodeURIComponent(id)}`); }
  renameDevice(id: string, name: string) { return this.request<{ device: Device }>(`/api/devices/${encodeURIComponent(id)}`, { method: 'PATCH', body: { name } }); }
  revokeDevice(id: string) { return this.request<void>(`/api/devices/${encodeURIComponent(id)}`, { method: 'DELETE' }); }
  createPairingCode(expiresInMinutes = 10) {
    return this.request<{ code: string; expiresAt: string; expiresInMinutes: number }>('/api/pairing-codes', { method: 'POST', body: { expiresInMinutes } });
  }
  history(id: string, hours: number) {
    return this.request<{ deviceId: string; hours: number; points: LocationPoint[] }>(`/api/devices/${encodeURIComponent(id)}/locations?hours=${hours}&limit=1000`);
  }
  getScreen(id: string) { return this.request<{ session: ScreenSession | null }>(`/api/devices/${encodeURIComponent(id)}/screen`); }
  requestScreen(id: string) { return this.request<{ session: ScreenSession; reused?: boolean }>(`/api/devices/${encodeURIComponent(id)}/screen/request`, { method: 'POST', body: {} }); }
  endScreen(id: string) { return this.request<{ session: ScreenSession }>(`/api/devices/${encodeURIComponent(id)}/screen/end`, { method: 'POST', body: {} }); }
  listNotifications() { return this.request<{ notifications: Notification[]; unread: number }>('/api/notifications'); }
  readNotification(id: string) { return this.request<{ ok: boolean }>(`/api/notifications/${encodeURIComponent(id)}/read`, { method: 'POST', body: {} }); }
  readAllNotifications() { return this.request<{ updated: number }>('/api/notifications/read-all', { method: 'POST', body: {} }); }
  listAudit() { return this.request<{ logs: AuditLog[] }>('/api/audit?limit=100'); }
}
