export function fmt(n: unknown, digits = 0): string {
  if (n === null || n === undefined || n === '' || Number.isNaN(Number(n))) return '–';
  return Number(n).toLocaleString('en-GB', { maximumFractionDigits: digits, minimumFractionDigits: digits });
}

export function fmtDuration(sec: number): string {
  const s = Math.max(0, Math.round(sec));
  const m = Math.floor(s / 60);
  return m ? `${m}m ${String(s % 60).padStart(2, '0')}s` : `${s}s`;
}

export function fmtMetric(value: number | null | undefined, unit: string): string {
  if (value === null || value === undefined) return '–';
  if (unit === 'bytes') return `${fmt(value / 1048576)} MB`;
  if (unit === 'percent') return `${fmt(value, 1)}%`;
  const number = fmt(value, value < 10 ? 2 : 0);
  return unit ? `${number} ${unit}` : number;
}

/** Percentage change from a to b, or null when it can't be worked out. */
export function pctChange(a: unknown, b: unknown): number | null {
  if (a === null || a === undefined || b === null || b === undefined || Number(a) === 0) return null;
  return ((Number(b) - Number(a)) / Number(a)) * 100;
}

export const profileName = (p?: string) => (p ? p.replace(/\.properties$/, '') : '–');
