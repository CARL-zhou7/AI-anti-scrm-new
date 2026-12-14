import type { Envelope, ErrorDetail } from './types'
import { csrf } from './csrf'
import { loginRole } from './loginRole'

export const apiBase = import.meta.env.VITE_API_BASE || '/anti.scam/v1'

export function apiUrl(path: string): string {
  const adminSimulation = loginRole.current() === 'ADMIN' && (path === '/simulations' || path.startsWith('/simulations/'))
  return apiBase + (adminSimulation ? '/admin' : '') + path
}

export class ApiError extends Error {
  constructor(public status: number, public code: string, message: string,
    public fieldErrors: ErrorDetail['fieldErrors'] = [], public currentVersion: number | null = null, public activeSessionId?: string) { super(message) }
}

export async function request<T>(path: string, init?: RequestInit): Promise<T> {
  let response: Response
  try {
    const headers = { ...init?.headers,
      ...(path.startsWith('/auth/') && loginRole.current() === 'ADMIN' ? { 'X-Login-Role': 'ADMIN' } : {}) }
    response = await fetch(apiUrl(path), { ...init, headers, credentials: 'same-origin', cache: 'no-store' })
  } catch {
    throw new ApiError(0, 'NETWORK_ERROR', '网络连接失败，请检查连接后重试')
  }
  let body: Envelope<T & ErrorDetail>
  try { body = await response.json() } catch {
    throw new ApiError(response.status, 'INVALID_RESPONSE', '服务暂时不可用，请稍后重试')
  }
  if (!response.ok || body.code !== 'OK') {
    if (response.status === 401 && body.code === 'UNAUTHENTICATED') {
      window.dispatchEvent(new Event('session-expired'))
    }
    throw new ApiError(response.status, body.code, body.message, body.data?.fieldErrors || [], body.data?.currentVersion ?? null, body.data?.activeSessionId ?? undefined)
  }
  return body.data
}

async function write<T>(path: string, method: 'POST' | 'PUT' | 'DELETE', body?: unknown, headers?: Record<string, string>,
  signal?: AbortSignal): Promise<T> {
    const token = await csrf.ensure()
    const form = body instanceof FormData
    try {
    return await request<T>(path, { method, signal,
        headers: { ...headers, 'X-CSRF-TOKEN': token, ...(form ? {} : { 'Content-Type': 'application/json' }) },
        body: form ? body : body === undefined ? undefined : JSON.stringify(body) })
    } catch (error) {
      if (error instanceof ApiError && error.code === 'CSRF_INVALID') {
        csrf.clear()
        await csrf.refresh()
      }
      throw error
    }
}

/** Best-effort exit notification while the page is going away: keepalive fetch with the in-memory CSRF token. */
export function postKeepalive(path: string, body: unknown, token: string | null): void {
  try {
    void fetch(apiUrl(path), { method: 'POST', keepalive: true, credentials: 'same-origin',
      headers: { 'Content-Type': 'application/json', ...(token ? { 'X-CSRF-TOKEN': token } : {}) },
      body: JSON.stringify(body) }).catch(() => undefined)
  } catch { /* the page is unloading; nothing else to do */ }
}

export const http = {
  get: <T>(path: string, signal?: AbortSignal) => request<T>(path, signal ? { signal } : undefined),
  post: <T>(path: string, body?: unknown, headers?: Record<string, string>, signal?: AbortSignal) =>
    write<T>(path, 'POST', body, headers, signal),
  put: <T>(path: string, body: unknown) => write<T>(path, 'PUT', body),
  postForm: <T>(path: string, body: FormData) => write<T>(path, 'POST', body),
  remove: <T>(path: string, body?: unknown) => write<T>(path, 'DELETE', body),
}
