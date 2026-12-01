// Display helpers shared by the panels. Missing values render as an en dash so
// tables keep their shape while a run has no results yet.

/**
 * Formats a number with a fixed number of decimal places and en-GB grouping
 * (1,234.5). Accepts `unknown` because run settings arrive loosely typed; null,
 * undefined, empty strings and non-numbers render as an en dash.
 */
export function fmt(n: unknown, digits = 0): string {
  if (n === null || n === undefined || n === '' || Number.isNaN(Number(n))) return '–';
  return Number(n).toLocaleString('en-GB', { maximumFractionDigits: digits, minimumFractionDigits: digits });
}

/** Formats seconds as `45s` or `2m 05s`, rounding and clamping negatives to 0. */
export function fmtDuration(sec: number): string {
  const s = Math.max(0, Math.round(sec));
  const m = Math.floor(s / 60);
  return m ? `${m}m ${String(s % 60).padStart(2, '0')}s` : `${s}s`;
}

/**
 * Formats a stored resource metric for the comparison table. The unit comes from
 * the backend: `bytes` is shown in MB (MiB, 1,048,576 bytes), `percent` with one
 * decimal place, and anything else with two decimals below 10 and none above, so
 * small rates stay readable without cluttering large ones.
 */
export function fmtMetric(value: number | null | undefined, unit: string): string {
  if (value === null || value === undefined) return '–';
  if (unit === 'bytes') return `${fmt(value / 1048576)} MB`;
  if (unit === 'percent') return `${fmt(value, 1)}%`;
  const number = fmt(value, value < 10 ? 2 : 0);
  return unit ? `${number} ${unit}` : number;
}

/**
 * Percentage change from a to b, or null when it can't be worked out (either
 * value missing, or a is 0 so the change would be infinite).
 */
export function pctChange(a: unknown, b: unknown): number | null {
  if (a === null || a === undefined || b === null || b === undefined || Number(a) === 0) return null;
  return ((Number(b) - Number(a)) / Number(a)) * 100;
}

/** Profile file name without its `.properties` suffix, or an en dash when unset. */
export const profileName = (p?: string) => (p ? p.replace(/\.properties$/, '') : '–');
