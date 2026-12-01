// Run history table: every run in the database, web and command line, newest
// first, with a link to each JMeter HTML report. The rows come from
// GET /api/runs, which App fetches; the Refresh button asks App to fetch again.
// Report links point at /results/{id}/report/index.html, which the controller
// serves as static files from its results directory.
import { fmt, fmtDuration, profileName } from '../format';
import type { Run } from '../types';

/**
 * Outcome cell. Checked in order: still running (a web run without an end time),
 * a CLI run with no recorded exit code (the controller only imported its result
 * folder, so the outcome is unknown), stopped by request, completed, failed.
 */
function Outcome({ run }: { run: Run }) {
  if (run.status === 'running' || (run.source === 'web' && !run.endedAt)) return <span className="status status-ok">● running</span>;
  if (run.source === 'cli' && run.exitCode == null) return <span className="status muted">command line</span>;
  if (run.stopRequested) return <span className="status status-warn">■ stopped</span>;
  if (run.exitCode === 0 || run.status === 'completed') return <span className="status status-ok">✓ completed</span>;
  return <span className="status status-bad">✕ exit {run.exitCode}</span>;
}

/** The run history card. */
export default function RunHistory({ runs, onRefresh }: { runs: Run[]; onRefresh: () => void }) {
  return (
    <section className="card">
      <div className="card-head">
        <h2>Run history</h2>
        <button type="button" className="btn btn-quiet" onClick={onRefresh}>Refresh</button>
      </div>
      <div className="table-wrap">
        <table>
          <thead>
            <tr>
              <th scope="col">Run</th>
              <th scope="col">Label</th>
              <th scope="col">Source</th>
              <th scope="col">Profile</th>
              <th scope="col" className="num">LDAP / Krb / NTLM / PC</th>
              <th scope="col" className="num">Duration</th>
              <th scope="col" className="num">Samples</th>
              <th scope="col" className="num">Req/s</th>
              <th scope="col" className="num">Errors</th>
              <th scope="col">Outcome</th>
              <th scope="col">Report</th>
            </tr>
          </thead>
          <tbody>
            {runs.length === 0 && <tr><td colSpan={11} className="muted">No runs yet.</td></tr>}
            {runs.map((r) => (
              <tr key={r.id}>
                <td className="mono">{r.id}</td>
                <td>{r.label}</td>
                <td>{r.source === 'cli' ? 'CLI' : 'Web'}</td>
                <td>{profileName(r.profile)}</td>
                {/* Runs recorded before the computer protocol existed have no computerThreads; show 0. */}
                <td className="num">{r.ldapThreads !== undefined ? `${r.ldapThreads} / ${r.kerberosThreads} / ${r.ntlmThreads} / ${r.computerThreads ?? 0}` : '–'}</td>
                <td className="num">{r.duration ? fmtDuration(Number(r.duration)) : '–'}</td>
                <td className="num">{fmt(r.total?.samples)}</td>
                <td className="num">{fmt(r.total?.throughput, 1)}</td>
                <td className="num">{r.total?.errors !== undefined && r.total?.errors !== null ? `${fmt(r.total.errors)} (${fmt(r.total.errorPct, 2)}%)` : '–'}</td>
                <td><Outcome run={r} /></td>
                <td className={r.hasReport ? undefined : 'muted'}>
                  {r.hasReport
                    ? <a className="link" href={`/results/${encodeURIComponent(r.id)}/report/index.html`} target="_blank" rel="noopener">HTML report ↗</a>
                    : '–'}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </section>
  );
}
