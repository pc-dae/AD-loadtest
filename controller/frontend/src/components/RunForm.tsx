// New-run form: target profile, duration, ramp-up, label, per-protocol load,
// failure-test settings, target DCs, load-generator count, think time and the
// authorisation lookup mode, plus Start and Stop buttons.
//
// API calls:
//   POST /api/runs       Start: sends the form as a JSON RunRequest
//   POST /api/runs/stop  Stop: asks the current run to stop gracefully
//
// The controller does the authoritative validation (RunRequest.fromForm) and
// returns { error } on failure, which is shown under the form. The input
// min/max values here mirror the backend's limits so most mistakes are caught
// by the browser first.
import { useState, type FormEvent } from 'react';
import { postJson } from '../api';
import { fmt, fmtDuration, profileName } from '../format';
import { PROTOCOLS, type Protocol } from '../types';

interface Props {
  /** Profile file names from GET /api/profiles. */
  profiles: string[];
  /** Remote load-generator hosts from GET /api/config; empty when JMeter runs in the controller. */
  generators: string[];
  /** Run state from GET /api/status; the form is locked unless it is `idle`. */
  state: string;
  /** Called after the controller accepts a run, so App refreshes the history. */
  onStarted: () => void;
}

/** Threads, target rate (attempts/s) and attempt total for each protocol. */
type Load = Record<Protocol, { threads: number; rate: number; attempts: number }>;

// 5 threads per protocol, unpaced (rate 0) and with no attempt limit (0), so the
// run ends on its duration. Matches the backend defaults; computers have had
// 5 threads like the others since 0.5.0.
const DEFAULT_LOAD: Load = {
  ldap: { threads: 5, rate: 0, attempts: 0 },
  kerberos: { threads: 5, rate: 0, attempts: 0 },
  ntlm: { threads: 5, rate: 0, attempts: 0 },
  computer: { threads: 5, rate: 0, attempts: 0 },
};

/**
 * Plain-language check of the load: how long the attempts take at the target rate.
 * Shown live under the load table so the user can see what a rate/attempts
 * combination means before starting. Protocols with no threads, or with neither
 * a rate nor an attempt total (unpaced until the duration ends), are left out.
 * A rate with attempts warns when the attempts need longer than the duration,
 * because the duration ends the run first.
 */
function loadSummary(load: Load, duration: number): string {
  const lines: string[] = [];
  for (const [key, name] of PROTOCOLS) {
    const { threads, rate, attempts } = load[key];
    if (!threads || (!rate && !attempts)) continue;
    if (rate && attempts) {
      const needed = attempts / rate;
      const late = needed > duration ? ` (longer than the ${fmtDuration(duration)} duration, which ends the run first)` : '';
      lines.push(`${name}: ${fmt(attempts)} attempts at ${fmt(rate, 1)}/s ≈ ${fmtDuration(needed)}${late}.`);
    } else if (rate) {
      lines.push(`${name}: ${fmt(rate, 1)}/s for ${fmtDuration(duration)} ≈ ${fmt(rate * duration)} attempts.`);
    } else {
      lines.push(`${name}: stops after ${fmt(attempts)} attempts, as fast as ${threads} threads go.`);
    }
  }
  return lines.join(' ');
}

export default function RunForm({ profiles, generators, state, onStarted }: Props) {
  const [profile, setProfile] = useState('');
  const [label, setLabel] = useState('');
  const [duration, setDuration] = useState(120);
  const [rampup, setRampup] = useState(10);
  const [load, setLoad] = useState<Load>(DEFAULT_LOAD);
  const [badPasswordPct, setBadPasswordPct] = useState(0);
  const [badPasswordMaxPerUser, setBadPasswordMaxPerUser] = useState(0);
  const [targetHosts, setTargetHosts] = useState('');
  const [generatorCount, setGeneratorCount] = useState<number | null>(null);
  const [thinkMs, setThinkMs] = useState(0);
  const [authzBindAs, setAuthzBindAs] = useState('user');
  const [error, setError] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);

  const busy = state !== 'idle';
  // Until the user picks one, default to lab.properties when present, else the first profile.
  const selectedProfile = profile || (profiles.includes('lab.properties') ? 'lab.properties' : profiles[0] ?? '');
  // Until the user picks a count, use all available load generators.
  const gens = generatorCount ?? generators.length;

  // A cleared number input is stored as 0 (no limit, or disabled for threads) rather than NaN.
  const setProtocol = (key: Protocol, field: 'threads' | 'rate' | 'attempts', value: string) =>
    setLoad((l) => ({ ...l, [key]: { ...l[key], [field]: value === '' ? 0 : Number(value) } }));

  async function submit(event: FormEvent) {
    event.preventDefault();
    setError(null);
    setSubmitting(true);
    // Field names match RunRequest.fromForm: per protocol <key>Threads, <key>Rate and <key>Attempts.
    const body: Record<string, unknown> = {
      profile: selectedProfile, label, duration, rampup, thinkMs, authzBindAs,
      badPasswordPct, badPasswordMaxPerUser, targetHosts,
    };
    for (const [key] of PROTOCOLS) {
      body[`${key}Threads`] = load[key].threads;
      body[`${key}Rate`] = load[key].rate;
      body[`${key}Attempts`] = load[key].attempts;
    }
    // Only send a generator count when remote generators exist; without them the backend ignores it anyway.
    // The backend also rejects thread counts that are not a multiple of this count.
    if (generators.length) body.generators = gens;
    try {
      await postJson('/api/runs', body);
      onStarted();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setSubmitting(false);
    }
  }

  async function stop() {
    try {
      await postJson('/api/runs/stop');
    } catch (e) {
      setError((e as Error).message);
    }
  }

  return (
    <form className="card" autoComplete="off" onSubmit={submit}>
      <h2>New run</h2>
      {/* Disabling the fieldset locks every input while a run is active. */}
      <fieldset disabled={busy} className="plain">
        <label className="field">
          <span>Target profile</span>
          <select value={selectedProfile} onChange={(e) => setProfile(e.target.value)}>
            {profiles.map((p) => <option key={p} value={p}>{profileName(p)}</option>)}
          </select>
        </label>

        <div className="row2">
          <label className="field">
            <span>Duration (s)</span>
            <input type="number" min={1} max={86400} required value={duration} onChange={(e) => setDuration(Number(e.target.value))} />
          </label>
          <label className="field">
            <span>Ramp-up (s)</span>
            <input type="number" min={0} max={3600} required value={rampup} onChange={(e) => setRampup(Number(e.target.value))} />
          </label>
        </div>

        <label className="field">
          <span>Label <span className="muted">(optional, e.g. baseline or agent on)</span></span>
          <input type="text" maxLength={60} value={label} onChange={(e) => setLabel(e.target.value)} />
        </label>

        <fieldset>
          <legend>Load per protocol</legend>
          <table className="load-table">
            <thead>
              <tr><th scope="col">Protocol</th><th scope="col" className="num">Threads</th><th scope="col" className="num">Rate /s</th><th scope="col" className="num">Attempts</th></tr>
            </thead>
            <tbody>
              {PROTOCOLS.map(([key, name]) => (
                <tr key={key}>
                  <th scope="row">{name}</th>
                  <td><input type="number" min={0} max={5000} required aria-label={`${name} threads`}
                    value={load[key].threads} onChange={(e) => setProtocol(key, 'threads', e.target.value)} /></td>
                  <td><input type="number" min={0} max={100000} step="any" aria-label={`${name} target rate per second`}
                    value={load[key].rate} onChange={(e) => setProtocol(key, 'rate', e.target.value)} /></td>
                  <td><input type="number" min={0} max={100000000} aria-label={`${name} total attempts`}
                    value={load[key].attempts} onChange={(e) => setProtocol(key, 'attempts', e.target.value)} /></td>
                </tr>
              ))}
            </tbody>
          </table>
          <p className="hint">An attempt is one login: LDAP bind + group check, Kerberos TGT + service ticket, an NTLM session, or a computer's Kerberos logon. Rate and attempts are for the whole run; 0 means no limit, and the run stops at the attempts total or the duration, whichever comes first. 0 threads disables a protocol.</p>
          <p className="hint" aria-live="polite">{loadSummary(load, duration)}</p>
        </fieldset>

        <fieldset>
          <legend>Failure test</legend>
          <div className="row2">
            <label className="field">
              <span>Bad passwords (%)</span>
              <input type="number" min={0} max={100} step="any" value={badPasswordPct} onChange={(e) => setBadPasswordPct(Number(e.target.value))} />
            </label>
            <label className="field">
              <span>Max bad per user</span>
              <input type="number" min={0} max={1000} value={badPasswordMaxPerUser} onChange={(e) => setBadPasswordMaxPerUser(Number(e.target.value))} />
            </label>
          </div>
          <p className="hint">Wrong-password attempts are expected to be rejected. On a domain with account lockout, keep the maximum per user below the lockout threshold (0 = no cap).</p>
        </fieldset>

        <label className="field">
          <span>Target DCs <span className="muted">(optional; blank = the profile's)</span></span>
          <input type="text" placeholder="dc1.example.com,dc2.example.com" spellCheck={false}
            value={targetHosts} onChange={(e) => setTargetHosts(e.target.value)} />
        </label>

        {generators.length > 0 && (
          <label className="field">
            <span>Load generators</span>
            <select value={gens} onChange={(e) => setGeneratorCount(Number(e.target.value))}>
              {generators.map((host, i) => (
                <option key={host} value={i + 1}>{i === 0 ? `1 (${host})` : `${i + 1} of ${generators.length}`}</option>
              ))}
            </select>
          </label>
        )}

        <div className="row2">
          <label className="field">
            <span>Think time (ms)</span>
            <input type="number" min={0} max={60000} required value={thinkMs} onChange={(e) => setThinkMs(Number(e.target.value))} />
          </label>
          <label className="field">
            <span>Authorisation lookup</span>
            <select value={authzBindAs} onChange={(e) => setAuthzBindAs(e.target.value)}>
              <option value="user">Bind as each user</option>
              <option value="service">Service account</option>
            </select>
          </label>
        </div>
      </fieldset>

      {error && <p className="error" role="alert">{error}</p>}

      <div className="actions">
        <button type="submit" className="btn btn-primary" disabled={busy || submitting}>Start run</button>
        {/* Stop is only enabled while running; once stopping, a second request would be pointless. */}
        <button type="button" className="btn btn-danger" disabled={state !== 'running'} onClick={stop}>Stop</button>
      </div>
    </form>
  );
}
