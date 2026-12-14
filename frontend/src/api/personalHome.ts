import { http } from './http'
import type { ActivityPage } from './cases'
import type { PublicVideo, VideoSummary } from './types'

export interface TrashItem {
  kind: 'SESSION' | 'VIDEO'
  targetId: string
  deletedAt: string
  purgeAt: string
}

export interface VideoVisit {
  video?: VideoSummary | null
  shared?: PublicVideo | null
  favorite: boolean
}

function page(path: string, cursor?: string, kind?: string) {
  const params = new URLSearchParams()
  if (kind) params.set('kind', kind)
  if (cursor) params.set('cursor', cursor)
  return params.size ? `${path}?${params}` : path
}

function asset(kind: TrashItem['kind'], id: string) {
  return `/${kind === 'SESSION' ? 'simulations' : 'videos'}/${encodeURIComponent(id)}`
}

export const personalHomeApi = {
  activity: (kind: string, cursor?: string) => http.get<ActivityPage>(page('/me/activity', cursor, kind)),
  trash: (cursor?: string) => http.get<{ items: TrashItem[]; nextCursor?: string }>(page('/me/trash', cursor)),
  remove: (kind: TrashItem['kind'], id: string) => http.remove<TrashItem>(asset(kind, id)),
  restore: (item: TrashItem, requestKey: string) =>
    http.post<{ restoredAt: string }>(`${asset(item.kind, item.targetId)}/restore`, { deletedAt: item.deletedAt, requestKey }),
  favorite: (id: string, shareToken?: string) =>
    http.put<{ active: boolean }>(`${asset('VIDEO', id)}/favorite`, shareToken ? { shareToken } : {}),
  unfavorite: (id: string) => http.remove<{ active: boolean }>(`${asset('VIDEO', id)}/favorite`),
  visitVideo: (id: string) => http.post<VideoVisit>(`${asset('VIDEO', id)}/visits`),
  viewVideo: (id: string) => http.get<VideoVisit>(`${asset('VIDEO', id)}/visits`),
  visitShare: (token: string) => http.post<VideoVisit>(`/shared-videos/${encodeURIComponent(token)}/visits`),
  viewShare: (token: string) => http.get<VideoVisit>(`/shared-videos/${encodeURIComponent(token)}/visits`),
}
