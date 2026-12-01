// Shapes of the controller's JSON responses, mirroring ApiController and
// RunViews in the backend. Fields are optional where the backend may omit them
// or send null (for example before a run has produced any results).

/** Protocol keys; each is also the prefix of its RunRequest fields (`ldapThreads`, `ldapRate`, ...). */
export type Protocol = 'ldap' | 'kerberos' | 'ntlm' | 'computer';

/** Protocols in display order, with their labels. Drives the load table, history and comparison text. */
export const PROTOCOLS: [Protocol, string][] = [
  ['ldap', 'LDAP'], ['kerberos', 'Kerberos'], ['ntlm', 'NTLM'], ['computer', 'Computers'],
];

/** `GET /api/config`: where Grafana is and which remote load generators exist (empty when JMeter runs in the controller). */
export interface Config {
  grafanaUrl: string;
  dashboardUid: string;
  generators: string[];
}

/**
 * JMeter summary figures. `total` covers the whole run; `interval` is the latest
 * 5-second JMeter summary and is only present on the live run. `active` is the
 * active thread count.
 */
export interface Totals {
  samples?: number;
  errors?: number;
  errorPct?: number;
  throughput?: number;
  avgMs?: number;
  active?: number;
}

/**
 * A run as the API returns it: its settings flattened next to its outcome.
 * The settings (`ldapThreads`, `kerberosRate`, `thinkMs`, ...) are not listed
 * individually, hence the index signature; read them as `run[`${key}Threads`]`.
 * `elapsedSec` and `interval` only come from the in-memory live run.
 */
export interface Run {
  id: string;
  label?: string;
  source: 'web' | 'cli';
  profile?: string;
  status?: string;
  duration?: number;
  rampup?: number;
  generators?: number;
  startedAt?: string;
  endedAt?: string | null;
  elapsedSec?: number;
  exitCode?: number | null;
  stopRequested?: boolean;
  hasReport?: boolean;
  total?: Totals | null;
  interval?: Totals | null;
  firstSampleMs?: number | null;
  lastSampleMs?: number | null;
  [setting: string]: unknown;
}

/** `GET /api/status`: the current or last run and the tail of its JMeter console (last 40 lines). */
export interface Status {
  state: 'idle' | 'running' | 'stopping';
  run?: Run;
  log?: string[];
}

/** Per-transaction statistics from a run's JMeter report; times are in milliseconds. */
export interface TxStats {
  transaction: string;
  samples?: number;
  errors?: number;
  errorPct?: number;
  throughput?: number;
  mean?: number;
  median?: number;
  p90?: number;
  p95?: number;
  p99?: number;
  max?: number;
}

/**
 * `GET /api/compare?a=&b=`: two runs side by side. `transactions` starts with
 * the `Total` row; a side is null when that run has no such transaction.
 * `resources` are steady-state DC (`dc`) and load-generator (`worker`) metrics.
 */
export interface Comparison {
  a: Run;
  b: Run;
  transactions: { transaction: string; a: TxStats | null; b: TxStats | null }[];
  resources: { scope: 'dc' | 'worker'; host: string; metric: string; unit: string; a: number | null; b: number | null }[];
}
