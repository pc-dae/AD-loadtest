// Top-level page: header with the run state and a Grafana link, the run form and
// live panel side by side, the embedded Grafana dashboard, run history and the
// run comparison. App owns the shared state and all polling; the panels get it
// through props.
//
// API calls made here:
//   GET /api/config    once, for the Grafana URL, dashboard UID and load generators
//   GET /api/profiles  once, for the target profile list
//   GET /api/status    every 2 s
//   GET /api/runs      when the run state changes, every 10 s during a run, and on Refresh
import { useCallback, useEffect, useRef, useState } from 'react';
import { api } from './api';
import type { Config, Run, Status } from './types';
import RunForm from './components/RunForm';
import LivePanel from './components/LivePanel';
import RunHistory from './components/RunHistory';
import CompareRuns from './components/CompareRuns';

/** Header pill text for each state reported by GET /api/status. */
const STATE_LABEL: Record<string, string> = { idle: 'Idle', running: 'Running', stopping: 'Stopping' };

/** The whole dashboard. */
export default function App() {
  const [config, setConfig] = useState<Config | null>(null);
  const [profiles, setProfiles] = useState<string[]>([]);
  const [status, setStatus] = useState<Status | null>(null);
  const [unreachable, setUnreachable] = useState(false);
  const [runs, setRuns] = useState<Run[]>([]);
  // Refs rather than state: the poll loop reads them without re-rendering or
  // restarting the effect. lastState is the state seen by the previous poll;
  // lastRunsRefresh is when the history was last fetched (ms since epoch).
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

  // Static data: fetched once. On failure the form and links stay empty; the
  // status poll shows the controller as unreachable.
  useEffect(() => {
    api<Config>('/api/config').then(setConfig).catch(() => {});
    api<string[]>('/api/profiles').then(setProfiles).catch(() => {});
  }, []);

  // Poll the run status every 2 s; refresh history when a run starts or ends, and every 10 s while one runs.
  // The next poll is scheduled only after the previous one settles (setTimeout,
  // not setInterval), so a slow controller never has overlapping requests.
  // `cancelled` stops a late response updating state after unmount.
  // The first poll always refreshes the history because lastState starts null.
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
  // Base URL of the provisioned Grafana dashboard; callers append time range and options.
  const dashboardBase = config ? `${config.grafanaUrl}/d/${config.dashboardUid}` : null;
  // Match the embedded dashboard's theme to the browser's. Read on each render,
  // so a theme change applies the next time App re-renders.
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
          {/* Resetting lastState makes the next poll treat the state as changed and reload the history straight away. */}
          <RunForm profiles={profiles} generators={config?.generators ?? []} state={state} onStarted={() => { lastState.current = null; }} />
          <LivePanel status={status} />
        </section>

        <section className="card">
          <div className="card-head">
            <h2>Dashboard</h2>
            <span className="muted small">Per-transaction detail, DC and load-generator resources from Prometheus</span>
          </div>
          {/* Kiosk mode hides Grafana's chrome; the panel shows the last 15 minutes and refreshes every 5 s.
              Grafana must allow embedding (anonymous access and allow_embedding) for this to render. */}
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
