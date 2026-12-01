// Compare runs: pick a baseline (A) and a comparison (B) from the finished runs
// and show them side by side: per-transaction response times and errors, then
// DC and load-generator resource use over each run's steady state. The typical
// use is the same load without and with a security agent on the DCs.
//
// API call: GET /api/compare?a={runId}&b={runId}, on submit only. The run list
// comes from App (GET /api/runs).
import { useEffect, useState, type FormEvent } from 'react';
import { api } from '../api';
import { fmt, fmtMetric, pctChange } from '../format';
import { PROTOCOLS, type Comparison, type Run } from '../types';

/**
 * Percentage-change cell for B against A. With `colour`, changes of 5% or more
 * are highlighted; it is only used for response times, where an increase is
 * worse. Resource deltas are shown uncoloured because a rise is not necessarily bad.
 */
function Delta({ value, colour }: { value: number | null; colour: boolean }) {
  if (value === null) return <td className="num">–</td>;
  // Response times: slower by 5% or more is worse, faster by 5% or more is better.
  const cls = colour && Math.abs(value) >= 5 ? (value > 0 ? ' delta-worse' : ' delta-better') : '';
  return <td className={`num${cls}`}>{`${value > 0 ? '+' : ''}${fmt(value, 1)}%`}</td>;
}

/** `A / B` text for a table cell. */
const pair = (a: unknown, b: unknown, digits = 0) => `${fmt(a, digits)} / ${fmt(b, digits)}`;

/** One-line summary of a run for the caption: id, label and threads per enabled protocol. */
function describe(r: Run): string {
  const threads = PROTOCOLS.filter(([k]) => Number(r[`${k}Threads`]) > 0).map(([k, n]) => `${n} ${r[`${k}Threads`]}`).join(', ');
  return `${r.id}${r.label ? ` (${r.label})` : ''}${threads ? `: ${threads} threads` : ''}`;
}

/** The comparison card. `dashboardBase` is the Grafana dashboard URL, or null before /api/config loads. */
export default function CompareRuns({ runs, dashboardBase }: { runs: Run[]; dashboardBase: string | null }) {
  // Only runs with a JMeter report have per-transaction results to compare.
  const finished = runs.filter((r) => r.hasReport && r.status !== 'running');
  const [a, setA] = useState('');
  const [b, setB] = useState('');
  const [data, setData] = useState<Comparison | null>(null);
  const [error, setError] = useState<string | null>(null);

  // Default to the two most recent finished runs: the older as baseline.
  // GET /api/runs is newest first, so finished[0] is the latest. A choice the user
  // has made is never overwritten, because only empty selections are filled.
  useEffect(() => {
    if (!a && finished[1]) setA(finished[1].id);
    if (!b && finished[0]) setB(finished[0].id);
  }, [finished, a, b]);

  async function compare(event: FormEvent) {
    event.preventDefault();
    setError(null);
    try {
      setData(await api<Comparison>(`/api/compare?a=${encodeURIComponent(a)}&b=${encodeURIComponent(b)}`));
    } catch (e) {
      setError((e as Error).message);
      setData(null);
    }
  }

  const option = (r: Run) => <option key={r.id} value={r.id}>{r.label ? `${r.id} · ${r.label}` : r.id}</option>;
  // Grafana link for one run, limited to its first and last sample times; falls
  // back to the dashboard's default range when the run has no sample times.
  const grafana = (r: Run) => (dashboardBase && r.firstSampleMs ? `${dashboardBase}?from=${r.firstSampleMs}&to=${r.lastSampleMs}` : dashboardBase ?? '#');

  return (
    <section className="card" aria-labelledby="compare-title">
      <div className="card-head">
        <h2 id="compare-title">Compare runs</h2>
        <span className="muted small">e.g. without and with a security agent on the DCs</span>
      </div>
      <form className="compare-form" onSubmit={compare}>
        <label className="field">
          <span>Baseline (A)</span>
          <select required value={a} onChange={(e) => setA(e.target.value)}>{finished.map(option)}</select>
        </label>
        <label className="field">
          <span>Comparison (B)</span>
          <select required value={b} onChange={(e) => setB(e.target.value)}>{finished.map(option)}</select>
        </label>
        <button type="submit" className="btn btn-quiet">Compare</button>
      </form>
      {error && <p className="error" role="alert">{error}</p>}
      {data && (
        <div>
          <p className="muted small">A = {describe(data.a)}. B = {describe(data.b)}.</p>
          <h3>Response times and errors</h3>
          <div className="table-wrap">
            <table>
              <thead>
                <tr>
                  <th scope="col">Transaction</th>
                  <th scope="col" className="num">Samples A / B</th>
                  <th scope="col" className="num">Req/s A / B</th>
                  <th scope="col" className="num">Mean ms A / B</th>
                  <th scope="col" className="num">Δ mean</th>
                  <th scope="col" className="num">p95 ms A / B</th>
                  <th scope="col" className="num">Δ p95</th>
                  <th scope="col" className="num">p99 ms A / B</th>
                  <th scope="col" className="num">Errors % A / B</th>
                </tr>
              </thead>
              <tbody>
                {data.transactions.map(({ transaction, a: ta, b: tb }) => (
                  <tr key={transaction}>
                    <td className={transaction === 'Total' ? 'strong' : undefined}>{transaction}</td>
                    <td className="num">{pair(ta?.samples, tb?.samples)}</td>
                    <td className="num">{pair(ta?.throughput, tb?.throughput, 1)}</td>
                    <td className="num">{pair(ta?.mean, tb?.mean, 1)}</td>
                    <Delta value={pctChange(ta?.mean, tb?.mean)} colour />
                    <td className="num">{pair(ta?.p95, tb?.p95, 1)}</td>
                    <Delta value={pctChange(ta?.p95, tb?.p95)} colour />
                    <td className="num">{pair(ta?.p99, tb?.p99, 1)}</td>
                    <td className="num">{pair(ta?.errorPct, tb?.errorPct, 2)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <h3>Domain controllers and load generators <span className="muted small">(steady state, after ramp-up)</span></h3>
          {data.resources.length === 0
            ? <p className="muted small">No resource metrics were recorded for these runs. They come from Prometheus when each run ends: Telegraf on Windows DCs, the Samba container (Docker lab or Kubernetes), and the load generators' JVMs.</p>
            : (
              <div className="table-wrap">
                <table>
                  <thead>
                    <tr>
                      <th scope="col">Where</th>
                      <th scope="col">Host</th>
                      <th scope="col">Metric</th>
                      <th scope="col" className="num">A</th>
                      <th scope="col" className="num">B</th>
                      <th scope="col" className="num">Δ</th>
                    </tr>
                  </thead>
                  <tbody>
                    {data.resources.map((m) => (
                      <tr key={`${m.scope}/${m.host}/${m.metric}`}>
                        <td>{m.scope === 'dc' ? 'DC' : 'Load generator'}</td>
                        <td className="mono">{m.host}</td>
                        <td>{m.metric}</td>
                        <td className="num">{fmtMetric(m.a, m.unit)}</td>
                        <td className="num">{fmtMetric(m.b, m.unit)}</td>
                        <Delta value={pctChange(m.a, m.b)} colour={false} />
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
            )}
          <p className="small">
            <a className="link" href={grafana(data.a)} target="_blank" rel="noopener">Run A in Grafana ↗</a>
            {' · '}
            <a className="link" href={grafana(data.b)} target="_blank" rel="noopener">Run B in Grafana ↗</a>
          </p>
        </div>
      )}
    </section>
  );
}
