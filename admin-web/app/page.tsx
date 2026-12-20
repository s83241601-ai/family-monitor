'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import Dashboard from '@/components/Dashboard';
import Login from '@/components/Login';
import { ApiClient, defaultServerUrl, type User } from '@/services/api';

const ACCESS_KEY = 'fm.accessToken';
const REFRESH_KEY = 'fm.refreshToken';
const SERVER_KEY = 'fm.serverUrl';

export default function HomePage() {
  const [api, setApi] = useState<ApiClient | null>(null);
  const [serverUrl, setServerUrl] = useState('');
  const [tokens, setTokens] = useState<{ access: string | null; refresh: string | null } | null>(null);
  const [user, setUser] = useState<User | null>(null);
  const [checking, setChecking] = useState(true);
  const apiRef = useRef<ApiClient | null>(null);

  useEffect(() => {
    const storedServer = window.localStorage.getItem(SERVER_KEY);
    const url = (storedServer || defaultServerUrl()).replace(/\/+$/, '');
    const access = window.localStorage.getItem(ACCESS_KEY);
    const refresh = window.localStorage.getItem(REFRESH_KEY);
    let client = apiRef.current;
    if (!client) {
      client = new ApiClient(url, (nextAccess, nextRefresh) => {
        if (nextAccess) window.localStorage.setItem(ACCESS_KEY, nextAccess);
        else window.localStorage.removeItem(ACCESS_KEY);
        if (nextRefresh) window.localStorage.setItem(REFRESH_KEY, nextRefresh);
        else window.localStorage.removeItem(REFRESH_KEY);
        setTokens({ access: nextAccess, refresh: nextRefresh });
      });
      apiRef.current = client;
      setApi(client);
    }
    client.setBaseUrl(url);
    client.accessToken = access;
    client.refreshToken = refresh;
    setServerUrl(url);
    setTokens({ access, refresh });

    if (!access) { setChecking(false); return; }
    let cancelled = false;
    (async () => {
      try {
        const result = await client.me();
        if (!cancelled) setUser(result.user);
      } catch {
        client.accessToken = null;
        client.refreshToken = null;
        window.localStorage.removeItem(ACCESS_KEY);
        window.localStorage.removeItem(REFRESH_KEY);
        if (!cancelled) setTokens({ access: null, refresh: null });
      } finally {
        if (!cancelled) setChecking(false);
      }
    })();
    return () => { cancelled = true; };
  }, []);

  const updateServerUrl = useCallback((value: string) => {
    setServerUrl(value);
    window.localStorage.setItem(SERVER_KEY, value.trim().replace(/\/+$/, ''));
    if (apiRef.current) apiRef.current.setBaseUrl(value.trim());
  }, []);

  const login = useCallback(async (email: string, password: string) => {
    if (!apiRef.current) throw new Error('The app is still starting. Try again.');
    apiRef.current.setBaseUrl(serverUrl);
    const nextUser = await apiRef.current.login(email, password);
    setUser(nextUser);
  }, [serverUrl]);

  const setup = useCallback(async (name: string, email: string, password: string) => {
    if (!apiRef.current) throw new Error('The app is still starting. Try again.');
    apiRef.current.setBaseUrl(serverUrl);
    const nextUser = await apiRef.current.setup(name, email, password);
    setUser(nextUser);
  }, [serverUrl]);

  const logout = useCallback(async () => {
    if (apiRef.current) await apiRef.current.logout();
    setUser(null);
  }, []);

  if (!api || tokens === null) {
    return <main className="flex min-h-screen items-center justify-center text-sm text-slate-500">Starting Family Monitor…</main>;
  }

  if (checking) {
    return <main className="flex min-h-screen items-center justify-center text-sm text-slate-500">Restoring your session…</main>;
  }

  if (!tokens.access || !user) {
    return <Login serverUrl={serverUrl} onServerUrlChange={updateServerUrl} onLogin={login} onSetup={setup} />;
  }

  return (
    <Dashboard
      api={api} user={user} setUser={setUser} accessToken={tokens.access}
      serverUrl={serverUrl} onLogout={logout}
    />
  );
}
