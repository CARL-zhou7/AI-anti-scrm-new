import { apiUrl, http, request } from './http'
import type { OkResult, PendingVideoShare, PublicVideo, VideoShare, VideoSummary } from './types'

function id(value: string): string {
  return encodeURIComponent(value)
}

/**
 * V4 WATCH video endpoints. Generation is a background job: the POST returns the current video row and callers poll
 * `view` until it is SUCCEEDED or FAILED. The anonymous share page only ever reads the shared-videos endpoints.
 */
export const videoApi = {
  generate: (sessionId: string, requestKey: string) =>
    http.post<VideoSummary>(`/simulations/${id(sessionId)}/videos`, { requestKey }),
  view: (videoId: string) => http.get<VideoSummary>(`/videos/${id(videoId)}`),
  retry: (videoId: string) => http.post<VideoSummary>(`/videos/${id(videoId)}/retry`),
  share: (videoId: string, requestKey: string) =>
    http.post<VideoShare | PendingVideoShare>(`/videos/${id(videoId)}/shares`, { requestKey }),
  revokeShare: (videoId: string, shareId: string) =>
    http.remove<OkResult>(`/videos/${id(videoId)}/shares/${id(shareId)}`),
  upgradeLayout: (videoId: string) => http.post<VideoSummary>(`/videos/${id(videoId)}/upgrade-layout`),
  mediaUrl: (videoId: string, layoutVersion?: number) =>
    apiUrl(`/videos/${id(videoId)}/media${layoutVersion ? `?layout=${layoutVersion}` : ''}`),
  shared: (token: string) => request<PublicVideo>(`/shared-videos/${id(token)}`),
  sharedMediaUrl: (token: string) => apiUrl(`/shared-videos/${id(token)}/media`),
}

/** The API returns the share's media URL; the clickable, human-facing page lives at /share/<token>. */
export function tokenFromShareUrl(url: string): string {
  const parts = url.split(/[?#]/)[0].split('/').filter(Boolean)
  return parts.length ? parts[parts.length - 1] : ''
}

/**
 * Set VITE_PUBLIC_SITE_URL to the deployed HTTP(S) origin; HTTPS is recommended.
 * If unset, use the current origin.
 */
function shareBase(): string {
  const configured = (import.meta.env.VITE_PUBLIC_SITE_URL as string | undefined)?.trim()
  if (configured) {
    try {
      const url = new URL(configured)
      if (url.protocol === 'https:' || url.protocol === 'http:') return url.origin
    } catch {
      // An invalid deployment value must never break the page; fall through to the current origin.
    }
  }
  return window.location.origin
}

export function sharePageUrl(token: string): string {
  return `${shareBase()}/share/${encodeURIComponent(token)}`
}

/** True when the link only resolves on this machine, so the UI must not present it as an externally reachable link. */
export function isLocalShareLink(link: string): boolean {
  try {
    const host = new URL(link).hostname.replace(/^\[|\]$/g, '').toLowerCase()
    return host === 'localhost' || host === '127.0.0.1' || host === '::1' || host === '0.0.0.0'
  } catch {
    return false
  }
}

/** Random request key for the idempotent generate/share commands. */
export function newRequestKey(): string {
  const crypto = globalThis.crypto as Crypto | undefined
  if (crypto?.randomUUID) return crypto.randomUUID()
  const bytes = new Uint8Array(16)
  for (let i = 0; i < bytes.length; i++) bytes[i] = Math.floor(Math.random() * 256)
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, byte => byte.toString(16).padStart(2, '0')).join('')
  return `${hex.slice(0, 8)}-${hex.slice(8, 12)}-${hex.slice(12, 16)}-${hex.slice(16, 20)}-${hex.slice(20)}`
}
