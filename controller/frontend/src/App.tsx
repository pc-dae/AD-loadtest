import { useCallback, useEffect, useRef, useState } from 'react';
import { api } from './api';
import type { Config, Run, Status } from './types';
import RunForm from './components/RunForm';
import LivePanel from './components/LivePanel';
import RunHistory from './components/RunHistory';
import CompareRuns from './components/CompareRuns';

const STATE_LABEL: Record<string, string> = { idle: 'Idle', running: 'Running', stopping: 'Stopping' };

export default function App() {
  const [config, setConfig] = useState<Config | null>(null);
  const [profiles, setProfiles] = useState<string[]>([]);
  const [status, setStatus] = useState<Status | null>(null);
  const [unreachable, setUnreachable] = useState(false);
  const [runs, setRuns] = useState<Run[]>([]);
  const lastState = useRef<string | null>(null);
  const lastRunsRefresh = useRef(0);

  const loadRuns = useCallback(async () => {
    lastRunsRefresh.current = Date.now();
    try {
      setRuns(await api<Run[]>('/api/runs'));
    } catch {
      // Keep the last list; the status poll reports the controller being unreachable.
    }
  }, []);

  useEffect(() => {
    api<Config>('/api/config').then(setConfig).catch(() => {});
    api<string[]>('/api/profiles').then(setProfiles).catch(() => {});
  }, []);

  // Poll the run status every 2 s; refresh history when a run starts or ends, and every 10 s while one runs.
  useEffect(() => {
    let timer: number | undefined;
    let cancelled = false;
    const poll = async () => {
      try {
        const s = await api<Status>('/api/status');
        if (cancelled) return;
        setStatus(s);
        setUnreachable(false);
        const busy = s.state !== 'idle';
        if (s.state !== lastState.current || (busy && Date.now() - lastRunsRefresh.current > 10000)) {
          lastState.current = s.state;
          loadRuns();
        }
      } catch {
        if (!cancelled) setUnreachable(true);
      } finally {
        if (!cancelled) timer = window.setTimeout(poll, 2000);
      }
    };
    poll();
    return () => {
      cancelled = true;
      window.clearTimeout(timer);
    };
  }, [loadRuns]);

  const state = status?.state ?? 'idle';
  const dashboardBase = config ? `${config.grafanaUrl}/d/${config.dashboardUid}` : null;
  const dark = window.matchMedia('(prefers-color-scheme: dark)').matches;

  return (
    <>
      <header className="topbar">
        <div className="brand">
          <svg viewBox="0 0 24 24" width="22" height="22" aria-hidden="true">
            <path d="M12 2 4 5v6c0 5 3.4 9.3 8 11 4.6-1.7 8-6 8-11V5l-8-3Z" fill="none" stroke="currentColor" strokeWidth="2" strokeLinejoin="round" />
            <path d="m8.5 12 2.5 2.5 4.5-5" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" />
          </svg>
          <span>AD load test</span>
        </div>
        <div className="topbar-right">
          <span className={unreachable ? 'pill' : `pill pill-${state}`} role="status">
            {unreachable ? 'Controller unreachable' : STATE_LABEL[state] ?? state}
          </span>
          {dashboardBase && (
            <a className="link" href={`${dashboardBase}?from=now-15m&to=now`} target="_blank" rel="noopener">Open Grafana ↗</a>
          )}
        </div>
      </header>

      <main>
        <section className="grid">
          <RunForm profiles={profiles} generators={config?.generators ?? []} state={state} onStarted={() => { lastState.current = null; }} />
          <LivePanel status={status} />
        </section>

        <section className="card">
          <div className="card-head">
            <h2>Dashboard</h2>
            <span className="muted small">Per-transaction detail, DC and load-generator resources from Prometheus</span>
          </div>
          {dashboardBase && (
            <iframe id="grafana" title="Grafana dashboard" loading="lazy"
              src={`${dashboardBase}?from=now-15m&to=now&refresh=5s&kiosk&theme=${dark ? 'dark' : 'light'}`} />
          )}
        </section>

        <RunHistory runs={runs} onRefresh={loadRuns} />
        <CompareRuns runs={runs} dashboardBase={dashboardBase} />
      </main>
    </>
  );
}
