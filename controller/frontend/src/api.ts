// Thin fetch wrappers for the controller's JSON API (/api/*). Paths are relative,
// so the same code works when the UI is served by the controller jar and when
// the Vite dev server proxies /api to a controller on localhost:8080.

/**
 * Fetches `path` and returns the parsed JSON body as `T`.
 *
 * The controller reports failures as `{ "error": "..." }` (400 for validation
 * errors, 409 when a run is already active or none is running), so that message
 * is thrown when present; otherwise the HTTP status line is used. A body that is
 * not JSON is treated as `{}` rather than failing the parse.
 */
export async function api<T>(path: string, options?: RequestInit): Promise<T> {
  const res = await fetch(path, options);
  const body = await res.json().catch(() => ({}));
  if (!res.ok) {
    throw new Error((body as { error?: string }).error || `${res.status} ${res.statusText}`);
  }
  return body as T;
}

/**
 * POSTs `data` as a JSON body (an empty object when omitted) and returns the
 * parsed response. Used for starting and stopping runs.
 */
export function postJson<T>(path: string, data?: unknown): Promise<T> {
  return api<T>(path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(data ?? {}),
  });
}
