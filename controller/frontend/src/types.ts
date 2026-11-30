export type Protocol = 'ldap' | 'kerberos' | 'ntlm' | 'computer';

export const PROTOCOLS: [Protocol, string][] = [
  ['ldap', 'LDAP'], ['kerberos', 'Kerberos'], ['ntlm', 'NTLM'], ['computer', 'Computers'],
];

export interface Config {
  grafanaUrl: string;
  dashboardUid: string;
  generators: string[];
}

export interface Totals {
  samples?: number;
  errors?: number;
  errorPct?: number;
  throughput?: number;
  avgMs?: number;
  active?: number;
}

/** A run as the API returns it: its settings flattened next to its outcome. */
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

export interface Status {
  state: 'idle' | 'running' | 'stopping';
  run?: Run;
  log?: string[];
}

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

export interface Comparison {
  a: Run;
  b: Run;
  transactions: { transaction: string; a: TxStats | null; b: TxStats | null }[];
  resources: { scope: 'dc' | 'worker'; host: string; metric: string; unit: string; a: number | null; b: number | null }[];
}
