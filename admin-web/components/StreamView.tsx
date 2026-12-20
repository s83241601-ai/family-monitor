'use client';

import { useCallback, useEffect, useRef, useState } from 'react';
import { wsUrlFor, type ScreenSession } from '@/services/api';

type Props = {
  serverUrl: string;
  accessToken: string | null;
  session: ScreenSession;
  onEvent: () => void;
};

export default function StreamView({ serverUrl, accessToken, session, onEvent }: Props) {
  const [frameUrl, setFrameUrl] = useState<string | null>(null);
  const [connection, setConnection] = useState<'connecting' | 'open' | 'closed' | 'error'>('connecting');
  const [message, setMessage] = useState('');
  const [attempt, setAttempt] = useState(0);
  const socketRef = useRef<WebSocket | null>(null);
  const frameRef = useRef<string | null>(null);
  const endedRef = useRef(false);

  const clearFrame = useCallback(() => {
    if (frameRef.current) URL.revokeObjectURL(frameRef.current);
    frameRef.current = null;
    setFrameUrl(null);
  }, []);

  useEffect(() => {
    if (!accessToken) return;
    endedRef.current = false;
    setConnection('connecting');
    setMessage('');
    let retryTimer: ReturnType<typeof setTimeout> | null = null;
    let disposed = false;
    const url = wsUrlFor(serverUrl, `/api/screen/stream?sessionId=${encodeURIComponent(session.id)}&role=admin&token=${encodeURIComponent(accessToken)}`);
    const socket = new WebSocket(url);
    socket.binaryType = 'blob';
    socketRef.current = socket;

    socket.onopen = () => {
      if (disposed) return;
      setConnection('open');
    };
    socket.onmessage = (event) => {
      if (typeof event.data === 'string') {
        try {
          const data = JSON.parse(event.data) as { type?: string; message?: string; status?: string; reason?: string };
          if (data.type === 'ended') {
            endedRef.current = true;
            setMessage(`Session ended${data.reason ? ` (${data.reason.replace(/_/g, ' ')})` : ''}.`);
            setConnection('closed');
            onEvent();
            return;
          }
          if (data.type === 'error' && data.message) setMessage(data.message);
          if (data.type === 'screen_update') onEvent();
        } catch { /* ignore non-JSON text */ }
        return;
      }
      const blob = event.data as Blob;
      const next = URL.createObjectURL(blob);
      if (frameRef.current) URL.revokeObjectURL(frameRef.current);
      frameRef.current = next;
      setFrameUrl(next);
    };
    socket.onerror = () => {
      if (disposed) return;
      setConnection('error');
      setMessage('The live stream connection failed.');
    };
    socket.onclose = () => {
      if (disposed) return;
      setConnection('closed');
      if (!endedRef.current) {
        // The admin token or network may have changed. Reconnect while the session
        // stays approved. Android continues to show its own capture indicator.
        retryTimer = setTimeout(() => setAttempt((value) => value + 1), 2500);
      }
    };
    return () => {
      disposed = true;
      if (retryTimer) clearTimeout(retryTimer);
      socket.close();
      socketRef.current = null;
    };
  }, [serverUrl, accessToken, session.id, attempt, onEvent]);

  useEffect(() => () => clearFrame(), [clearFrame]);

  return (
    <div>
      <div className="mb-2 flex flex-wrap items-center gap-2 text-xs">
        <span className={`badge ${connection === 'open' ? 'bg-emerald-100 text-emerald-800' : connection === 'connecting' ? 'bg-amber-100 text-amber-800' : 'bg-slate-200 text-slate-700'}`}>
          {connection === 'connecting' ? 'Connecting to media relay' : connection === 'open' ? 'Stream connected' : connection === 'error' ? 'Stream error' : 'Stream disconnected'}
        </span>
        {frameUrl && <span className="badge bg-brand-50 text-brand-700">Live screen frames</span>}
        <button type="button" className="btn-secondary !px-2.5 !py-1 text-xs" onClick={() => setAttempt((value) => value + 1)}>Reconnect</button>
      </div>
      <div className="flex min-h-[240px] items-center justify-center overflow-hidden rounded-xl border border-slate-800 bg-slate-950">
        {frameUrl ? (
          // eslint-disable-next-line @next/next/no-img-element
          <img src={frameUrl} alt="Live screen from the family device" className="max-h-[70vh] w-auto max-w-full object-contain" />
        ) : (
          <div className="max-w-md p-6 text-center text-sm text-slate-300">
            <p className="font-semibold text-white">No screen frames yet</p>
            <p className="mt-2">{message || 'The family phone must approve Android\'s screen-capture dialog before frames can arrive. If it approved, frames start when the phone opens the stream.'}</p>
          </div>
        )}
      </div>
      <p className="mt-2 text-xs text-slate-500">
        Frames are relayed through your server only to signed-in administrators. They are not stored. Android shows a screen-capture indicator while the session is active.
      </p>
    </div>
  );
}
