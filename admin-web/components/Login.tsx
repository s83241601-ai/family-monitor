'use client';

import { useState } from 'react';

type Props = {
  serverUrl: string;
  onServerUrlChange: (url: string) => void;
  onLogin: (email: string, password: string) => Promise<void>;
  onSetup: (name: string, email: string, password: string) => Promise<void>;
};

export default function Login({ serverUrl, onServerUrlChange, onLogin, onSetup }: Props) {
  const [mode, setMode] = useState<'login' | 'setup'>('login');
  const [name, setName] = useState('');
  const [email, setEmail] = useState('');
  const [password, setPassword] = useState('');
  const [showAdvanced, setShowAdvanced] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  async function submit(event: React.FormEvent) {
    event.preventDefault();
    setError('');
    setBusy(true);
    try {
      if (mode === 'setup') await onSetup(name.trim(), email.trim(), password);
      else await onLogin(email.trim(), password);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Something went wrong.');
    } finally {
      setBusy(false);
    }
  }

  return (
    <main className="flex min-h-screen items-center justify-center bg-gradient-to-br from-brand-50 via-slate-50 to-slate-100 px-4 py-10">
      <div className="w-full max-w-md">
        <div className="mb-6 text-center">
          <div className="mx-auto mb-3 flex h-14 w-14 items-center justify-center rounded-2xl bg-brand-600 text-white shadow-sm">
            <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" className="h-8 w-8" aria-hidden="true">
              <path d="M12 21s7-5.1 7-11a7 7 0 1 0-14 0c0 5.9 7 11 7 11Z" />
              <circle cx="12" cy="10" r="2.5" />
            </svg>
          </div>
          <h1 className="text-2xl font-bold text-slate-900">Family Monitor</h1>
          <p className="mt-1 text-sm text-slate-600">Administrator dashboard for authorized family devices.</p>
        </div>

        <div className="card p-6">
          <div className="mb-5 grid grid-cols-2 rounded-lg bg-slate-100 p-1 text-sm font-semibold">
            <button type="button" onClick={() => { setMode('login'); setError(''); }} className={`rounded-md px-3 py-2 ${mode === 'login' ? 'bg-white text-brand-700 shadow-sm' : 'text-slate-600'}`}>Sign in</button>
            <button type="button" onClick={() => { setMode('setup'); setError(''); }} className={`rounded-md px-3 py-2 ${mode === 'setup' ? 'bg-white text-brand-700 shadow-sm' : 'text-slate-600'}`}>First-time setup</button>
          </div>

          <form onSubmit={submit} className="space-y-4">
            {mode === 'setup' && (
              <div>
                <label className="label" htmlFor="name">Your name</label>
                <input id="name" className="input" value={name} onChange={(e) => setName(e.target.value)} placeholder="Administrator" autoComplete="name" required />
              </div>
            )}
            <div>
              <label className="label" htmlFor="email">Email</label>
              <input id="email" className="input" type="email" value={email} onChange={(e) => setEmail(e.target.value)} placeholder="admin@example.com" autoComplete="username" required />
            </div>
            <div>
              <label className="label" htmlFor="password">Password</label>
              <input id="password" className="input" type="password" value={password} onChange={(e) => setPassword(e.target.value)} placeholder={mode === 'setup' ? 'At least 8 characters' : 'Your password'} autoComplete={mode === 'setup' ? 'new-password' : 'current-password'} minLength={8} required />
            </div>

            {mode === 'setup' && (
              <p className="rounded-lg bg-amber-50 px-3 py-2 text-xs text-amber-800">First-time setup creates the only administrator account. It works only when no account exists yet.</p>
            )}
            {error && <p role="alert" className="rounded-lg bg-red-50 px-3 py-2 text-sm text-red-700">{error}</p>}

            <button type="submit" className="btn-primary w-full" disabled={busy}>
              {busy ? 'Please wait…' : mode === 'setup' ? 'Create administrator' : 'Sign in'}
            </button>
          </form>

          <button type="button" onClick={() => setShowAdvanced((value) => !value)} className="mt-4 text-xs font-semibold text-slate-500 hover:text-slate-700">
            {showAdvanced ? 'Hide server address' : 'Server address'}
          </button>
          {showAdvanced && (
            <div className="mt-2">
              <label className="label" htmlFor="server">API server URL</label>
              <input id="server" className="input" value={serverUrl} onChange={(e) => onServerUrlChange(e.target.value)} placeholder="https://family.example.com" />
              <p className="mt-1 text-xs text-slate-500">Use HTTPS for any server outside your trusted local network. This dashboard talks only to this address.</p>
            </div>
          )}
        </div>
        <p className="mt-4 text-center text-xs text-slate-500">Only explicitly paired devices are visible. Screen sharing always requires approval on the family phone.</p>
      </div>
    </main>
  );
}
