// Live panel: progress of the current (or last) run, headline figures and the
// tail of the JMeter console. Makes no API calls itself; it renders the
// GET /api/status response that App polls every 2 s.
import { useEffect, useRef } from 'react';
import { fmt, fmtDuration, profileName } from '../format';
import { PROTOCOLS, type Status } from '../types';

/** Shows the run in `status`, or a prompt to start one when there is none. */
export default function LivePanel({ status }: { status: Status | null }) {
  const consoleRef = useRef<HTMLPreElement>(null);
  const run = status?.run;
  const busy = !!status && status.state !== 'idle';
  const log = (status?.log ?? []).join('\n');

  // Follow the console while the user is at the bottom of it.
  // The 80 px tolerance keeps following when new lines arrive slightly past the
  // bottom, but stops if the user has scrolled up to read earlier output.
  useEffect(() => {
    const el = consoleRef.current;
    if (el && el.scrollTop + el.clientHeight >= el.scrollHeight - 80) el.scrollTop = el.scrollHeight;
  }, [log]);

  let progress = 'No run yet. Configure one and press Start.';
  let pct = 0;
  if (run) {
    // Guard against a missing or zero duration so the percentage never divides by zero.
    const duration = Number(run.duration) || 1;
    // "of up to": a run can end before its duration once its attempt totals are reached.
    pct = busy ? Math.min(100, ((run.elapsedSec ?? 0) / duration) * 100) : 100;
    if (busy) {
      const threads = PROTOCOLS.filter(([k]) => Number(run[`${k}Threads`]) > 0).map(([k, n]) => `${n} ${run[`${k}Threads`]}`).join(' / ');
      const gens = Number(run.generators) > 1 ? ` on ${run.generators} generators` : '';
      progress = `${fmtDuration(run.elapsedSec ?? 0)} of up to ${fmtDuration(duration)} · ${profileName(run.profile)}${run.label ? ` · ${run.label}` : ''} · ${threads} threads${gens}`;
    } else {
      // A stop request takes precedence: a graceful stop can still exit 0.
      const outcome = run.stopRequested ? 'stopped early' : run.exitCode === 0 ? 'completed' : `failed (exit ${run.exitCode})`;
      progress = `Last run ${outcome} after ${fmtDuration(run.elapsedSec ?? 0)}.`;
    }
  }
  // While running, the latest 5-second interval; once finished, the whole-run totals.
  const live = busy && run?.interval ? run.interval : run?.total;
  const total = run?.total;

  return (
    <section className="card" aria-labelledby="live-title">
      <div className="card-head">
        <h2 id="live-title">Live</h2>
        <span className="muted mono">{run?.id}</span>
      </div>
      <div className="progress" aria-hidden="true"><div id="progress-bar" style={{ width: `${pct}%` }} /></div>
      <p id="progress-text" className="muted small">{progress}</p>
      <div className="tiles">
        <Tile label="Throughput" value={live ? fmt(live.throughput, 1) : '–'} unit="req/s" />
        <Tile label="Avg response" value={live ? fmt(live.avgMs) : '–'} unit="ms" />
        <Tile label="Errors" value={total ? fmt(total.errorPct, 2) : '–'} unit="%" bad={!!total && (total.errors ?? 0) > 0} />
        <Tile label="Active threads" value={run?.interval?.active !== undefined ? fmt(run.interval.active) : '–'} unit=" " />
        <Tile label="Samples" value={total ? fmt(total.samples) : '–'} unit="total" />
      </div>
      <p className="muted small">Throughput, response time and active threads come from the latest 5-second JMeter summary; errors and samples cover the whole run.</p>
      <details open>
        <summary>JMeter console</summary>
        <pre ref={consoleRef} className="console" tabIndex={0}>{log}</pre>
      </details>
    </section>
  );
}

/** One headline figure; `bad` highlights it (used when the run has errors). */
function Tile({ label, value, unit, bad }: { label: string; value: string; unit: string; bad?: boolean }) {
  return (
    <div className="tile">
      <span className="tile-label">{label}</span>
      <span className={bad ? 'tile-value bad' : 'tile-value'}>{value}</span>
      <span className="tile-unit">{unit}</span>
    </div>
  );
}
